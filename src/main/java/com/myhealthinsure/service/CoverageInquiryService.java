package com.myhealthinsure.service;

import com.myhealthinsure.domain.error.ClarificationNeededException;
import com.myhealthinsure.domain.error.PlanYearNotFoundException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.port.AnswerTokens;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.domain.port.MemberHealthRecord;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import java.time.Clock;
import java.util.function.Function;
import com.myhealthinsure.service.agent.CoverageGraph;
import com.myhealthinsure.service.agent.CoverageState;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphRunnerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Use case: answer a member's coverage question from the graph, or the handbook as fallback. */
public final class CoverageInquiryService {

    private static final Logger log = LoggerFactory.getLogger(CoverageInquiryService.class);

    private final CompiledGraph<CoverageState> flow;
    /** Builds a flow that streams its answer to the given tokens; null when streaming isn't offered. */
    private final Function<AnswerTokens, CompiledGraph<CoverageState>> streamingFlow;

    public CoverageInquiryService(CompiledGraph<CoverageState> flow) {
        this(flow, null);
    }

    private CoverageInquiryService(
            CompiledGraph<CoverageState> flow,
            Function<AnswerTokens, CompiledGraph<CoverageState>> streamingFlow) {
        this.flow = flow;
        this.streamingFlow = streamingFlow;
    }

    /** Every question's terms are extracted by the model; the current year is the system's. */
    public static CoverageInquiryService build(
            CoverageLanguageModel llm, GraphStore graphStore, HandbookRetriever retriever) {
        return build(llm, graphStore, retriever, QuestionTermMatcher.NONE, Clock.systemDefaultZone());
    }

    /**
     * Terms {@code matcher} finds skip the model; the model extracts the rest. No plan's years are
     * known, so a question about a year after the current calendar year ({@code clock}) is refused
     * with {@link PlanYearNotFoundException}.
     */
    public static CoverageInquiryService build(
            CoverageLanguageModel llm,
            GraphStore graphStore,
            HandbookRetriever retriever,
            QuestionTermMatcher matcher,
            Clock clock) {
        return build(llm, graphStore, retriever, matcher, PlanCalendar.NONE, clock);
    }

    /**
     * Terms {@code matcher} finds skip the model; the model extracts the rest. A question about a
     * year after the member's plan's latest ({@code calendar}; for a plan it doesn't know, the
     * current calendar year on {@code clock}) is refused with {@link PlanYearNotFoundException}.
     */
    public static CoverageInquiryService build(
            CoverageLanguageModel llm,
            GraphStore graphStore,
            HandbookRetriever retriever,
            QuestionTermMatcher matcher,
            PlanCalendar calendar,
            Clock clock) {
        return build(llm, graphStore, retriever, matcher, calendar, MemberHealthRecord.NONE, clock);
    }

    /**
     * As above, and a question that names a procedure but no condition is answered for the
     * member's active conditions in {@code memberRecord}; when it has none the graph knows, the
     * member is asked with {@link ClarificationNeededException}.
     */
    public static CoverageInquiryService build(
            CoverageLanguageModel llm,
            GraphStore graphStore,
            HandbookRetriever retriever,
            QuestionTermMatcher matcher,
            PlanCalendar calendar,
            MemberHealthRecord memberRecord,
            Clock clock) {
        return new CoverageInquiryService(
                CoverageGraph.build(
                        llm, graphStore, retriever, matcher, calendar, memberRecord, clock, AnswerTokens.NONE),
                tokens -> CoverageGraph.build(
                        llm, graphStore, retriever, matcher, calendar, memberRecord, clock, tokens));
    }

    /** The underlying LangGraph4j graph, e.g. for drawing it. */
    public CompiledGraph<CoverageState> flow() {
        return flow;
    }

    /**
     * @throws PlanYearNotFoundException when the question asks about a plan year after the plan's latest
     * @throws ClarificationNeededException when the condition a named procedure is for is needed
     */
    public CoverageAnswer answer(CoverageQuestion question, AuthContext auth) {
        return answer(question, auth, AnswerTokens.NONE);
    }

    /**
     * {@link #answer(CoverageQuestion, AuthContext)}, handing {@code tokens} the answer's text as
     * it is written. Only the answer that is returned is streamed: a graph answer that doesn't apply
     * hands over nothing before the handbook answers. The flow is compiled for this question, with
     * {@code tokens} built into its answer steps.
     */
    public CoverageAnswer answer(CoverageQuestion question, AuthContext auth, AnswerTokens tokens) {
        log.atInfo()
                .addKeyValue("member_id", auth.memberId())
                .addKeyValue("plan_id", auth.planId())
                .addKeyValue("question", question.text())
                .log("Coverage question received");

        CoverageState result = invoke(question, auth, tokens);
        if (!result.rejectedPlanYears().isEmpty()) {
            throw new PlanYearNotFoundException(result.rejectedPlanYears(), result.latestPlanYear());
        }
        if (result.clarificationNeeded()) {
            log.atInfo().addKeyValue("member_id", auth.memberId()).log("Clarification requested");
            throw new ClarificationNeededException(result.procedures(), result.exampleConditions());
        }
        CoverageAnswer answer = new CoverageAnswer(
                auth,
                question.text(),
                result.extractedEntities(),
                result.executedCypher(),
                result.routingPathTaken()
                        .orElseThrow(() -> new IllegalStateException("Flow ended without an answer")),
                result.finalResponse());

        log.atInfo()
                .addKeyValue("member_id", auth.memberId())
                .addKeyValue("plan_id", auth.planId())
                .addKeyValue("routing_path", answer.routingPath().label())
                .addKeyValue("terms", answer.extractedTerms())
                .addKeyValue("plan_years", result.planYears())
                .log("Coverage question answered");
        return answer;
    }

    private CoverageState invoke(CoverageQuestion question, AuthContext auth, AnswerTokens tokens) {
        CompiledGraph<CoverageState> run =
                tokens == AnswerTokens.NONE || streamingFlow == null ? flow : streamingFlow.apply(tokens);
        try {
            return run.invoke(CoverageState.initial(question.text(), auth))
                    .orElseThrow(() -> new IllegalStateException("Flow produced no state"));
        } catch (RuntimeException e) {
            throw rootRuntimeCause(e);
        }
    }

    /**
     * LangGraph4j reports a node failure as CompletionException -> GraphRunnerException ->
     * ExecutionException -> the node's exception. Surface the node's own exception to callers.
     */
    private static RuntimeException rootRuntimeCause(RuntimeException e) {
        Throwable current = e;
        while (isFlowWrapper(current) && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current instanceof RuntimeException runtime
                ? runtime
                : new IllegalStateException("Coverage flow failed: " + current.getMessage(), current);
    }

    private static boolean isFlowWrapper(Throwable t) {
        return t instanceof CompletionException
                || t instanceof ExecutionException
                || t instanceof GraphRunnerException;
    }
}
