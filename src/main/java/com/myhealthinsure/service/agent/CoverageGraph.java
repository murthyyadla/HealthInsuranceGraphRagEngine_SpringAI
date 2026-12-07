package com.myhealthinsure.service.agent;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import com.myhealthinsure.domain.error.GraphUnavailableException;
import com.myhealthinsure.domain.error.HandbookUnavailableException;
import com.myhealthinsure.domain.model.GraphOutcome;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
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

    private CoverageGraph(
            CoverageLanguageModel llm, GraphStore graphStore, HandbookRetriever retriever) {
        this.llm = llm;
        this.graphStore = graphStore;
        this.retriever = retriever;
    }

    public static CompiledGraph<CoverageState> build(
            CoverageLanguageModel llm, GraphStore graphStore, HandbookRetriever retriever) {
        CoverageGraph nodes = new CoverageGraph(llm, graphStore, retriever);
        try {
            return new StateGraph<>(CoverageState::new)
                    .addNode("extract", node_async(nodes::extract))
                    .addNode("execute_neo4j", node_async(nodes::queryGraph))
                    .addNode("vector_fallback", node_async(nodes::retrieveHandbook))
                    .addNode("synthesize_graph", node_async(nodes::answerFromGraph))
                    .addNode("synthesize_vector", node_async(nodes::answerFromHandbook))
                    .addEdge(START, "extract")
                    .addEdge("extract", "execute_neo4j")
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

    private Map<String, Object> extract(CoverageState state) {
        return Map.of(
                CoverageState.EXTRACTED_ENTITIES, llm.extractTerms(state.userQuery()).all());
    }

    private Map<String, Object> queryGraph(CoverageState state) {
        List<String> terms = state.extractedEntities();
        if (terms.isEmpty()) {
            return graphOutcome("", List.of(), GraphOutcome.EMPTY);
        }
        String query = graphStore.coverageQuery();
        try {
            List<Map<String, Object>> records = graphStore.findCoverage(terms);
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
            List<String> chunks = retriever.retrieve(state.userQuery());
            String context = chunks.isEmpty() ? NO_HANDBOOK_CONTEXT : String.join("\n", chunks);
            return Map.of(CoverageState.VECTOR_CONTEXT, context);
        } catch (HandbookUnavailableException e) {
            log.atWarn().setCause(e).log("Handbook retrieval failed");
            return Map.of(CoverageState.VECTOR_CONTEXT, "Vector index read fault: " + e.getMessage());
        }
    }

    private Map<String, Object> answerFromGraph(CoverageState state) {
        return llm.answerFromGraph(state.userQuery(), state.graphResults())
                .map(response -> answered(response, RoutingPath.GRAPH))
                .orElseGet(() -> Map.of(CoverageState.GRAPH_OUTCOME, GraphOutcome.NOT_APPLICABLE));
    }

    private Map<String, Object> answerFromHandbook(CoverageState state) {
        String response = llm.answerFromHandbook(state.userQuery(), state.vectorContext());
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
