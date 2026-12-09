package com.myhealthinsure.service;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import com.myhealthinsure.domain.error.MemberInputNeededException;
import com.myhealthinsure.domain.error.PlanYearNotFoundException;
import com.myhealthinsure.domain.model.AnswerAuditEntry;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.model.MemberPrompt;
import com.myhealthinsure.domain.model.PausedConversation;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.AnswerAuditLog;
import com.myhealthinsure.domain.port.FlowTracer;
import com.myhealthinsure.domain.port.AnswerTokens;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.domain.port.MemberHealthRecord;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import com.myhealthinsure.service.agent.CoverageGraph;
import com.myhealthinsure.service.agent.CoverageState;
import com.myhealthinsure.service.agent.FlowPorts;
import com.myhealthinsure.service.agent.MemberReplies;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphRunnerException;
import org.bsc.langgraph4j.RunnableConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Use case: answer a member's coverage question from the graph, or the handbook as fallback. The
 * flow may pause to ask the member something ({@link MemberInputNeededException}); their reply,
 * sent with the prompt's conversation id, resumes it where it stopped.
 */
public final class CoverageInquiryService {

    private static final Logger log = LoggerFactory.getLogger(CoverageInquiryService.class);

    /** How long a paused flow waits for the member's reply. */
    public static final Duration REPLY_WINDOW = Duration.ofMinutes(15);
    /** How often expired paused flows are cleared away (a claim checks expiry itself). */
    static final Duration SWEEP_INTERVAL = Duration.ofMinutes(1);

    private final FlowPorts ports;
    /** The paused flows' state and who they wait for. Shared by every compiled flow. */
    private final ConversationStore conversations;
    private final AnswerAuditLog audit;

    /** What a run that paused for the member's reply is recorded as having said. */
    static final String PAUSED = "(paused for the member's reply)";

    /**
     * The threads flow steps run on. The caller waits for its run to finish, so the pool grows
     * only with the runs in progress; idle threads end after a minute. Daemon threads: they never
     * hold the process open.
     */
    private static final ExecutorService FLOW_THREADS = Executors.newCachedThreadPool(new ThreadFactory() {
        private final AtomicInteger next = new AtomicInteger();

        @Override
        public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, "coverage-flow-" + next.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    });
    private final AtomicReference<Instant> lastSweep = new AtomicReference<>(Instant.MIN);
    private final CompiledGraph<CoverageState> flow;

