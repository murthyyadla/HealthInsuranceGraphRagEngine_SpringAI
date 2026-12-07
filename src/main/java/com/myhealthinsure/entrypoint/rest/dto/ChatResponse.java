package com.myhealthinsure.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.myhealthinsure.domain.model.CoverageAnswer;
import java.util.List;

/** The field names are the public contract shared with the React UI. */
public record ChatResponse(
        @JsonProperty("member_id") String memberId,
        @JsonProperty("plan_id") String planId,
        @JsonProperty("user_query") String userQuery,
        @JsonProperty("extracted_entities") List<String> extractedEntities,
        @JsonProperty("executed_cypher") String executedCypher,
        @JsonProperty("routing_path_taken") String routingPathTaken,
        @JsonProperty("final_response") String finalResponse) {

    public static ChatResponse from(CoverageAnswer answer) {
        return new ChatResponse(
                answer.auth().memberId(),
                answer.auth().planId(),
                answer.question(),
                answer.extractedTerms(),
                answer.executedCypher(),
                answer.routingPath().label(),
                answer.response());
    }
}
