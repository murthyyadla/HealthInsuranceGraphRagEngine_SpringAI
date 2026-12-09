package com.myhealthinsure.entrypoint.rest;

import static com.myhealthinsure.support.JwtTestSupport.claims;
import static com.myhealthinsure.support.JwtTestSupport.sign;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.myhealthinsure.adapter.auth.MemberJwtDecoders;
import com.myhealthinsure.adapter.auth.MemberJwtValidators;
import com.myhealthinsure.adapter.llm.SpringAiCoverageLanguageModel;
import com.myhealthinsure.config.AppProperties;
import com.myhealthinsure.domain.error.GraphUnavailableException;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.entrypoint.security.SecurityConfig;
import com.myhealthinsure.service.CoverageInquiryService;
import com.myhealthinsure.support.FakeChatModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import com.myhealthinsure.support.JwtTestSupport;
import com.myhealthinsure.support.JwtTestSupport.JwksServer;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Behaviour of POST /api/v1/chat through the real security chain, controller, service and Spring AI
 * adapter, with only the chat model, graph store and retriever faked. Tokens are real RS256 JWTs
 * verified against a local JWKS endpoint.
 */
@WebMvcTest(controllers = {ChatController.class, HealthController.class})
@Import({SecurityConfig.class, RestExceptionHandler.class, ChatApiTest.Wiring.class})
class ChatApiTest {

    static final String QUERY = "Is a knee MRI covered for a meniscus tear?";
    static final String GRAPH = "Graph Ontology Path (Neo4j)";
    static final String VECTOR = "Vector Fallback Path (ChromaDB)";
    static final Map<String, Object> MRI_RULE = Map.of(
            "condition", "Lateral Meniscus Tear",
            "procedure", "Knee MRI Scan",
            "requirement", "Prior Authorization Required",
            "copay", "$250");
    static final List<String> HANDBOOK =
            List.of("Diagnostic imaging (MRI): 20% coinsurance after deductible");
    static final JwksServer JWKS = startJwks();
    static final String TOKEN = sign(claims());

    /** Ports swapped per test; the service bean delegates to whatever is current. */
    static final class Current {
        FakeChatModel chat = new FakeChatModel();
        GraphStore store = FakeGraphStore.returning(List.of());
        HandbookRetriever retriever = FakeRetriever.returning(List.of());
    }

    @TestConfiguration
    @EnableConfigurationProperties(AppProperties.class)
    static class Wiring {

        @Bean
        Current current() {
            return new Current();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return MemberJwtDecoders.fromJwksUrl(
                    JWKS.url(),
                    List.of("RS256"),
                    Duration.ofSeconds(2),
                    MemberJwtValidators.create(JwtTestSupport.ISSUER, JwtTestSupport.AUDIENCE, Duration.ZERO));
        }

        @Bean
        CoverageInquiryService coverageInquiryService(Current current) {
            CoverageLanguageModel llm = new CoverageLanguageModel() {
                SpringAiCoverageLanguageModel adapter() {
                    return new SpringAiCoverageLanguageModel(
                            org.springframework.ai.chat.client.ChatClient.create(current.chat));
                }

                @Override
                public ClinicalTerms extractTerms(String question) {
                    return adapter().extractTerms(question);
                }

                @Override
                public java.util.Optional<String> answerFromGraph(
                        String question, List<Map<String, Object>> records) {
                    return adapter().answerFromGraph(question, records);
                }

                @Override
                public String answerFromHandbook(String question, String context) {
                    return adapter().answerFromHandbook(question, context);
                }
            };
            GraphStore store = new GraphStore() {
                @Override
                public List<Map<String, Object>> findCoverage(
                        String planId, List<String> terms, List<Integer> planYears) {
                    return current.store.findCoverage(planId, terms, planYears);
                }

                @Override
                public String coverageQuery() {
                    return current.store.coverageQuery();
                }
            };
            return CoverageInquiryService.build(
                    llm,
                    store,
                    (planId, query) -> current.retriever.retrieve(planId, query),
                    QuestionTermMatcher.NONE,
                    Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC));
        }
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    Current current;

    @BeforeEach
    void reset() {
        current.chat = new FakeChatModel();
        current.store = FakeGraphStore.returning(List.of());
        current.retriever = FakeRetriever.returning(List.of());
    }

    @AfterAll
    static void stopJwks() {
        JWKS.close();
    }