    private CoverageInquiryService(FlowPorts ports, ConversationStore conversations, AnswerAuditLog audit) {
        this.ports = ports;
        this.conversations = conversations;
        this.audit = audit;
        this.flow = CoverageGraph.build(ports, conversations.checkpoints(), AnswerTokens.NONE);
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
     * As above, and a question that names a procedure but no condition reads the member's health
     * record: the flow pauses for the member to approve the condition it lists, or to name one. With
     * {@link MemberHealthRecord#NONE} the member is asked to name one.
     */
    public static CoverageInquiryService build(
            CoverageLanguageModel llm,
            GraphStore graphStore,
            HandbookRetriever retriever,
            QuestionTermMatcher matcher,
            PlanCalendar calendar,
            MemberHealthRecord memberRecord,
            Clock clock) {
        return build(llm, graphStore, retriever, matcher, calendar, memberRecord, clock, ConversationStore.inMemory());
    }

    /** As above, keeping paused flows in {@code conversations}, e.g. a database that outlives restarts. */
    public static CoverageInquiryService build(
            CoverageLanguageModel llm,
            GraphStore graphStore,
            HandbookRetriever retriever,
            QuestionTermMatcher matcher,
            PlanCalendar calendar,
            MemberHealthRecord memberRecord,
            Clock clock,
            ConversationStore conversations) {
        return build(
                new FlowPorts(llm, graphStore, retriever, matcher, calendar, memberRecord, clock),
                conversations,
                AnswerAuditLog.NONE);
    }

    /** From its ports, keeping paused flows in {@code conversations} and every answer in {@code audit}. */
    public static CoverageInquiryService build(FlowPorts ports, ConversationStore conversations, AnswerAuditLog audit) {
        return new CoverageInquiryService(ports, conversations, audit);
    }

    /** The underlying LangGraph4j graph, e.g. for drawing it. */
    public CompiledGraph<CoverageState> flow() {
        return flow;
    }

    /**
     * @throws PlanYearNotFoundException when the question asks about a plan year after the plan's latest
     * @throws MemberInputNeededException when the flow paused to ask the member something
     */
    public CoverageAnswer answer(CoverageQuestion question, AuthContext auth) {
        return answer(question, auth, null, AnswerTokens.NONE);
    }

    /**
     * {@link #answer(CoverageQuestion, AuthContext)}, handing {@code tokens} the answer's text as
     * it is written. Only the answer that is returned is streamed: a graph answer that doesn't apply
     * hands over nothing before the handbook answers.
     */
    public CoverageAnswer answer(CoverageQuestion question, AuthContext auth, AnswerTokens tokens) {
        return answer(question, auth, null, tokens);
    }

    /**
     * Answers {@code question}, or, when {@code conversationId} names a flow paused for this
     * member and {@code question} replies to its prompt, resumes that flow with the reply. A reply
     * that is a new question (it names a procedure or a plan year, or doesn't answer the prompt)
     * starts over, and the paused flow is dropped. An unknown, expired or other member's
     * conversation id is ignored.
     *
     * @param conversationId from {@link MemberPrompt#conversationId}, or {@code null}
     */
    public CoverageAnswer answer(
            CoverageQuestion question, AuthContext auth, String conversationId, AnswerTokens tokens) {
        log.atInfo()
                .addKeyValue("member_id", auth.memberId())
                .addKeyValue("plan_id", auth.planId())
                .addKeyValue("question", question.text())
                .addKeyValue("conversation_id", conversationId)
                .log("Coverage question received");
        dropExpired();
        CompiledGraph<CoverageState> run =
                tokens == AnswerTokens.NONE ? flow : CoverageGraph.build(ports, conversations.checkpoints(), tokens);

        Optional<PausedConversation> paused = claim(conversationId, auth);
        String threadId;
        GraphInput input;
        if (paused.isPresent() && repliesTo(paused.get().kind(), question.text())) {
            threadId = conversationId;
            input = GraphInput.resume(Map.of(CoverageState.MEMBER_REPLY, question.text()));
            log.atInfo()
                    .addKeyValue("conversation_id", conversationId)
                    .addKeyValue("prompt", paused.get().kind())
                    .log("Member replied; resuming the flow");
        } else {
            paused.ifPresent(p -> release(conversationId));
            threadId = UUID.randomUUID().toString();
            input = GraphInput.args(CoverageState.initial(question.text(), auth));
        }

        CoverageState result = invoke(run, input, new FlowTracer.Run(threadId, auth.memberId(), question.text()));
        if (!result.rejectedPlanYears().isEmpty()) {
            throw new PlanYearNotFoundException(result.rejectedPlanYears(), result.latestPlanYear());
        }
        CoverageAnswer answer = new CoverageAnswer(
                auth,
                result.userQuery(),
                result.extractedEntities(),
                result.executedCypher(),
                result.routingPathTaken()
                        .orElseThrow(() -> new IllegalStateException("Flow ended without an answer")),
                result.finalResponse());

        audit(result, threadId, answer);
        log.atInfo()
                .addKeyValue("member_id", auth.memberId())
                .addKeyValue("plan_id", auth.planId())
                .addKeyValue("routing_path", answer.routingPath().label())
                .addKeyValue("terms", answer.extractedTerms())
                .addKeyValue("plan_years", result.planYears())
                .log("Coverage question answered");
        return answer;
    }

    /**
     * Keeps why this answer was given. A failure to keep it is logged, not shown to the member: the
     * answer has been written already.
     */
    private void audit(CoverageState result, String threadId, CoverageAnswer answer) {
        try {
            audit.record(new AnswerAuditEntry(
                    ports.clock().instant(),
                    result.memberId(),
                    result.planId(),
                    threadId,
                    result.userQuery(),
                    answer.routingPath(),
                    result.planYears(),
                    result.extractedEntities(),
                    result.graphResults(),
                    answer.routingPath() == RoutingPath.HANDBOOK ? result.vectorContext() : "",
                    result.memberRecordRead(),
                    result.conditionSource(),
                    result.addedConditions(),
                    answer.response()));
        } catch (RuntimeException e) {
            log.atWarn().setCause(e).addKeyValue("conversation_id", threadId).log("Answer audit entry not kept");
        }
    }

    /**
     * The flow paused for this member under {@code conversationId}, removed so only one reply
     * resumes it. An expired one is dropped.
     */
    private Optional<PausedConversation> claim(String conversationId, AuthContext auth) {
        if (conversationId == null) {
            return Optional.empty();
        }
        Optional<PausedConversation> claimed = conversations.paused().claim(conversationId, auth.memberId());
        if (claimed.isPresent() && claimed.get().expiredAt(ports.clock().instant())) {
            release(conversationId);
            claimed = Optional.empty();
        }
        if (claimed.isEmpty()) {
            log.atInfo().addKeyValue("conversation_id", conversationId).log("No paused flow for this conversation");
        }
        return claimed;
    }

    /**
     * A reply to the prompt, not a new question: it names no procedure or plan year, and it names a
     * condition, or declines, or (for the record's condition) approves.
     */
    private boolean repliesTo(MemberPrompt.Kind kind, String reply) {
        ClinicalTerms terms = ports.matcher().match(reply);
        if (!terms.benefits().isEmpty() || !terms.planYears().isEmpty()) {
            return false;
        }
        if (!terms.symptoms().isEmpty() || MemberReplies.isRefusal(reply)) {
            return true;
        }
        return kind == MemberPrompt.Kind.CONFIRM_RECORD_CONDITION && MemberReplies.isApproval(reply);
    }

    /** Runs the flow; when it pauses, records the wait and asks the member. */
    private CoverageState invoke(CompiledGraph<CoverageState> run, GraphInput input, FlowTracer.Run traced) {
        String threadId = traced.conversationId();
        RunnableConfig config = RunnableConfig.builder()
                .threadId(threadId)
                .emitterExecutor(ports.tracer().propagating(FLOW_THREADS))
                .build();
        Optional<CoverageState> finished;
        try {
            finished = ports.tracer().run(
                    traced,
                    () -> run.invoke(input, config),
                    result -> result.map(CoverageState::finalResponse).orElse(PAUSED));
        } catch (RuntimeException e) {
            release(threadId);
            throw rootRuntimeCause(e);
        }
        if (finished.isPresent()) {
            return finished.get();
        }
        var snapshot = run.getState(config);
        CoverageState state = snapshot.state();
        MemberPrompt prompt = switch (snapshot.nextNodeId()) {
            case CoverageGraph.CONFIRM_CONDITION -> new MemberPrompt(
                    threadId,
                    MemberPrompt.Kind.CONFIRM_RECORD_CONDITION,
                    ports.matcher().proceduresFor(state.recordConditions(), state.procedures()),
                    state.recordConditions());
            case CoverageGraph.ASK_CONDITION -> new MemberPrompt(
                    threadId, MemberPrompt.Kind.NAME_CONDITION, state.procedures(), state.exampleConditions());
            default -> throw new IllegalStateException("Flow paused before " + snapshot.nextNodeId());
        };
        conversations.paused().save(new PausedConversation(
                threadId, state.memberId(), prompt.kind(), ports.clock().instant().plus(REPLY_WINDOW)));
        log.atInfo()
                .addKeyValue("member_id", state.memberId())
                .addKeyValue("conversation_id", threadId)
                .addKeyValue("prompt", prompt.kind())
                .log("Flow paused for the member's reply");
        throw new MemberInputNeededException(prompt);
    }

    /** Clears away expired paused flows, at most once per {@link #SWEEP_INTERVAL}. */
    private void dropExpired() {
        Instant now = ports.clock().instant();
        Instant last = lastSweep.get();
        if (now.isBefore(last.plus(SWEEP_INTERVAL)) || !lastSweep.compareAndSet(last, now)) {
            return;
        }
        for (String id : conversations.paused().removeExpired(now)) {
            release(id);
            log.atInfo().addKeyValue("conversation_id", id).log("Paused flow expired");
        }
    }

    /** Drops a flow's saved state. */
    private void release(String threadId) {
        try {
            conversations.checkpoints().release(RunnableConfig.builder().threadId(threadId).build());
        } catch (Exception e) {
            // Nothing saved for this thread: it finished, or never paused.
            log.atDebug().addKeyValue("conversation_id", threadId).log("No saved flow state to release");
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
