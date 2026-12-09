package com.myhealthinsure.service.agent;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import com.myhealthinsure.domain.error.GraphUnavailableException;
import com.myhealthinsure.domain.error.HandbookUnavailableException;
import com.myhealthinsure.domain.error.MemberRecordUnavailableException;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.model.GraphOutcome;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.AnswerTokens;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.FlowTracer;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.domain.port.MemberHealthRecord;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import java.time.Clock;
import java.time.Year;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.NodeAction;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LangGraph4j flow: extract terms -> (when the question names only a procedure: the member's
 * health record, if configured, then a pause for the member to approve its condition or name one) -> look
 * coverage up in the graph -> answer, falling back to
 * handbook retrieval when the graph can't answer: no terms, no records, an outage, or records
 * that don't apply to what was asked. Nodes reach the outside world only through
 * the domain ports they are given.
 */
public final class CoverageGraph {

    public static final String NO_HANDBOOK_CONTEXT = "No backup policy parameters resolved.";

    private static final Logger log = LoggerFactory.getLogger(CoverageGraph.class);

    /** The nodes before which the flow pauses for the member's reply. */
    public static final String CONFIRM_CONDITION = "confirm_condition";
    public static final String ASK_CONDITION = "ask_condition";

    private final CoverageLanguageModel llm;
    private final GraphStore graphStore;
    private final HandbookRetriever retriever;
    private final QuestionTermMatcher matcher;
    private final PlanCalendar calendar;
    private final MemberHealthRecord memberRecord;
    private final Clock clock;
    private final FlowTracer tracer;
    /** Not in the state: LangGraph4j copies state by serializing it. */
    private final AnswerTokens tokens;

    private CoverageGraph(FlowPorts ports, AnswerTokens tokens) {
        this.llm = ports.llm();
        this.graphStore = ports.graphStore();
        this.retriever = ports.retriever();
        this.matcher = ports.matcher();
        this.calendar = ports.calendar();
        this.memberRecord = ports.memberRecord();
        this.clock = ports.clock();
        this.tracer = ports.tracer();
        this.tokens = tokens;
    }

    /**
     * @param conversations keeps the state of flows paused before {@link #CONFIRM_CONDITION} or
     *     {@link #ASK_CONDITION}, by thread id; a finished flow's state is released
     * @param tokens receives the answer's text as it is written; {@link AnswerTokens#NONE} for a
     *     flow that answers whole, which can be shared by every question
     */
    public static CompiledGraph<CoverageState> build(
            FlowPorts ports, BaseCheckpointSaver conversations, AnswerTokens tokens) {
        CoverageGraph nodes = new CoverageGraph(ports, tokens);
        try {
            return new StateGraph<>(CoverageState::new)
                    .addNode("extract", node_async(nodes.traced("extract", nodes::extract)))
                    .addNode("member_record", node_async(nodes.traced("member_record", nodes::readMemberRecord)))
                    .addNode(CONFIRM_CONDITION, node_async(nodes.traced(CONFIRM_CONDITION, nodes::confirmCondition)))
                    .addNode(ASK_CONDITION, node_async(nodes.traced(ASK_CONDITION, nodes::askCondition)))
                    .addNode("execute_neo4j", node_async(nodes.traced("execute_neo4j", nodes::queryGraph)))
                    .addNode("vector_fallback", node_async(nodes.traced("vector_fallback", nodes::retrieveHandbook)))
                    .addNode("synthesize_graph", node_async(nodes.traced("synthesize_graph", nodes::answerFromGraph)))
                    .addNode("synthesize_vector", node_async(nodes.traced("synthesize_vector", nodes::answerFromHandbook)))
                    .addEdge(START, "extract")
                    .addConditionalEdges(
                            "extract",
                            edge_async(CoverageGraph::routeAfterExtract),
                            Map.of(
                                    "search", "execute_neo4j",
                                    "member_record", "member_record",
                                    "plan_year_not_found", END))
                    .addConditionalEdges(
                            "member_record",
                            edge_async(CoverageGraph::routeAfterMemberRecord),
                            Map.of(
                                    "confirm", CONFIRM_CONDITION,
                                    "ask", ASK_CONDITION,
                                    "search", "execute_neo4j"))
                    .addConditionalEdges(
                            CONFIRM_CONDITION,
                            edge_async(CoverageGraph::routeAfterConfirmation),
                            Map.of(
                                    "search", "execute_neo4j",
                                    "ask", ASK_CONDITION))
                    .addEdge(ASK_CONDITION, "execute_neo4j")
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
                    .compile(CompileConfig.builder()
                            .checkpointSaver(conversations)
                            .interruptBefore(CONFIRM_CONDITION, ASK_CONDITION)
                            .releaseThread(true)
                            .build());
        } catch (GraphStateException e) {
            throw new IllegalStateException("Coverage graph definition is invalid", e);
        }
    }

