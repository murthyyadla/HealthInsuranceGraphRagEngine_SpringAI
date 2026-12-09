package com.myhealthinsure.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.myhealthinsure.domain.error.MemberInputNeededException;
import com.myhealthinsure.domain.error.PlanYearNotFoundException;
import com.myhealthinsure.domain.model.AnswerAuditEntry;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.model.MemberPrompt;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.AnswerAuditLog;
import com.myhealthinsure.domain.port.AnswerTokens;
import com.myhealthinsure.domain.port.FlowTracer;
import com.myhealthinsure.domain.port.MemberHealthRecord;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import com.myhealthinsure.service.agent.FlowPorts;
import com.myhealthinsure.support.FakeCoverageLanguageModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Each flow step is traced, and each answer, and only answers, is audited with its evidence. */
class TraceabilityTest {

    static final AuthContext AUTH = new AuthContext("M-1001", "PPO-Gold");
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC);
    static final Map<String, Object> MRI_RULE = Map.of("procedure", "Knee MRI Scan", "coinsurance", 0.25);

    /** Records the steps it ran. */
    static final class RecordingTracer implements FlowTracer {
        final List<String> steps = new ArrayList<>();
        final List<String> runs = new ArrayList<>();

        @Override
        public <T> T run(Run run, Supplier<T> work, java.util.function.Function<? super T, String> output) {
            T result = work.get();
            runs.add(run.conversationId() + "|" + run.memberId() + "|" + run.message() + " -> " + output.apply(result));
            return result;
        }

        @Override
        public <T> T step(String name, Supplier<T> work) {
            steps.add(name);
            return work.get();
        }
    }

    final RecordingTracer tracer = new RecordingTracer();
    final List<AnswerAuditEntry> audited = new ArrayList<>();
    final FakeGraphStore store = FakeGraphStore.returning(List.of(MRI_RULE));
    final FakeRetriever retriever = FakeRetriever.returning(List.of("Imaging: 45% coinsurance"));

    CoverageInquiryService service(
            FakeCoverageLanguageModel llm, QuestionTermMatcher matcher, MemberHealthRecord record, AnswerAuditLog audit) {
        return CoverageInquiryService.build(
                new FlowPorts(llm, store, retriever, matcher, PlanCalendar.NONE, record, CLOCK, tracer),
                ConversationStore.inMemory(),
                audit);
    }

    CoverageInquiryService service(FakeCoverageLanguageModel llm) {
        return service(llm, QuestionTermMatcher.NONE, MemberHealthRecord.NONE, audited::add);
    }

    @Test
    void eachStepOfAGraphAnswerIsTracedInOrder() {
        service(new FakeCoverageLanguageModel(List.of("meniscus tear"), List.of("MRI")))
                .answer(new CoverageQuestion("Is an MRI covered for a meniscus tear?"), AUTH);

        assertThat(tracer.steps).containsExactly("extract", "execute_neo4j", "synthesize_graph");
    }

    @Test
    void stepsRunInTheCallersTraceContext() {
        // Regression: LangGraph4j ran the steps on its own dispatcher thread, so their spans (and
        // the model and FHIR calls under them) started new traces instead of joining the request's.
        ThreadLocal<String> context = new ThreadLocal<>();
        List<String> seen = new ArrayList<>();
        FlowTracer contextual = new FlowTracer() {
            @Override
            public <T> T step(String name, Supplier<T> work) {
                seen.add(name + "@" + context.get());
                return work.get();
            }

            @Override
            public java.util.concurrent.Executor propagating(java.util.concurrent.Executor executor) {
                return task -> {
                    String captured = context.get();
                    executor.execute(() -> {
                        context.set(captured);
                        try {
                            task.run();
                        } finally {
                            context.remove();
                        }
                    });
                };
            }
        };
        var service = CoverageInquiryService.build(
                new FlowPorts(new FakeCoverageLanguageModel(List.of("meniscus tear"), List.of("MRI")), store, retriever,
                        QuestionTermMatcher.NONE, PlanCalendar.NONE, MemberHealthRecord.NONE, CLOCK, contextual),
                ConversationStore.inMemory(),
                AnswerAuditLog.NONE);

        context.set("request-trace");
        try {
            service.answer(new CoverageQuestion("Is an MRI covered?"), AUTH);
        } finally {
            context.remove();
        }

        assertThat(seen).containsExactly(
                "extract@request-trace", "execute_neo4j@request-trace", "synthesize_graph@request-trace");
    }

    @Test
    void aGraphAnswerIsAuditedWithTheRecordsItWasWrittenFrom() {
        CoverageAnswer answer = service(new FakeCoverageLanguageModel(new ClinicalTerms(
                        List.of("meniscus tear"), List.of("MRI"), List.of(2026))))
                .answer(new CoverageQuestion("MRI for a meniscus tear in 2026?"), AUTH);

        assertThat(audited).singleElement().satisfies(entry -> {
            assertThat(entry.answeredAt()).isEqualTo(CLOCK.instant());
            assertThat(entry.memberId()).isEqualTo("M-1001");
            assertThat(entry.planId()).isEqualTo("PPO-Gold");
            assertThat(entry.conversationId()).isNotBlank();
            assertThat(entry.question()).isEqualTo("MRI for a meniscus tear in 2026?");
            assertThat(entry.routingPath()).isEqualTo(RoutingPath.GRAPH);
            assertThat(entry.planYears()).containsExactly(2026);
            assertThat(entry.terms()).containsExactly("meniscus tear", "MRI");
            assertThat(entry.graphRecords()).containsExactly(MRI_RULE);
            assertThat(entry.handbookContext()).isEmpty();
            assertThat(entry.memberRecordRead()).isFalse();
            assertThat(entry.answer()).isEqualTo(answer.response());
        });
    }

    @Test
    void aHandbookAnswerIsAuditedWithThePassagesItWasWrittenFrom() {
        var llm = new FakeCoverageLanguageModel(List.of("meniscus tear"), List.of("MRI"));
        llm.declineGraphRecords = true;

        service(llm).answer(new CoverageQuestion("Is an MRI covered?"), AUTH);

        assertThat(audited).singleElement().satisfies(entry -> {
            assertThat(entry.routingPath()).isEqualTo(RoutingPath.HANDBOOK);
            assertThat(entry.handbookContext()).isEqualTo("Imaging: 45% coinsurance");
            assertThat(entry.graphRecords()).as("what the graph offered, though declined").containsExactly(MRI_RULE);
        });
        assertThat(tracer.steps)
                .containsExactly("extract", "execute_neo4j", "synthesize_graph", "vector_fallback", "synthesize_vector");
    }

    @Test
    void aResumedAnswerIsAuditedWithTheApprovedConditionUnderThePromptsConversation() {
        var matcher = new MemberRecordFlowTest.Vocabulary();
        var service = service(
                new FakeCoverageLanguageModel(new ClinicalTerms(List.of(), List.of())),
                matcher,
                memberId -> List.of("M23.22"),
                audited::add);

        MemberPrompt prompt = catchThrowableOfType(
                        MemberInputNeededException.class,
                        () -> service.answer(new CoverageQuestion("Do I need prior authorization for an MRI?"), AUTH))
                .prompt();
        assertThat(audited).as("a pause is not an answer").isEmpty();

        service.answer(new CoverageQuestion("yes"), AUTH, prompt.conversationId(), AnswerTokens.NONE);

        assertThat(audited).singleElement().satisfies(entry -> {
            assertThat(entry.conversationId()).isEqualTo(prompt.conversationId());
            assertThat(entry.question()).isEqualTo("Do I need prior authorization for an MRI?");
            assertThat(entry.memberRecordRead()).isTrue();
            assertThat(entry.conditionSource()).isEqualTo("health_record");
            assertThat(entry.addedConditions()).containsExactly("Lateral Meniscus Tear");
        });
        assertThat(tracer.steps).containsExactly(
                "extract", "member_record", "confirm_condition", "execute_neo4j", "synthesize_graph");
        String id = prompt.conversationId();
        assertThat(tracer.runs).as("both runs under the conversation, each with the member's message and its outcome")
                .containsExactly(
                        id + "|M-1001|Do I need prior authorization for an MRI? -> " + CoverageInquiryService.PAUSED,
                        id + "|M-1001|yes -> " + audited.get(0).answer());
    }

    @Test
    void aRejectedPlanYearIsNotAudited() {
        var llm = new FakeCoverageLanguageModel(new ClinicalTerms(List.of("meniscus tear"), List.of("MRI"), List.of(2030)));
        var service = CoverageInquiryService.build(
                new FlowPorts(llm, store, retriever, QuestionTermMatcher.NONE, planId -> OptionalInt.of(2027),
                        MemberHealthRecord.NONE, CLOCK, tracer),
                ConversationStore.inMemory(),
                audited::add);

        assertThatThrownBy(() -> service.answer(new CoverageQuestion("MRI in 2030?"), AUTH))
                .isInstanceOf(PlanYearNotFoundException.class);
        assertThat(audited).isEmpty();
    }

    @Test
    void anAuditFailureDoesNotTakeTheAnswerAway() {
        CoverageAnswer answer = service(
                        new FakeCoverageLanguageModel(List.of("meniscus tear"), List.of("MRI")),
                        QuestionTermMatcher.NONE,
                        MemberHealthRecord.NONE,
                        entry -> {
                            throw new IllegalStateException("database down");
                        })
                .answer(new CoverageQuestion("Is an MRI covered?"), AUTH);

        assertThat(answer.routingPath()).isEqualTo(RoutingPath.GRAPH);
    }
}
