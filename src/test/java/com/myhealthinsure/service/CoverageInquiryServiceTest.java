package com.myhealthinsure.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.myhealthinsure.domain.error.GraphUnavailableException;
import com.myhealthinsure.domain.error.HandbookUnavailableException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import com.myhealthinsure.support.FakeCoverageLanguageModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.myhealthinsure.domain.error.PlanYearNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** CoverageInquiryService against in-memory fakes of its ports. */
class CoverageInquiryServiceTest {

    static final AuthContext AUTH = new AuthContext("M-1001", "PPO-GOLD");
    static final CoverageQuestion QUESTION =
            new CoverageQuestion("Is a knee MRI covered for a meniscus tear?");
    static final Map<String, Object> MRI_RULE =
            Map.of("procedure", "Knee MRI Scan", "requirement", "Prior Authorization Required");
    static final List<String> HANDBOOK =
            List.of("Diagnostic imaging (MRI): 20% coinsurance after deductible");

    static CoverageAnswer answer(
            FakeCoverageLanguageModel llm, FakeGraphStore store, FakeRetriever retriever) {
        return CoverageInquiryService.build(llm, store, retriever).answer(QUESTION, AUTH);
    }

    @Test
    void graphRecordsAreAnsweredFromTheGraph() {
        var llm = new FakeCoverageLanguageModel(List.of("meniscus tear"), List.of("Imaging"));
        var store = FakeGraphStore.returning(List.of(MRI_RULE));
        var retriever = FakeRetriever.returning(HANDBOOK);

        CoverageAnswer result = answer(llm, store, retriever);

        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(result.extractedTerms()).containsExactly("meniscus tear", "Imaging");
        assertThat(result.executedCypher()).isEqualTo(FakeGraphStore.QUERY);
        assertThat(store.searches).containsExactly(List.of("meniscus tear", "Imaging"));
        assertThat(llm.graphAnswers).containsExactly(List.of(MRI_RULE));
        assertThat(retriever.queries).isEmpty();
    }

    @Test
    void theGraphIsSearchedOnlyWithinTheMembersOwnPlan() {
        var llm = new FakeCoverageLanguageModel(List.of("meniscus tear"), List.of("Imaging"));
        var store = FakeGraphStore.returning(List.of(MRI_RULE));

        answer(llm, store, FakeRetriever.returning(HANDBOOK));

        assertThat(store.planIds).containsExactly(AUTH.planId());
    }

    @Test
    void theGraphIsSearchedInThePlanYearsTheQuestionNames() {
        var llm = new FakeCoverageLanguageModel(new ClinicalTerms(
                List.of("torn meniscus"), List.of("Imaging (MRI)"), List.of(2026, 2025)));
        var store = FakeGraphStore.returning(List.of(MRI_RULE));
        var retriever = FakeRetriever.returning(HANDBOOK);

        CoverageAnswer result = answer(llm, store, retriever);

        assertThat(store.planYears).containsExactly(List.of(2025, 2026));
        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(retriever.queries).isEmpty();
    }

    @Test
    void aQuestionNamingNoYearSearchesTheVersionInEffectToday() {
        var store = FakeGraphStore.returning(List.of(MRI_RULE));

        answer(new FakeCoverageLanguageModel(), store, FakeRetriever.returning(HANDBOOK));

        assertThat(store.planYears).containsExactly(List.of());
    }

    @Test
    void termsTheMatcherFindsSkipTheModel() {
        var llm = new FakeCoverageLanguageModel(List.of("from the model"), List.of());
        var store = FakeGraphStore.returning(List.of(MRI_RULE));
        QuestionTermMatcher matcher = question -> new ClinicalTerms(
                List.of("Lateral Meniscus Tear"), List.of("Knee MRI Scan"), List.of(2025, 2026));

        CoverageAnswer result = CoverageInquiryService.build(
                llm, store, FakeRetriever.returning(HANDBOOK), matcher, IN_2026).answer(QUESTION, AUTH);

        assertThat(llm.extractions).isEmpty();
        assertThat(store.searches).containsExactly(List.of("Lateral Meniscus Tear", "Knee MRI Scan"));
        assertThat(store.planYears).containsExactly(List.of(2025, 2026));
        assertThat(result.extractedTerms()).containsExactly("Lateral Meniscus Tear", "Knee MRI Scan");
        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
    }

