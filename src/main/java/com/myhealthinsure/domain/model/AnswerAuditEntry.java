package com.myhealthinsure.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Why a member got the answer they got, kept so it can be explained later: who asked what, which
 * source answered, the evidence it was given, and what the member approved from their record.
 *
 * @param conversationId the flow run's id; the same id a pause gave the member, when it paused
 * @param graphRecords the coverage records the graph returned, empty when it wasn't searched
 * @param handbookContext the handbook passages the answer was written from, "" for a graph answer
 * @param memberRecordRead whether the member's health record was read for this answer
 * @param conditionSource where an added condition came from ("health_record" or "member"), or ""
 * @param addedConditions conditions added to the question after the member approved or named them
 */
public record AnswerAuditEntry(
        Instant answeredAt,
        String memberId,
        String planId,
        String conversationId,
        String question,
        RoutingPath routingPath,
        List<Integer> planYears,
        List<String> terms,
        List<Map<String, Object>> graphRecords,
        String handbookContext,
        boolean memberRecordRead,
        String conditionSource,
        List<String> addedConditions,
        String answer) {

    public AnswerAuditEntry {
        planYears = List.copyOf(planYears);
        terms = List.copyOf(terms);
        graphRecords = List.copyOf(graphRecords);
        addedConditions = List.copyOf(addedConditions);
    }
}