    static JwksServer startJwks() {
        try {
            return new JwksServer();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    ResultActions ask(String body) throws Exception {
        return mvc.perform(chat(body).header("Authorization", "Bearer " + TOKEN));
    }

    ResultActions askQuery(String query) throws Exception {
        return ask("{\"user_query\": \"" + query + "\"}");
    }

    static MockHttpServletRequestBuilder chat(String body) {
        return post("/api/v1/chat").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void questionMatchingTheOntologyIsAnsweredFromGraphRecords() throws Exception {
        current.chat = new FakeChatModel(List.of("meniscus tear"), List.of("Imaging"));
        FakeGraphStore store = FakeGraphStore.returning(List.of(MRI_RULE));
        current.store = store;

        askQuery(QUERY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user_query").value(QUERY))
                .andExpect(jsonPath("$.member_id").value("M-1001"))
                .andExpect(jsonPath("$.plan_id").value("PPO-GOLD"))
                .andExpect(jsonPath("$.routing_path_taken").value(GRAPH))
                .andExpect(jsonPath("$.extracted_entities[0]").value("meniscus tear"))
                .andExpect(jsonPath("$.extracted_entities[1]").value("Imaging"))
                .andExpect(jsonPath("$.executed_cypher").value(FakeGraphStore.QUERY))
                .andExpect(jsonPath("$.final_response").value(org.hamcrest.Matchers.containsString("Prior Authorization Required")))
                .andExpect(jsonPath("$.final_response").value(org.hamcrest.Matchers.containsString("$250")));
        assertThat(store.searches).containsExactly(List.of("meniscus tear", "Imaging"));
        assertThat(store.planIds).containsExactly("PPO-GOLD");
    }

    @Test
    void questionTheGraphHasNoRecordsForIsAnsweredFromTheHandbook() throws Exception {
        current.chat = new FakeChatModel(List.of("meniscus tear"), List.of("Imaging"));
        FakeRetriever retriever = FakeRetriever.returning(HANDBOOK);
        current.retriever = retriever;

        askQuery(QUERY)
                .andExpect(jsonPath("$.routing_path_taken").value(VECTOR))
                .andExpect(jsonPath("$.executed_cypher").value(FakeGraphStore.QUERY))
                .andExpect(jsonPath("$.final_response").value(org.hamcrest.Matchers.containsString("20% coinsurance after deductible")));
        assertThat(retriever.queries).containsExactly(QUERY);
        assertThat(retriever.planIds).containsExactly("PPO-GOLD");
    }

    @Test
    void questionWithNoClinicalTermsSkipsTheGraphAndUsesTheHandbook() throws Exception {
        current.chat = new FakeChatModel(List.of(), List.of());
        FakeGraphStore store = FakeGraphStore.returning(List.of(MRI_RULE));
        current.store = store;
        current.retriever = FakeRetriever.returning(HANDBOOK);

        askQuery(QUERY)
                .andExpect(jsonPath("$.executed_cypher").value(""))
                .andExpect(jsonPath("$.routing_path_taken").value(VECTOR))
                .andExpect(jsonPath("$.final_response").value(org.hamcrest.Matchers.containsString("20% coinsurance after deductible")));
        assertThat(store.searches).isEmpty();
    }

    @Test
    void graphOutageIsAnsweredFromTheHandbookNotTheError() throws Exception {
        current.chat = new FakeChatModel(List.of("meniscus tear"), List.of("Imaging"));
        current.store = FakeGraphStore.failingWith(new GraphUnavailableException("Neo4j unreachable: Errno 111"));
        current.retriever = FakeRetriever.returning(HANDBOOK);

        askQuery(QUERY)
                .andExpect(jsonPath("$.routing_path_taken").value(VECTOR))
                .andExpect(jsonPath("$.executed_cypher").value(FakeGraphStore.QUERY))
                .andExpect(jsonPath("$.final_response").value(org.hamcrest.Matchers.containsString("20% coinsurance after deductible")));
        assertThat(current.chat.synthesisPrompts).noneMatch(p -> p.contains("Errno 111"));
    }

    @Test
    void aQuestionAboutAFuturePlanYearGetsANoticeWithoutSearching() throws Exception {
        current.chat = new FakeChatModel(List.of("torn meniscus"), List.of("Imaging"));
        current.chat.planYears = List.of(2026, 2027);
        FakeGraphStore store = FakeGraphStore.returning(List.of(MRI_RULE));
        current.store = store;
        FakeRetriever retriever = FakeRetriever.returning(HANDBOOK);
        current.retriever = retriever;

        askQuery("Compare torn meniscus MRI in 2026 and 2027")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.final_response").value(
                        "📅 Plan year 2027 doesn't exist: your plan's latest plan year is 2026. "
                                + "Ask about 2026 or an earlier year."))
                .andExpect(jsonPath("$.routing_path_taken").doesNotExist());
        assertThat(store.searches).isEmpty();
        assertThat(retriever.queries).isEmpty();
    }

    @Test
    void theApprovalPromptNamesTheRecordsCondition() {
        var prompt = ChatController.prompt(new com.myhealthinsure.domain.model.MemberPrompt(
                "c-1", com.myhealthinsure.domain.model.MemberPrompt.Kind.CONFIRM_RECORD_CONDITION,
                List.of("Knee MRI Scan"), List.of("Lateral Meniscus Tear")));

        assertThat(prompt.finalResponse()).isEqualTo("🩺 Your health record shows Lateral Meniscus Tear. "
                + "Is your question about the Knee MRI Scan for this condition? "
                + "Reply yes to use it, or name the condition you mean.");
        assertThat(prompt.conversationId()).isEqualTo("c-1");
        assertThat(prompt.awaiting()).isEqualTo("condition_approval");
    }

    @Test
    void theConditionPromptSuggestsTheConditionsTheGraphKnows() {
        var prompt = ChatController.prompt(new com.myhealthinsure.domain.model.MemberPrompt(
                "c-1", com.myhealthinsure.domain.model.MemberPrompt.Kind.NAME_CONDITION,
                List.of("Knee MRI Scan"), List.of("Lateral Meniscus Tear", "Medial Meniscus Tear")));

        assertThat(prompt.finalResponse()).isEqualTo("🩺 Which condition is the Knee MRI Scan for? Coverage "
                + "depends on it. Reply with the condition, for example: Lateral Meniscus Tear or Medial Meniscus Tear.");
        assertThat(prompt.awaiting()).isEqualTo("condition");
    }

    @Test
    void severalMissingPlanYearsAreNamedTogether() {
        assertThat(ChatController.planYearNotFoundNotice(
                        new com.myhealthinsure.domain.error.PlanYearNotFoundException(List.of(2028, 2029), 2027)))
                .isEqualTo("📅 Plan years 2028 and 2029 don't exist: your plan's latest plan year is 2027. "
                        + "Ask about 2027 or an earlier year.");
    }

    @Test
    void emptyQueryGetsAMessageWithoutRunningThePipeline() throws Exception {
        FakeGraphStore store = FakeGraphStore.returning(List.of(MRI_RULE));
        current.store = store;

        askQuery("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.final_response").value("⚠️ Error: The request payload was empty."))
                .andExpect(jsonPath("$.routing_path_taken").doesNotExist());
        assertThat(store.searches).isEmpty();
    }

    @Test
    void missingUserQueryFieldIsTreatedAsEmpty() throws Exception {
        ask("{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.final_response").value("⚠️ Error: The request payload was empty."));
    }

