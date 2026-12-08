package com.myhealthinsure.service.agent;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import com.myhealthinsure.domain.error.GraphUnavailableException;
import com.myhealthinsure.domain.error.HandbookUnavailableException;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.model.GraphOutcome;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.AnswerTokens;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import java.time.Clock;
import java.time.Year;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LangGraph4j flow: extract terms -> look coverage up in the graph -> answer, falling back to
 * handbook retrieval when the graph can't answer: no terms, no records, an outage, or records
 * that don't apply to what was asked. Nodes reach the outside world only through
 * the domain ports they are given.
 */
public final class CoverageGraph {

    public static final String NO_HANDBOOK_CONTEXT = "No backup policy parameters resolved.";

    private static final Logger log = LoggerFactory.getLogger(CoverageGraph.class);

    private final CoverageLanguageModel llm;
    private final GraphStore graphStore;
    private final HandbookRetriever retriever;
    private final QuestionTermMatcher matcher;
    private final PlanCalendar calendar;
    private final Clock clock;
    /** Not in the state: LangGraph4j copies state by serializing it. */
    private final AnswerTokens tokens;

    private CoverageGraph(
            CoverageLanguageModel llm,
            GraphStore graphStore,
            HandbookRetriever retriever,
            QuestionTermMatcher matcher,
            PlanCalendar calendar,
            Clock clock,
            AnswerTokens tokens) {
        this.llm = llm;
        this.graphStore = graphStore;
        this.retriever = retriever;
        this.matcher = matcher;
        this.calendar = calendar;
        this.clock = clock;
        this.tokens = tokens;
    }

    /**
     * @param matcher finds terms the graph knows without a model call; the model extracts terms
     *     only when it finds none
     * @param calendar knows each plan's latest plan year: questions about later years are rejected
     * @param clock gives the latest plan year of a plan {@code calendar} doesn't know: the current
     *     calendar year
     * @param tokens receives the answer's text as it is written; {@link AnswerTokens#NONE} for a
     *     flow that answers whole, which can be shared by every question
     */
    public static CompiledGraph<CoverageState> build(
            CoverageLanguageModel llm,
            GraphStore graphStore,
            HandbookRetriever retriever,
            QuestionTermMatcher matcher,
            PlanCalendar calendar,
            Clock clock,
            AnswerTokens tokens) {
        CoverageGraph nodes =
                new CoverageGraph(llm, graphStore, retriever, matcher, calendar, clock, tokens);
        try {
            return new StateGraph<>(CoverageState::new)
                    .addNode("extract", node_async(nodes::extract))
                    .addNode("execute_neo4j", node_async(nodes::queryGraph))
                    .addNode("vector_fallback", node_async(nodes::retrieveHandbook))
                    .addNode("synthesize_graph", node_async(nodes::answerFromGraph))
                    .addNode("synthesize_vector", node_async(nodes::answerFromHandbook))
                    .addEdge(START, "extract")
                    .addConditionalEdges(
                            "extract",
                            edge_async(CoverageGraph::routeAfterExtract),
                            Map.of(
                                    "search", "execute_neo4j",
                                    "plan_year_not_found", END))
                    .addConditionalEdges(
                            "execute_neo4j",
                            edge_async(CoverageGraph::routeAfterGraph),
                            Map.of(
                                    "graph_path", "synthesize_graph",
                                    "fallback_path", "vector_fallback"))
                    .addConditionalEdges(
                            "synthesize_graph",
                            edge_async(CoverageGraph::routeAfterGraphAnswer),
                            Map.of(
                                    "answered", END,
                                    "not_applicable", "vector_fallback"))
                    .addEdge("vector_fallback", "synthesize_vector")
                    .addEdge("synthesize_vector", END)
                    .compile();
        } catch (GraphStateException e) {
            throw new IllegalStateException("Coverage graph definition is invalid", e);
        }
    }