    @Test
    void aQuestionTheMatcherFindsNothingInIsExtractedByTheModel() {
        var llm = new FakeCoverageLanguageModel(List.of("chest pain"), List.of("Emergency room"));
        var store = FakeGraphStore.returning(List.of());

        CoverageInquiryService.build(
                        llm, store, FakeRetriever.returning(HANDBOOK), question -> ClinicalTerms.none(), IN_2026)
                .answer(QUESTION, AUTH);

        assertThat(llm.extractions).containsExactly(QUESTION.text());
        assertThat(store.searches).containsExactly(List.of("chest pain", "Emergency room"));
    }

    /** Today, as the service sees it, in plan year 2026. */
    static final Clock IN_2026 = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC);

    static CoverageAnswer answerIn2026(List<Integer> planYears, FakeGraphStore store, FakeRetriever retriever) {
        var llm = new FakeCoverageLanguageModel(new ClinicalTerms(
                List.of("torn meniscus"), List.of("Imaging (MRI)"), planYears));
        return CoverageInquiryService.build(llm, store, retriever, QuestionTermMatcher.NONE, IN_2026)
                .answer(QUESTION, AUTH);
    }

    @Test
    void aFuturePlanYearIsRejectedWithoutSearchingTheGraphOrTheHandbook() {
        var store = FakeGraphStore.returning(List.of(MRI_RULE));
        var retriever = FakeRetriever.returning(HANDBOOK);

        assertThatThrownBy(() -> answerIn2026(List.of(2026, 2027), store, retriever))
                .isInstanceOfSatisfying(PlanYearNotFoundException.class, e -> {
                    assertThat(e.years()).containsExactly(2027);
                    assertThat(e.latestPlanYear()).isEqualTo(2026);
                });
        assertThat(store.searches).isEmpty();
        assertThat(retriever.queries).isEmpty();
    }

    @Test
    void aFuturePlanYearRejectionIsNotLoggedAsAnError() {
        // Regression: the rejection was thrown inside the LangGraph4j flow, which logged every
        // refused 2027 question at ERROR with a stack trace, as if the app had failed.
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        root.addAppender(events);
        try {
            assertThatThrownBy(() -> answerIn2026(
                            List.of(2027), FakeGraphStore.returning(List.of()), FakeRetriever.returning(HANDBOOK)))
                    .isInstanceOf(PlanYearNotFoundException.class);
        } finally {
            root.detachAppender(events);
        }

        assertThat(events.list)
                .filteredOn(e -> e.getLevel().isGreaterOrEqual(Level.WARN))
                .extracting(ILoggingEvent::getFormattedMessage)
                .isEmpty();
        assertThat(events.list).extracting(ILoggingEvent::getFormattedMessage)
                .contains("Question about a plan year that doesn't exist rejected");
    }

    @Test
    void aYearAfterTheCurrentOneIsAnsweredWhenThePlanHasIt() {
        // Regression: years after the calendar year were always refused, so the seeded 2027
        // version could not be asked about in 2026.
        var llm = new FakeCoverageLanguageModel(new ClinicalTerms(
                List.of("torn meniscus"), List.of("Imaging (MRI)"), List.of(2026, 2027)));
        var store = FakeGraphStore.returning(List.of(MRI_RULE));
        PlanCalendar upTo2027 = planId -> OptionalInt.of(2027);

        CoverageAnswer result = CoverageInquiryService.build(
                        llm, store, FakeRetriever.returning(HANDBOOK), QuestionTermMatcher.NONE, upTo2027, IN_2026)
                .answer(QUESTION, AUTH);

        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(store.planYears).containsExactly(List.of(2026, 2027));
    }

    @Test
    void aYearAfterThePlansLatestIsRejectedNamingTheLatest() {
        var llm = new FakeCoverageLanguageModel(new ClinicalTerms(
                List.of("torn meniscus"), List.of("Imaging (MRI)"), List.of(2027, 2028)));
        var store = FakeGraphStore.returning(List.of(MRI_RULE));
        PlanCalendar upTo2027 = planId -> OptionalInt.of(2027);

        assertThatThrownBy(() -> CoverageInquiryService.build(
                                llm, store, FakeRetriever.returning(HANDBOOK), QuestionTermMatcher.NONE, upTo2027, IN_2026)
                        .answer(QUESTION, AUTH))
                .isInstanceOfSatisfying(PlanYearNotFoundException.class, e -> {
                    assertThat(e.years()).containsExactly(2028);
                    assertThat(e.latestPlanYear()).isEqualTo(2027);
                });
        assertThat(store.searches).isEmpty();
    }

    @Test
    void theCurrentAndPastPlanYearsAreStillAnswered() {
        var store = FakeGraphStore.returning(List.of(MRI_RULE));

        CoverageAnswer result = answerIn2026(List.of(2025, 2026), store, FakeRetriever.returning(HANDBOOK));

        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(store.planYears).containsExactly(List.of(2025, 2026));
    }

    @Test
    void theHandbookIsSearchedOnlyWithinTheMembersOwnPlan() {
        var llm = new FakeCoverageLanguageModel(List.of("meniscus tear"), List.of("Imaging"));
        var retriever = FakeRetriever.returning(HANDBOOK);

        answer(llm, FakeGraphStore.returning(List.of()), retriever);

        assertThat(retriever.planIds).containsExactly(AUTH.planId());
    }

    @Test
    void graphRecordsThatDontApplyToTheQuestionFallBackToTheHandbook() {
        var llm = new FakeCoverageLanguageModel(List.of("shoulder MRI"), List.of("Imaging"));
        llm.declineGraphRecords = true;
        var store = FakeGraphStore.returning(List.of(MRI_RULE));
        var retriever = FakeRetriever.returning(HANDBOOK);

        CoverageAnswer result = answer(llm, store, retriever);

        assertThat(llm.graphAnswers).containsExactly(List.of(MRI_RULE));
        assertThat(retriever.queries).containsExactly(QUESTION.text());
        assertThat(result.routingPath()).isEqualTo(RoutingPath.HANDBOOK);
        assertThat(result.response()).isEqualTo("HANDBOOK ANSWER from " + HANDBOOK.get(0));
        assertThat(result.executedCypher()).isEqualTo(FakeGraphStore.QUERY);
    }

    @Test
    void emptyGraphResultFallsBackToTheHandbook() {
        var llm = new FakeCoverageLanguageModel();
        var retriever = FakeRetriever.returning(HANDBOOK);

        CoverageAnswer result = answer(llm, FakeGraphStore.returning(List.of()), retriever);

        assertThat(result.routingPath()).isEqualTo(RoutingPath.HANDBOOK);
        assertThat(retriever.queries).containsExactly(QUESTION.text());
        assertThat(llm.handbookAnswers).containsExactly(HANDBOOK.get(0));
    }

    @Test
    void questionWithoutClinicalTermsNeverQueriesTheGraph() {
        var llm = new FakeCoverageLanguageModel(List.of(), List.of());
        var store = FakeGraphStore.returning(List.of(MRI_RULE));

        CoverageAnswer result = answer(llm, store, FakeRetriever.returning(HANDBOOK));

        assertThat(store.searches).isEmpty();
        assertThat(result.executedCypher()).isEmpty();
        assertThat(result.routingPath()).isEqualTo(RoutingPath.HANDBOOK);
    }

    @Test
    void graphOutageFallsBackToTheHandbook() {
        var llm = new FakeCoverageLanguageModel();
        var store = FakeGraphStore.failingWith(new GraphUnavailableException("ServiceUnavailable: refused"));

        CoverageAnswer result = answer(llm, store, FakeRetriever.returning(HANDBOOK));

        assertThat(result.routingPath()).isEqualTo(RoutingPath.HANDBOOK);
        assertThat(result.executedCypher()).isEqualTo(FakeGraphStore.QUERY);
        assertThat(llm.handbookAnswers).containsExactly(HANDBOOK.get(0));
    }

    @Test
    void emptyHandbookStillAnswersWithAPlaceholderContext() {
        var llm = new FakeCoverageLanguageModel();

        answer(llm, FakeGraphStore.returning(List.of()), FakeRetriever.returning(List.of()));

        assertThat(llm.handbookAnswers).containsExactly("No backup policy parameters resolved.");
    }

    @Test
    void unreadableHandbookAnswersWithTheFaultAsContext() {
        var llm = new FakeCoverageLanguageModel();
        var retriever = FakeRetriever.failingWith(
                new HandbookUnavailableException("InternalError: index corrupt"));

        CoverageAnswer result = answer(llm, FakeGraphStore.returning(List.of()), retriever);

        assertThat(result.routingPath()).isEqualTo(RoutingPath.HANDBOOK);
        assertThat(llm.handbookAnswers)
                .containsExactly("Vector index read fault: InternalError: index corrupt");
    }

    @Test
    void unexpectedErrorsAreNotSwallowed() {
        var store = FakeGraphStore.failingWith(new IllegalStateException("bug"));

        assertThatThrownBy(() -> answer(new FakeCoverageLanguageModel(), store, FakeRetriever.returning(HANDBOOK)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("bug");
    }

    @Test
    void answerCarriesTheCallersAuthContext() {
        CoverageAnswer result = answer(
                new FakeCoverageLanguageModel(),
                FakeGraphStore.returning(List.of(MRI_RULE)),
                FakeRetriever.returning(List.of()));

        assertThat(result.auth()).isEqualTo(AUTH);
    }
}
