package com.myhealthinsure.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.myhealthinsure.domain.error.ClarificationNeededException;
import com.myhealthinsure.domain.error.MemberRecordUnavailableException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.MemberHealthRecord;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import com.myhealthinsure.support.FakeCoverageLanguageModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A question naming a procedure but no condition is answered for the member's recorded condition. */
class MemberRecordFlowTest {

    static final AuthContext AUTH = new AuthContext("M-1001", "PPO-Gold");
    static final CoverageQuestion MRI_ONLY = new CoverageQuestion("Do I need prior authorization for an MRI?");
    static final Clock IN_2026 = Clock.fixed(Instant.parse("2026-06-01T00:00:00Z"), ZoneOffset.UTC);
    static final Map<String, Object> MRI_RULE = Map.of("condition", "Lateral Meniscus Tear", "procedure", "Knee MRI Scan");
    static final List<String> HANDBOOK = List.of("Imaging: prior authorization may be required");

    /** Knows one procedure and one condition, like a tiny ontology. */
    static final class Vocabulary implements QuestionTermMatcher {
        private final ClinicalTerms terms;

        Vocabulary(ClinicalTerms terms) {
            this.terms = terms;
        }

        @Override
        public ClinicalTerms match(String question) {
            return terms;
        }

        @Override
        public List<String> conditionsCoded(Collection<String> icd10Codes) {
            return icd10Codes.contains("M23.22") ? List.of("Lateral Meniscus Tear") : List.of();
        }

        @Override
        public List<String> knownConditions() {
            return List.of("Lateral Meniscus Tear");
        }
    }

    static final Vocabulary MRI_NAMED = new Vocabulary(new ClinicalTerms(List.of(), List.of("Knee MRI Scan")));

    /** Records the members it was asked about. */
    static final class FakeRecord implements MemberHealthRecord {
        final List<String> codes;
        final boolean unavailable;
        final List<String> members = new ArrayList<>();

        FakeRecord(List<String> codes, boolean unavailable) {
            this.codes = codes;
            this.unavailable = unavailable;
        }

        @Override
        public List<String> activeConditionCodes(String memberId) {
            members.add(memberId);
            if (unavailable) {
                throw new MemberRecordUnavailableException("FHIR down");
            }
            return codes;
        }
    }

    final FakeCoverageLanguageModel llm = new FakeCoverageLanguageModel(new ClinicalTerms(List.of(), List.of()));
    final FakeGraphStore store = FakeGraphStore.returning(List.of(MRI_RULE));
    final FakeRetriever retriever = FakeRetriever.returning(HANDBOOK);

    CoverageAnswer ask(QuestionTermMatcher matcher, MemberHealthRecord record) {
        return CoverageInquiryService.build(llm, store, retriever, matcher, PlanCalendar.NONE, record, IN_2026)
                .answer(MRI_ONLY, AUTH);
    }

    @Test
    void theConditionInTheMembersRecordCompletesTheQuestion() {
        var record = new FakeRecord(List.of("M23.22", "E11.9"), false);

        CoverageAnswer result = ask(MRI_NAMED, record);

        assertThat(record.members).containsExactly("M-1001");
        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan", "Lateral Meniscus Tear"));
        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(result.extractedTerms()).containsExactly("Knee MRI Scan", "Lateral Meniscus Tear");
        assertThat(llm.graphQuestions).singleElement().asString()
                .startsWith(MRI_ONLY.text())
                .contains("health record")
                .contains("Lateral Meniscus Tear");
        assertThat(llm.extractions).isEmpty();
    }

    @Test
    void noConditionTheGraphKnowsAsksTheMemberWithoutSearching() {
        var record = new FakeRecord(List.of("E11.9"), false);

        assertThatThrownBy(() -> ask(MRI_NAMED, record))
                .isInstanceOfSatisfying(ClarificationNeededException.class, e -> {
                    assertThat(e.procedures()).containsExactly("Knee MRI Scan");
                    assertThat(e.exampleConditions()).containsExactly("Lateral Meniscus Tear");
                });
        assertThat(store.searches).isEmpty();
        assertThat(llm.graphAnswers).isEmpty();
        assertThat(llm.handbookAnswers).isEmpty();
    }

    @Test
    void anUnreadableRecordSearchesWithTheQuestionsTermsAsBefore() {
        var record = new FakeRecord(List.of(), true);

        CoverageAnswer result = ask(MRI_NAMED, record);

        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan"));
        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(llm.graphQuestions).containsExactly(MRI_ONLY.text());
    }

    @Test
    void aQuestionNamingTheConditionDoesNotReadTheRecord() {
        var record = new FakeRecord(List.of("M23.22"), false);
        var both = new Vocabulary(new ClinicalTerms(List.of("Lateral Meniscus Tear"), List.of("Knee MRI Scan")));

        ask(both, record);

        assertThat(record.members).isEmpty();
        assertThat(store.searches).containsExactly(List.of("Lateral Meniscus Tear", "Knee MRI Scan"));
    }

    @Test
    void termsOnlyTheModelFoundDoNotReadTheRecord() {
        var record = new FakeRecord(List.of("M23.22"), false);
        var model = new FakeCoverageLanguageModel(new ClinicalTerms(List.of(), List.of("CT scan")));

        CoverageInquiryService.build(model, store, retriever, QuestionTermMatcher.NONE, PlanCalendar.NONE, record, IN_2026)
                .answer(new CoverageQuestion("Is a CT scan covered?"), AUTH);

        assertThat(record.members).isEmpty();
        assertThat(store.searches).containsExactly(List.of("CT scan"));
    }

    @Test
    void withoutARecordTheFlowIsUnchanged() {
        CoverageAnswer result = ask(MRI_NAMED, MemberHealthRecord.NONE);

        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan"));
        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
    }
}