    /**
     * Terms the graph knows are matched directly, which takes no model call: the model's terms
     * would only be matched against the same names and aliases. The model extracts terms only for
     * a question that names none of them.
     */
    private Map<String, Object> extract(CoverageState state) {
        ClinicalTerms terms = matcher.match(state.userQuery());
        String source = "ontology";
        if (terms.isEmpty()) {
            terms = llm.extractTerms(state.userQuery());
            source = "llm";
        }
        log.atInfo()
                .addKeyValue("source", source)
                .addKeyValue("terms", terms.all())
                .addKeyValue("plan_years", terms.planYears())
                .log("Clinical terms extracted");
        int latestPlanYear = latestPlanYear(state.planId());
        List<Integer> missing = terms.planYears().stream().filter(year -> year > latestPlanYear).toList();
        if (!missing.isEmpty()) {
            log.atInfo()
                    .addKeyValue("plan_years", missing)
                    .addKeyValue("latest_plan_year", latestPlanYear)
                    .log("Question about a plan year that doesn't exist rejected");
            return Map.of(
                    CoverageState.EXTRACTED_ENTITIES, terms.all(),
                    CoverageState.PLAN_YEARS, terms.planYears(),
                    CoverageState.REJECTED_PLAN_YEARS, missing,
                    CoverageState.LATEST_PLAN_YEAR, latestPlanYear);
        }
        return Map.of(
                CoverageState.EXTRACTED_ENTITIES, terms.all(),
                CoverageState.PLAN_YEARS, terms.planYears());
    }

    /**
     * Plan years after the plan's latest don't exist, and the handbook would answer them with
     * today's terms: the flow stops instead, and the service refuses the question. Stopping rather
     * than throwing keeps an expected refusal out of LangGraph4j's error log. For a plan the
     * calendar doesn't know, the latest plan year is the current calendar year.
     */
    private int latestPlanYear(String planId) {
        return calendar.latestPlanYear(planId).orElseGet(() -> Year.now(clock).getValue());
    }

    private static String routeAfterExtract(CoverageState state) {
        return state.rejectedPlanYears().isEmpty() ? "search" : "plan_year_not_found";
    }

    private Map<String, Object> queryGraph(CoverageState state) {
        List<String> terms = state.extractedEntities();
        if (terms.isEmpty()) {
            return graphOutcome("", List.of(), GraphOutcome.EMPTY);
        }
        String query = graphStore.coverageQuery();
        try {
            List<Map<String, Object>> records = graphStore.findCoverage(state.planId(), terms, state.planYears());
            return graphOutcome(
                    query, records, records.isEmpty() ? GraphOutcome.EMPTY : GraphOutcome.FOUND);
        } catch (GraphUnavailableException e) {
            log.atWarn().setCause(e).log("Graph unavailable; falling back to handbook");
            return graphOutcome(query, List.of(), GraphOutcome.FAILED);
        }
    }

    private static Map<String, Object> graphOutcome(
            String query, List<Map<String, Object>> records, GraphOutcome outcome) {
        return Map.of(
                CoverageState.EXECUTED_CYPHER, query,
                CoverageState.GRAPH_RESULTS, records,
                CoverageState.GRAPH_OUTCOME, outcome);
    }

    private Map<String, Object> retrieveHandbook(CoverageState state) {
        try {
            List<String> chunks = retriever.retrieve(state.planId(), state.userQuery());
            String context = chunks.isEmpty() ? NO_HANDBOOK_CONTEXT : String.join("\n", chunks);
            return Map.of(CoverageState.VECTOR_CONTEXT, context);
        } catch (HandbookUnavailableException e) {
            log.atWarn().setCause(e).log("Handbook retrieval failed");
            return Map.of(CoverageState.VECTOR_CONTEXT, "Vector index read fault: " + e.getMessage());
        }
    }

    private Map<String, Object> answerFromGraph(CoverageState state) {
        return llm.answerFromGraph(state.userQuery(), state.graphResults(), tokens)
                .map(response -> answered(response, RoutingPath.GRAPH))
                .orElseGet(() -> Map.of(CoverageState.GRAPH_OUTCOME, GraphOutcome.NOT_APPLICABLE));
    }

    private Map<String, Object> answerFromHandbook(CoverageState state) {
        String response = llm.answerFromHandbook(state.userQuery(), state.vectorContext(), tokens);
        return answered(response, RoutingPath.HANDBOOK);
    }

    private static Map<String, Object> answered(String response, RoutingPath path) {
        return Map.of(CoverageState.FINAL_RESPONSE, response, CoverageState.ROUTING_PATH_TAKEN, path);
    }

    private static String routeAfterGraphAnswer(CoverageState state) {
        return state.graphOutcome() == GraphOutcome.NOT_APPLICABLE ? "not_applicable" : "answered";
    }

    private static String routeAfterGraph(CoverageState state) {
        return state.graphOutcome() == GraphOutcome.FOUND ? "graph_path" : "fallback_path";
    }
}
