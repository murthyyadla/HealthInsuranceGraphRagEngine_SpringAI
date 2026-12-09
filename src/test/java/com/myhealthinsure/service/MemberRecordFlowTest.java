package com.myhealthinsure.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.myhealthinsure.adapter.neo4j.OntologyTermMatcher;
import com.myhealthinsure.domain.error.MemberInputNeededException;
import com.myhealthinsure.domain.error.MemberRecordUnavailableException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.model.MemberPrompt;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.AnswerTokens;
import com.myhealthinsure.domain.port.MemberHealthRecord;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import com.myhealthinsure.support.FakeCoverageLanguageModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bsc.langgraph4j.checkpoint.MemorySaver;
import org.junit.jupiter.api.Test;

/**
 * A question naming a procedure but no condition: the member approves the condition in their
 * health record, or names one, and the paused flow resumes with their reply.
 */
class MemberRecordFlowTest {

    static final AuthContext AUTH = new AuthContext("M-1001", "PPO-Gold");
    static final AuthContext OTHER_MEMBER = new AuthContext("M-2002", "PPO-Gold");
    static final CoverageQuestion MRI_ONLY = new CoverageQuestion("Do I need prior authorization for an MRI?");
    static final Map<String, Object> MRI_RULE = Map.of("condition", "Lateral Meniscus Tear", "procedure", "Knee MRI Scan");
    static final List<String> HANDBOOK = List.of("Imaging: prior authorization may be required");

    /** A tiny ontology: matches the MRI and the two meniscus tears by name. */
    static final class Vocabulary implements QuestionTermMatcher {
        @Override
        public ClinicalTerms match(String text) {
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.contains("shoulder mri")) {
                return ClinicalTerms.atOtherBodySite("shoulder", List.of());
            }
            List<String> conditions = new ArrayList<>();
            if (lower.contains("lateral") || lower.contains("torn meniscus")) {
                conditions.add("Lateral Meniscus Tear");
            }
            if (lower.contains("medial")) {
                conditions.add("Medial Meniscus Tear");
            }
            List<String> procedures = lower.contains("mri") ? List.of("Knee MRI Scan") : List.of();
            List<Integer> years = lower.contains("2027") ? List.of(2027) : List.of();
            return conditions.isEmpty() && procedures.isEmpty()
                    ? ClinicalTerms.none()
                    : new ClinicalTerms(conditions, procedures, years);
        }

        @Override
        public List<String> conditionsCoded(Collection<String> icd10Codes, Collection<String> procedures) {
            return icd10Codes.contains("M23.26") ? List.of("Lateral Meniscus Tear") : List.of();
        }

