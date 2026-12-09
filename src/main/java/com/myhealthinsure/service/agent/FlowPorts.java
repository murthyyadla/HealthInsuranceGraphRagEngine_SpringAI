package com.myhealthinsure.service.agent;

import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.FlowTracer;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.domain.port.MemberHealthRecord;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import java.time.Clock;

/**
 * What the coverage flow's nodes reach the outside world through.
 *
 * @param matcher finds terms the graph knows without a model call; the model extracts terms only
 *     when it finds none
 * @param calendar knows each plan's latest plan year: questions about later years are rejected
 * @param memberRecord supplies the member's conditions when the question names a procedure but no
 *     condition; with {@link MemberHealthRecord#NONE} the member is asked which condition instead
 * @param clock gives the latest plan year of a plan {@code calendar} doesn't know: the current
 *     calendar year
 * @param tracer records each step the flow runs
 */
public record FlowPorts(
        CoverageLanguageModel llm,
        GraphStore graphStore,
        HandbookRetriever retriever,
        QuestionTermMatcher matcher,
        PlanCalendar calendar,
        MemberHealthRecord memberRecord,
        Clock clock,
        FlowTracer tracer) {

    /** Steps aren't recorded. */
    public FlowPorts(
            CoverageLanguageModel llm,
            GraphStore graphStore,
            HandbookRetriever retriever,
            QuestionTermMatcher matcher,
            PlanCalendar calendar,
            MemberHealthRecord memberRecord,
            Clock clock) {
        this(llm, graphStore, retriever, matcher, calendar, memberRecord, clock, FlowTracer.NONE);
    }
}
