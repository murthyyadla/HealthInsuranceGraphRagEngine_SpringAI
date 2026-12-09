package com.myhealthinsure.service.agent;

import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.GraphOutcome;
import com.myhealthinsure.domain.model.RoutingPath;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bsc.langgraph4j.serializer.StateSerializer;
import org.bsc.langgraph4j.serializer.std.ObjectStreamStateSerializer;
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
    static final String CONDITION_NEEDED = "condition_needed";
    static final String PROCEDURES = "procedures";
    static final String MEMBER_RECORD_READ = "member_record_read";
    static final String MEMBER_RECORD_UNAVAILABLE = "member_record_unavailable";
    static final String RECORD_CONDITIONS = "record_conditions";
    static final String EXAMPLE_CONDITIONS = "example_conditions";
    public static final String MEMBER_REPLY = "member_reply";
    static final String ADDED_CONDITIONS = "added_conditions";
    static final String CONDITION_SOURCE = "condition_source";
    static final String FROM_RECORD = "health_record";
    static final String FROM_MEMBER = "member";
    static final String EXECUTED_CYPHER = "executed_cypher";
    static final String GRAPH_RESULTS = "graph_results";
    static final String GRAPH_OUTCOME = "graph_outcome";
    static final String VECTOR_CONTEXT = "vector_context";
    static final String FINAL_RESPONSE = "final_response";
    static final String ROUTING_PATH_TAKEN = "routing_path_taken";

    public CoverageState(Map<String, Object> data) {
        super(data);
    }

    /** How a checkpoint stores this state: Java serialization of its values. */
    public static StateSerializer<CoverageState> serializer() {
        return new ObjectStreamStateSerializer<>(CoverageState::new);
    }

    public static Map<String, Object> initial(String question, AuthContext auth) {
        Map<String, Object> state = new HashMap<>();
        state.put(MEMBER_ID, auth.memberId());
        state.put(PLAN_ID, auth.planId());
        state.put(USER_QUERY, question);
        state.put(EXTRACTED_ENTITIES, List.of());
        state.put(PLAN_YEARS, List.of());
        state.put(REJECTED_PLAN_YEARS, List.of());
        state.put(CONDITION_NEEDED, false);
        state.put(PROCEDURES, List.of());
        state.put(MEMBER_RECORD_READ, false);
        state.put(MEMBER_RECORD_UNAVAILABLE, false);
        state.put(RECORD_CONDITIONS, List.of());
        state.put(EXAMPLE_CONDITIONS, List.of());
        state.put(MEMBER_REPLY, "");
        state.put(ADDED_CONDITIONS, List.of());
        state.put(CONDITION_SOURCE, "");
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

    /** The question names a procedure the graph knows but no condition. */
    public boolean conditionNeeded() {
        return this.<Boolean>value(CONDITION_NEEDED).orElse(false);
    }

    /** The procedures the question named, when {@link #conditionNeeded}. */
    public List<String> procedures() {
        return this.<List<String>>value(PROCEDURES).orElse(List.of());
    }

    /** The member's health record was read (it may list no condition the graph knows). */
    public boolean memberRecordRead() {
        return this.<Boolean>value(MEMBER_RECORD_READ).orElse(false);
    }

    /** A configured health record couldn't be read: the search goes ahead without asking. */
    public boolean memberRecordUnavailable() {
        return this.<Boolean>value(MEMBER_RECORD_UNAVAILABLE).orElse(false);
    }

    /** Conditions the graph knows in the member's health record, proposed for the member to approve. */
    public List<String> recordConditions() {
        return this.<List<String>>value(RECORD_CONDITIONS).orElse(List.of());
    }

    /** Conditions the graph links to the procedures, to suggest when asking which one the question is about. */
    public List<String> exampleConditions() {
        return this.<List<String>>value(EXAMPLE_CONDITIONS).orElse(List.of());
    }

    /** The member's reply to the flow's last prompt. */
    public String memberReply() {
        return this.<String>value(MEMBER_REPLY).orElse("");
    }

    /** Conditions added to the question's terms after the member approved or named them. */
    public List<String> addedConditions() {
        return this.<List<String>>value(ADDED_CONDITIONS).orElse(List.of());
    }

    /** Where {@link #addedConditions} came from: the health record or the member's reply. */
    public String conditionSource() {
        return this.<String>value(CONDITION_SOURCE).orElse("");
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