        @Override
        public List<String> knownConditions(Collection<String> procedures) {
            return List.of("Lateral Meniscus Tear", "Medial Meniscus Tear");
        }
    }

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

    /** A clock the test moves forward. */
    static final class MovableClock extends Clock {
        Instant now = Instant.parse("2026-06-01T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    final FakeCoverageLanguageModel llm = new FakeCoverageLanguageModel(new ClinicalTerms(List.of(), List.of()));
    final FakeGraphStore store = FakeGraphStore.returning(List.of(MRI_RULE));
    final FakeRetriever retriever = FakeRetriever.returning(HANDBOOK);
    final MovableClock clock = new MovableClock();
    final FakeRecord lateralTear = new FakeRecord(List.of("M23.26", "E11.9"), false);
    final FakeRecord nothingKnown = new FakeRecord(List.of("E11.9"), false);

    /** Kept across service instances, like a database: a new instance is a restarted API. */
    final InMemoryPausedConversations paused = new InMemoryPausedConversations();
    final ConversationStore conversations = new ConversationStore(new MemorySaver(), paused);

    CoverageInquiryService service(QuestionTermMatcher matcher, MemberHealthRecord record) {
        return CoverageInquiryService.build(
                llm, store, retriever, matcher, PlanCalendar.NONE, record, clock, conversations);
    }

    static MemberPrompt promptFor(CoverageInquiryService service, String text, AuthContext auth, String conversationId) {
        return catchThrowableOfType(
                        MemberInputNeededException.class,
                        () -> service.answer(new CoverageQuestion(text), auth, conversationId, AnswerTokens.NONE))
                .prompt();
    }

    static CoverageAnswer reply(CoverageInquiryService service, String text, String conversationId) {
        return service.answer(new CoverageQuestion(text), AUTH, conversationId, AnswerTokens.NONE);
    }

    @Test
    void theRecordsConditionIsProposedAndUsedOnlyOnceTheMemberApproves() {
        var service = service(new Vocabulary(), lateralTear);

        MemberPrompt prompt = promptFor(service, MRI_ONLY.text(), AUTH, null);

        assertThat(prompt.kind()).isEqualTo(MemberPrompt.Kind.CONFIRM_RECORD_CONDITION);
        assertThat(prompt.procedures()).containsExactly("Knee MRI Scan");
        assertThat(prompt.conditions()).containsExactly("Lateral Meniscus Tear");
        assertThat(lateralTear.members).containsExactly("M-1001");
        assertThat(store.searches).as("nothing is searched before the member approves").isEmpty();
        assertThat(llm.graphAnswers).isEmpty();

        CoverageAnswer result = reply(service, "Yes", prompt.conversationId());

        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(result.question()).isEqualTo(MRI_ONLY.text());
        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan", "Lateral Meniscus Tear"));
        assertThat(lateralTear.members).as("the record is read once, before the pause").hasSize(1);
        assertThat(llm.graphQuestions).singleElement().asString()
                .startsWith(MRI_ONLY.text())
                .contains("confirmed")
                .contains("Lateral Meniscus Tear");
        assertThat(paused.size()).isZero();
    }

    @Test
    void aFlowPausedBeforeARestartResumesInTheNewInstance() {
        MemberPrompt approval = promptFor(service(new Vocabulary(), lateralTear), MRI_ONLY.text(), AUTH, null);

        CoverageInquiryService restarted = service(new Vocabulary(), lateralTear);
        CoverageAnswer result = reply(restarted, "yes", approval.conversationId());

        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan", "Lateral Meniscus Tear"));
        assertThat(lateralTear.members).as("resumed, not rerun").hasSize(1);
    }

    @Test
    void declinedTheMemberIsAskedWhichConditionThenItIsUsed() {
        var service = service(new Vocabulary(), lateralTear);
        MemberPrompt approval = promptFor(service, MRI_ONLY.text(), AUTH, null);

        MemberPrompt which = promptFor(service, "no", AUTH, approval.conversationId());

        assertThat(which.kind()).isEqualTo(MemberPrompt.Kind.NAME_CONDITION);
        assertThat(which.conversationId()).isEqualTo(approval.conversationId());
        assertThat(which.conditions()).containsExactly("Lateral Meniscus Tear", "Medial Meniscus Tear");
        assertThat(store.searches).isEmpty();

        reply(service, "the medial meniscus", which.conversationId());

        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan", "Medial Meniscus Tear"));
        assertThat(llm.graphQuestions).singleElement().asString()
                .contains("The member said the question is about this condition: Medial Meniscus Tear");
    }

    @Test
    void namingAnotherConditionInsteadOfApprovingUsesThatOne() {
        var service = service(new Vocabulary(), lateralTear);
        MemberPrompt approval = promptFor(service, MRI_ONLY.text(), AUTH, null);

        reply(service, "It's for a medial tear", approval.conversationId());

        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan", "Medial Meniscus Tear"));
    }

    @Test
    void withNoConditionTheGraphKnowsTheMemberIsAskedWhichOne() {
        var service = service(new Vocabulary(), nothingKnown);

        MemberPrompt which = promptFor(service, MRI_ONLY.text(), AUTH, null);

        assertThat(which.kind()).isEqualTo(MemberPrompt.Kind.NAME_CONDITION);
        assertThat(store.searches).isEmpty();

        CoverageAnswer result = reply(service, "a torn meniscus", which.conversationId());

        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan", "Lateral Meniscus Tear"));
    }

    @Test
    void notKnowingTheConditionSearchesWithoutOne() {
        var service = service(new Vocabulary(), nothingKnown);
        MemberPrompt which = promptFor(service, MRI_ONLY.text(), AUTH, null);

        reply(service, "I don't know", which.conversationId());

        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan"));
        assertThat(paused.size()).isZero();
    }

    @Test
    void aNewQuestionInsteadOfAReplyStartsOverAndDropsThePausedFlow() {
        var service = service(new Vocabulary(), lateralTear);
        MemberPrompt approval = promptFor(service, MRI_ONLY.text(), AUTH, null);

        CoverageAnswer result = reply(service, "Is an MRI covered for a torn meniscus?", approval.conversationId());

        assertThat(result.question()).isEqualTo("Is an MRI covered for a torn meniscus?");
        assertThat(store.searches).containsExactly(List.of("Lateral Meniscus Tear", "Knee MRI Scan"));
        assertThat(paused.size()).isZero();
    }

    @Test
    void anotherMembersConversationIdDoesNotResumeTheirFlow() {
        var service = service(new Vocabulary(), lateralTear);
        MemberPrompt approval = promptFor(service, MRI_ONLY.text(), AUTH, null);

        CoverageAnswer theirOwn = service.answer(
                new CoverageQuestion("yes"), OTHER_MEMBER, approval.conversationId(), AnswerTokens.NONE);

        assertThat(theirOwn.question()).as("answered as a question of their own").isEqualTo("yes");
        assertThat(theirOwn.routingPath()).isEqualTo(RoutingPath.HANDBOOK);
        assertThat(store.searches).isEmpty();
        assertThat(paused.size()).as("the first member's flow still waits").isEqualTo(1);
    }

    @Test
    void aReplyAfterTheWindowIsANewQuestion() {
        var service = service(new Vocabulary(), lateralTear);
        MemberPrompt approval = promptFor(service, MRI_ONLY.text(), AUTH, null);
        clock.now = clock.now.plus(CoverageInquiryService.REPLY_WINDOW).plus(Duration.ofSeconds(1));

        CoverageAnswer result = reply(service, "yes", approval.conversationId());

        assertThat(result.question()).as("answered as a new question").isEqualTo("yes");
        assertThat(store.searches).as("the expired flow is not resumed").isEmpty();
        assertThat(paused.size()).isZero();
    }

    @Test
    void anUnreadableRecordSearchesWithTheQuestionsTermsWithoutAsking() {
        var service = service(new Vocabulary(), new FakeRecord(List.of(), true));

        CoverageAnswer result = reply(service, MRI_ONLY.text(), null);

        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan"));
        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(llm.graphQuestions).containsExactly(MRI_ONLY.text());
    }

    @Test
    void aQuestionNamingTheConditionDoesNotReadTheRecord() {
        var service = service(new Vocabulary(), lateralTear);

        reply(service, "Is an MRI covered for a torn meniscus?", null);

        assertThat(lateralTear.members).isEmpty();
        assertThat(store.searches).containsExactly(List.of("Lateral Meniscus Tear", "Knee MRI Scan"));
    }

    @Test
    void termsOnlyTheModelFoundDoNotReadTheRecord() {
        var model = new FakeCoverageLanguageModel(new ClinicalTerms(List.of(), List.of("CT scan")));

        CoverageInquiryService.build(model, store, retriever, QuestionTermMatcher.NONE, PlanCalendar.NONE, lateralTear, clock)
                .answer(new CoverageQuestion("Is a CT scan covered?"), AUTH);

        assertThat(lateralTear.members).isEmpty();
        assertThat(store.searches).containsExactly(List.of("CT scan"));
    }

    @Test
    void withoutARecordTheMemberIsAskedWhichConditionInsteadOfGuessing() {
        // Regression: with no health record configured, "an MRI" was searched as the knee MRI rule and
        // the answer step judged at random whether that rule applied, so the same question went to the
        // graph or the handbook from one run to the next.
        var service = service(new Vocabulary(), MemberHealthRecord.NONE);

        MemberPrompt which = promptFor(service, MRI_ONLY.text(), AUTH, null);

        assertThat(which.kind()).isEqualTo(MemberPrompt.Kind.NAME_CONDITION);
        assertThat(which.procedures()).containsExactly("Knee MRI Scan");
        assertThat(which.conditions()).isNotEmpty();
        assertThat(store.searches).isEmpty();

        CoverageAnswer result = reply(service, "lateral meniscus tear", which.conversationId());

        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(store.searches).containsExactly(List.of("Knee MRI Scan", "Lateral Meniscus Tear"));
        assertThat(paused.size()).isZero();
    }

    @Test
    void withoutARecordAQuestionNamingTheConditionIsAnsweredStraightAway() {
        CoverageAnswer result = reply(
                service(new Vocabulary(), MemberHealthRecord.NONE), "Is an MRI covered for a torn meniscus?", null);

        assertThat(result.routingPath()).isEqualTo(RoutingPath.GRAPH);
        assertThat(store.searches).containsExactly(List.of("Lateral Meniscus Tear", "Knee MRI Scan"));
    }

    @Test
    void anMriOfABodySiteTheGraphHasNoRulesForGoesToTheHandbookWithoutAsking() {
        CoverageAnswer result =
                reply(service(new Vocabulary(), MemberHealthRecord.NONE), "Is a shoulder MRI covered?", null);

        assertThat(result.routingPath()).isEqualTo(RoutingPath.HANDBOOK);
        assertThat(store.searches).isEmpty();
        assertThat(llm.extractions).isEmpty();
        assertThat(paused.size()).isZero();
    }

    // Several MRIs: the condition says which one.

    @Test
    void theConditionTheMemberNamesPicksTheMri() {
        var service = service(new OntologyTermMatcher(), MemberHealthRecord.NONE);

        MemberPrompt which = promptFor(service, MRI_ONLY.text(), AUTH, null);
        reply(service, "a torn rotator cuff", which.conversationId());

        assertThat(which.procedures()).hasSize(6);
        assertThat(which.conditions())
                .contains("Lateral Meniscus Tear", "Rotator Cuff Tear", "Lumbar Disc Herniation", "Epilepsy");
        assertThat(store.searches).containsExactly(List.of("Shoulder MRI Scan", "Rotator Cuff Tear"));
    }

    @Test
    void theRecordsConditionPicksTheMriTheMemberIsAskedAbout() {
        var service = service(new OntologyTermMatcher(), new FakeRecord(List.of("G40.909"), false));

        MemberPrompt approval = promptFor(service, MRI_ONLY.text(), AUTH, null);
        reply(service, "yes", approval.conversationId());

        assertThat(approval.procedures()).containsExactly("Brain MRI Scan");
        assertThat(store.searches).containsExactly(List.of("Brain MRI Scan", "Epilepsy"));
    }

    @Test
    void aRecordConditionUnrelatedToTheProcedureIsNotProposed() {
        var service = service(new OntologyTermMatcher(), new FakeRecord(List.of("G40.909"), false));

        MemberPrompt which = promptFor(service, "Is a knee MRI covered?", AUTH, null);

        assertThat(which.kind()).isEqualTo(MemberPrompt.Kind.NAME_CONDITION);
        assertThat(which.conditions()).containsExactly("Lateral Meniscus Tear", "Medial Meniscus Tear");
    }

    @Test
    void aSharedConditionNameInTheReplyMeansTheOneForTheMriAskedAbout() {
        var service = service(new OntologyTermMatcher(), MemberHealthRecord.NONE);

        MemberPrompt which = promptFor(service, "Is an MRI of my neck covered?", AUTH, null);
        reply(service, "a herniated disc", which.conversationId());

        assertThat(store.searches).containsExactly(List.of("Cervical Spine MRI Scan", "Cervical Disc Herniation"));
    }
}