    /** {@code node}, recorded by the tracer as the flow step {@code name}. */
    private NodeAction<CoverageState> traced(String name, Function<CoverageState, Map<String, Object>> node) {
        return state -> tracer.step(name, () -> node.apply(state));
    }

    /**
     * Terms the graph knows are matched directly, which takes no model call: the model's terms
     * would only be matched against the same names and aliases. The model extracts terms only for
     * a question that names none of them.
     */
    private Map<String, Object> extract(CoverageState state) {
        ClinicalTerms terms = matcher.match(state.userQuery());
        String source = "ontology";
        if (!terms.otherBodySite().isEmpty()) {
            // The graph has no rule for that body site: no model extraction, no graph search, the
            // handbook answers.
            log.atInfo()
                    .addKeyValue("body_site", terms.otherBodySite())
                    .log("Procedure at a body site the graph has no rules for");
        } else if (terms.isEmpty()) {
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
        // Only procedures the graph knows (matched, not model-extracted) can be paired with a
        // condition: the graph has no rule for anything else.
        boolean conditionNeeded = source.equals("ontology")
                && terms.symptoms().isEmpty()
                && !terms.benefits().isEmpty();
        return Map.of(
                CoverageState.EXTRACTED_ENTITIES, terms.all(),
                CoverageState.PLAN_YEARS, terms.planYears(),
                CoverageState.CONDITION_NEEDED, conditionNeeded,
                CoverageState.PROCEDURES, terms.benefits());
    }

    /**
     * The question names a procedure but not what it's for: the member's health record may say.
     * Conditions it lists that the graph links to the procedure are only proposed: the flow pauses
     * before {@link #CONFIRM_CONDITION} for the member to approve them. With none, it pauses before
     * {@link #ASK_CONDITION}. Without a health record configured, the member is asked which condition.
     * When a configured record can't be read, the search goes ahead with the question's terms.
     * Conditions are protected health information: only counts are logged.
     */
    private Map<String, Object> readMemberRecord(CoverageState state) {
        List<String> procedures = state.procedures();
        if (memberRecord == MemberHealthRecord.NONE) {
            log.atInfo().log("No member health record configured; asking the member which condition");
            return Map.of(CoverageState.EXAMPLE_CONDITIONS, matcher.knownConditions(procedures));
        }
        List<String> codes;
        try {
            codes = memberRecord.activeConditionCodes(state.memberId());
        } catch (MemberRecordUnavailableException e) {
            log.atWarn().setCause(e).log("Member health record unavailable; searching without it");
            return Map.of(
                    CoverageState.MEMBER_RECORD_READ, false,
                    CoverageState.MEMBER_RECORD_UNAVAILABLE, true);
        }
        List<String> conditions = matcher.conditionsCoded(codes, procedures);
        log.atInfo()
                .addKeyValue("active_conditions", codes.size())
                .addKeyValue("conditions_in_graph", conditions.size())
                .log("Member health record read");
        return Map.of(
                CoverageState.MEMBER_RECORD_READ, true,
                CoverageState.RECORD_CONDITIONS, conditions,
                CoverageState.EXAMPLE_CONDITIONS, matcher.knownConditions(procedures));
    }

    private static String routeAfterMemberRecord(CoverageState state) {
        if (state.memberRecordUnavailable()) {
            return "search";
        }
        return state.recordConditions().isEmpty() ? "ask" : "confirm";
    }

    /**
     * Runs on the member's reply to "may your record's condition be used?". Approval uses the
     * record's conditions; a reply naming a condition uses that one; anything else asks which
     * condition it is.
     */
    private Map<String, Object> confirmCondition(CoverageState state) {
        String reply = state.memberReply();
        List<String> named = conditionsNamed(state, reply);
        if (!named.isEmpty()) {
            return conditionsAdded(state, named, CoverageState.FROM_MEMBER);
        }
        if (MemberReplies.isApproval(reply)) {
            return conditionsAdded(state, state.recordConditions(), CoverageState.FROM_RECORD);
        }
        log.atInfo().log("Member declined the health record's condition");
        return Map.of();
    }

    private static String routeAfterConfirmation(CoverageState state) {
        return state.addedConditions().isEmpty() ? "ask" : "search";
    }

    /**
     * Runs on the member's reply to "which condition is it for?". A condition the graph knows is
     * searched with the question's terms; otherwise the search goes ahead without one.
     */
    private Map<String, Object> askCondition(CoverageState state) {
        List<String> named = conditionsNamed(state, state.memberReply());
        return named.isEmpty() ? Map.of() : conditionsAdded(state, named, CoverageState.FROM_MEMBER);
    }

    /**
     * The conditions {@code reply} names. A name several share ("a herniated disc") means the ones
     * that are a reason for the question's procedures, when any is: for a neck MRI, the cervical one.
     */
    private List<String> conditionsNamed(CoverageState state, String reply) {
        List<String> named = matcher.match(reply).symptoms();
        List<String> relevant = matcher.knownConditions(state.procedures());
        List<String> meant = named.stream().filter(relevant::contains).toList();
        return meant.isEmpty() ? named : meant;
    }

    /**
     * Searches with {@code conditions} and the question's procedures they are a reason for: "an MRI"
     * for a rotator cuff tear is the shoulder MRI. The question named no condition of its own.
     */
    private Map<String, Object> conditionsAdded(CoverageState state, List<String> conditions, String source) {
        List<String> terms = new ArrayList<>(matcher.proceduresFor(conditions, state.procedures()));
        terms.addAll(conditions);
        log.atInfo().addKeyValue("source", source).log("Condition added to the question");
        return Map.of(
                CoverageState.EXTRACTED_ENTITIES, List.copyOf(terms),
                CoverageState.ADDED_CONDITIONS, List.copyOf(conditions),
                CoverageState.CONDITION_SOURCE, source);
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
        if (!state.rejectedPlanYears().isEmpty()) {
            return "plan_year_not_found";
        }
        return state.conditionNeeded() ? "member_record" : "search";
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
        return llm.answerFromGraph(graphQuestion(state), state.graphResults(), tokens)
                .map(response -> answered(response, RoutingPath.GRAPH))
                .orElseGet(() -> Map.of(CoverageState.GRAPH_OUTCOME, GraphOutcome.NOT_APPLICABLE));
    }

    /**
     * The question, plus the condition the member approved or named: the answer step uses a record
     * only when its condition matches the question's, and the question named none.
     */
    static String graphQuestion(CoverageState state) {
        if (state.addedConditions().isEmpty()) {
            return state.userQuery();
        }
        String conditions = String.join(", ", state.addedConditions());
        String note = CoverageState.FROM_RECORD.equals(state.conditionSource())
                ? "The member confirmed the question is about this active condition from their health "
                        + "record: " + conditions + ". Say that the answer is for this condition from their record."
                : "The member said the question is about this condition: " + conditions + ".";
        return state.userQuery() + "\n\n(" + note + ")";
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
