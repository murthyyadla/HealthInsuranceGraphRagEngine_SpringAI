package com.myhealthinsure.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.myhealthinsure.domain.error.GraphUnavailableException;
import com.myhealthinsure.domain.error.HandbookUnavailableException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.support.FakeCoverageLanguageModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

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
