package com.myhealthinsure.adapter.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.myhealthinsure.domain.error.MemberInputNeededException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.model.CoverageAnswer;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.model.MemberPrompt;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.AnswerTokens;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.adapter.neo4j.OntologyTermMatcher;
import com.myhealthinsure.service.ConversationStore;
import com.myhealthinsure.service.CoverageInquiryService;
import com.myhealthinsure.service.agent.CoverageState;
import com.myhealthinsure.support.FakeCoverageLanguageModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Against a real Postgres, when TEST_POSTGRES_URL is set (e.g. jdbc:postgresql://localhost:5432/myhealthinsure
 * with docker compose up postgres): a flow paused through one connection pool resumes through a
 * new one, as after an API restart.
 */
@EnabledIfEnvironmentVariable(named = "TEST_POSTGRES_URL", matches = ".+")
class PostgresConversationsIT {

    static final AuthContext AUTH = new AuthContext("M-IT-1", "PPO-Gold");
    static final String USER = System.getenv().getOrDefault("TEST_POSTGRES_USER", "myhealthinsure");
    static final String PASSWORD = System.getenv().getOrDefault("TEST_POSTGRES_PASSWORD", "myhealthinsure");

    final FakeGraphStore store = FakeGraphStore.returning(
            List.of(Map.of("condition", "Lateral Meniscus Tear", "procedure", "Knee MRI Scan")));

    static PostgresConversations connect() {
        return PostgresConversations.connect(
                System.getenv("TEST_POSTGRES_URL"), USER, PASSWORD, Duration.ofSeconds(5), CoverageState.serializer());
    }

    CoverageInquiryService service(PostgresConversations postgres) {
        return CoverageInquiryService.build(
                new FakeCoverageLanguageModel(new ClinicalTerms(List.of(), List.of())),
                store,
                FakeRetriever.returning(List.of()),
                new OntologyTermMatcher(),
                PlanCalendar.NONE,
                memberId -> List.of("M23.26"),
                Clock.systemUTC(),
                new ConversationStore(postgres.checkpoints(), postgres.paused()));
    }

    @Test
    void aPausedFlowResumesThroughANewConnectionPool() {
        MemberPrompt prompt;
        try (PostgresConversations before = connect()) {
            prompt = catchThrowableOfType(
                            MemberInputNeededException.class,
                            () -> service(before).answer(
                                    new CoverageQuestion("Do I need prior authorization for an MRI?"), AUTH))
                    .prompt();
        }
        assertThat(prompt.kind()).isEqualTo(MemberPrompt.Kind.CONFIRM_RECORD_CONDITION);

        try (PostgresConversations after = connect()) {
            CoverageAnswer answer = service(after)
                    .answer(new CoverageQuestion("yes"), AUTH, prompt.conversationId(), AnswerTokens.NONE);

            assertThat(answer.routingPath()).isEqualTo(RoutingPath.GRAPH);
            assertThat(answer.question()).isEqualTo("Do I need prior authorization for an MRI?");
            assertThat(store.searches).containsExactly(List.of("Knee MRI Scan", "Lateral Meniscus Tear"));
            assertThat(after.paused().claim(prompt.conversationId(), AUTH.memberId())).isEmpty();
        }
    }
}