    @Test
    void unknownRequestFieldsAreRejected() throws Exception {
        ask("{\"user_query\": \"" + QUERY + "\", \"member_id\": \"123\"}").andExpect(status().isUnprocessableContent());
    }

    @Test
    void malformedJsonIsRejected() throws Exception {
        ask("{not json").andExpect(status().isUnprocessableContent());
    }

    @Test
    void unexpectedPipelineCrashReturns500WithDetail() throws Exception {
        current.chat = new FakeChatModel() {
            @Override
            public org.springframework.ai.chat.model.ChatResponse call(org.springframework.ai.chat.prompt.Prompt prompt) {
                throw new IllegalStateException("llm down");
            }
        };

        askQuery(QUERY)
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("llm down")));
    }

    @Test
    void health() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("healthy"));
    }

    // --- Authentication -----------------------------------------------------------

    @Test
    void chatWithoutABearerTokenIs401AndRunsNothing() throws Exception {
        FakeGraphStore store = FakeGraphStore.returning(List.of(MRI_RULE));
        current.store = store;

        mvc.perform(chat("{\"user_query\": \"" + QUERY + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.detail").value("Missing bearer token."));
        assertThat(store.searches).isEmpty();
    }

    @Test
    void chatWithAnInvalidBearerTokenIs401AndRunsNothing() throws Exception {
        FakeGraphStore store = FakeGraphStore.returning(List.of(MRI_RULE));
        current.store = store;

        mvc.perform(chat("{\"user_query\": \"" + QUERY + "\"}").header("Authorization", "Bearer forged"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.detail").value("Invalid bearer token."));
        assertThat(store.searches).isEmpty();
    }

    @Test
    void nonBearerAuthorizationIs401() throws Exception {
        mvc.perform(chat("{\"user_query\": \"" + QUERY + "\"}").header("Authorization", "Basic dXNlcjpwYXNz"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void healthNeedsNoToken() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk());
    }

    @Test
    void corsPreflightFromTheUiIsAllowed() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options("/api/v1/chat")
                        .header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,content-type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"));
    }
}
