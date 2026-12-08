package com.myhealthinsure.service.agent;

import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.GraphOutcome;
import com.myhealthinsure.domain.model.RoutingPath;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.state.AgentState;

/** LangGraph4j state for one coverage inquiry. Every key is last-write-wins. */
public final class CoverageState extends AgentState {

    static final String MEMBER_ID = "member_id";
    static final String PLAN_ID = "plan_id";
    static final String USER_QUERY = "user_query";
    static final String EXTRACTED_ENTITIES = "extracted_entities";
    static final String PLAN_YEARS = "plan_years";
    static final String REJECTED_PLAN_YEARS = "rejected_plan_years";
    static final String LATEST_PLAN_YEAR = "latest_plan_year";
    static final String EXECUTED_CYPHER = "executed_cypher";
    static final String GRAPH_RESULTS = "graph_results";
    static final String GRAPH_OUTCOME = "graph_outcome";
    static final String VECTOR_CONTEXT = "vector_context";
    static final String FINAL_RESPONSE = "final_response";
    static final String ROUTING_PATH_TAKEN = "routing_path_taken";

    public CoverageState(Map<String, Object> data) {
        super(data);
    }

    public static Map<String, Object> initial(String question, AuthContext auth) {
        Map<String, Object> state = new HashMap<>();
        state.put(MEMBER_ID, auth.memberId());
        state.put(PLAN_ID, auth.planId());
        state.put(USER_QUERY, question);
        state.put(EXTRACTED_ENTITIES, List.of());
        state.put(PLAN_YEARS, List.of());
        state.put(REJECTED_PLAN_YEARS, List.of());
        state.put(EXECUTED_CYPHER, "");
        state.put(GRAPH_RESULTS, List.of());
        state.put(GRAPH_OUTCOME, GraphOutcome.EMPTY);
        state.put(VECTOR_CONTEXT, "");
        state.put(FINAL_RESPONSE, "");
        return state;
    }

    public String memberId() {
        return this.<String>value(MEMBER_ID).orElse("");
    }

    public String planId() {
        return this.<String>value(PLAN_ID).orElse("");
    }

    public String userQuery() {
        return this.<String>value(USER_QUERY).orElse("");
    }

    public List<String> extractedEntities() {
        return this.<List<String>>value(EXTRACTED_ENTITIES).orElse(List.of());
    }

    /** The plan years the question named; empty means the plan year in effect today. */
    public List<Integer> planYears() {
        return this.<List<Integer>>value(PLAN_YEARS).orElse(List.of());
    }

    /** Plan years the question named that are after the plan's latest; the flow stops when any are. */
    public List<Integer> rejectedPlanYears() {
        return this.<List<Integer>>value(REJECTED_PLAN_YEARS).orElse(List.of());
    }

    /** The plan's latest plan year, set when the flow stopped for {@link #rejectedPlanYears}. */
    public int latestPlanYear() {
        return this.<Integer>value(LATEST_PLAN_YEAR).orElse(0);
    }

    /** The graph query that ran, or "" when the graph was not queried. */
    public String executedCypher() {
        return this.<String>value(EXECUTED_CYPHER).orElse("");
    }

    public List<Map<String, Object>> graphResults() {
        return this.<List<Map<String, Object>>>value(GRAPH_RESULTS).orElse(List.of());
    }

    public GraphOutcome graphOutcome() {
        return this.<GraphOutcome>value(GRAPH_OUTCOME).orElse(GraphOutcome.EMPTY);
    }

    public String vectorContext() {
        return this.<String>value(VECTOR_CONTEXT).orElse("");
    }

    public String finalResponse() {
        return this.<String>value(FINAL_RESPONSE).orElse("");
    }

    public Optional<RoutingPath> routingPathTaken() {
        return value(ROUTING_PATH_TAKEN);
    }
}
