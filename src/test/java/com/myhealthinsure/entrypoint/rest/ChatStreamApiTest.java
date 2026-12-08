package com.myhealthinsure.entrypoint.rest;

import static com.myhealthinsure.support.JwtTestSupport.claims;
import static com.myhealthinsure.support.JwtTestSupport.sign;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.myhealthinsure.adapter.auth.MemberJwtDecoders;
import com.myhealthinsure.adapter.auth.MemberJwtValidators;
import com.myhealthinsure.adapter.llm.SpringAiCoverageLanguageModel;
import com.myhealthinsure.config.AppProperties;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import com.myhealthinsure.entrypoint.security.SecurityConfig;
import com.myhealthinsure.entrypoint.wiring.CoverageWiring;
import com.myhealthinsure.service.CoverageInquiryService;
import com.myhealthinsure.support.FakeChatModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import com.myhealthinsure.support.JwtTestSupport;
import com.myhealthinsure.support.JwtTestSupport.JwksServer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * POST /api/v1/chat/stream through the real security chain, controller, service and Spring AI
 * adapter, with the chat model (which streams its reply in pieces), graph store and retriever faked.
 */
@WebMvcTest(controllers = ChatStreamController.class)
@Import({SecurityConfig.class, RestExceptionHandler.class, ChatStreamApiTest.Wiring.class})
class ChatStreamApiTest {

    static final Map<String, Object> MRI_RULE = Map.of(
            "condition", "Lateral Meniscus Tear", "procedure", "Knee MRI Scan", "coinsurance", "20%");
    static final List<String> HANDBOOK = List.of("Imaging (CT/PET scans, MRIs): 45% coinsurance");
    static final JwksServer JWKS = startJwks();
    static final String TOKEN = sign(claims());
    static final JsonMapper JSON = JsonMapper.builder().build();

    /** One streamed event: its name and JSON body. */
    record Event(String name, JsonNode body) {}

    /** Ports swapped per test; the service bean delegates to whatever is current. */
    static final class Current {
        FakeChatModel chat = new FakeChatModel();
        FakeGraphStore store = FakeGraphStore.returning(List.of());
        FakeRetriever retriever = FakeRetriever.returning(HANDBOOK);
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

        /** Runs each stream on the request thread, so a test reads every event it produced. */
        @Bean(name = CoverageWiring.CHAT_STREAM_EXECUTOR)
        TaskExecutor chatStreamExecutor() {
            return new SyncTaskExecutor();
        }

        @Bean
        CoverageInquiryService coverageInquiryService(Current current) {
            return new Object() {
                CoverageInquiryService build() {
                    return CoverageInquiryService.build(
                            new com.myhealthinsure.domain.port.CoverageLanguageModel() {
                                SpringAiCoverageLanguageModel llm() {
                                    return new SpringAiCoverageLanguageModel(ChatClient.create(current.chat));
                                }

                                @Override
                                public com.myhealthinsure.domain.model.ClinicalTerms extractTerms(String q) {
                                    return llm().extractTerms(q);
                                }

                                @Override
                                public java.util.Optional<String> answerFromGraph(
                                        String q, List<Map<String, Object>> records) {
                                    return llm().answerFromGraph(q, records);
                                }

                                @Override
                                public java.util.Optional<String> answerFromGraph(
                                        String q,
                                        List<Map<String, Object>> records,
                                        com.myhealthinsure.domain.port.AnswerTokens tokens) {
                                    return llm().answerFromGraph(q, records, tokens);
                                }

                                @Override
                                public String answerFromHandbook(String q, String context) {
                                    return llm().answerFromHandbook(q, context);
                                }

                                @Override
                                public String answerFromHandbook(
                                        String q, String context, com.myhealthinsure.domain.port.AnswerTokens tokens) {
                                    return llm().answerFromHandbook(q, context, tokens);
                                }
                            },
                            new com.myhealthinsure.domain.port.GraphStore() {
                                @Override
                                public List<Map<String, Object>> findCoverage(
                                        String planId, List<String> terms, List<Integer> planYears) {
                                    return current.store.findCoverage(planId, terms, planYears);
                                }

                                @Override
                                public String coverageQuery() {
                                    return current.store.coverageQuery();
                                }
                            },
                            (planId, query) -> current.retriever.retrieve(planId, query),
                            QuestionTermMatcher.NONE,
                            Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC));
                }
            }.build();
        }
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    Current current;

    @BeforeEach
    void reset() {
        current.chat = new FakeChatModel(List.of("meniscus tear"), List.of("Imaging"));
        current.store = FakeGraphStore.returning(List.of());
        current.retriever = FakeRetriever.returning(HANDBOOK);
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

    List<Event> stream(String query) throws Exception {
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("Authorization", "Bearer " + TOKEN)
                        .content(JSON.writeValueAsString(Map.of("user_query", query))))
                .andExpect(request().asyncStarted())
                .andReturn();
        String body = mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return parse(body);
    }

    /** Server-Sent Events: blank-line separated, each with an "event:" and a "data:" line. */
    static List<Event> parse(String body) {
        List<Event> events = new ArrayList<>();
        for (String block : body.split("\n\n")) {
            String name = null;
            StringBuilder data = new StringBuilder();
            for (String line : block.split("\n")) {
                if (line.startsWith("event:")) {
                    name = line.substring("event:".length()).strip();
                } else if (line.startsWith("data:")) {
                    data.append(line.substring("data:".length()));
                }
            }
            if (name != null) {
                events.add(new Event(name, JSON.readTree(data.toString())));
            }
        }
        return events;
    }

    static String streamedText(List<Event> events) {
        StringBuilder text = new StringBuilder();
        events.stream().filter(e -> e.name().equals("token")).forEach(e -> text.append(e.body().get("text").asText()));
        return text.toString();
    }

    @Test
    void aGraphAnswerStreamsInPiecesThenEndsWithTheChatResponse() throws Exception {
        current.store = FakeGraphStore.returning(List.of(MRI_RULE));

        List<Event> events = stream("Is a knee MRI covered for a meniscus tear?");

        Event last = events.get(events.size() - 1);
        assertThat(last.name()).isEqualTo("answer");
        assertThat(last.body().get("routing_path_taken").asText()).isEqualTo("Graph Ontology Path (Neo4j)");
        assertThat(last.body().get("plan_id").asText()).isEqualTo("PPO-GOLD");
        assertThat(events.stream().filter(e -> e.name().equals("token")).count()).isGreaterThan(1);
        assertThat(streamedText(events)).isEqualTo(last.body().get("final_response").asText()).contains("20%");
    }

    @Test
    void aDeclinedGraphAnswerStreamsOnlyTheHandbookAnswer() throws Exception {
        current.store = FakeGraphStore.returning(List.of(MRI_RULE));
        current.chat.graphAnswerReply = SpringAiCoverageLanguageModel.NO_APPLICABLE_RULE;

        List<Event> events = stream("Is a shoulder MRI covered?");

        Event last = events.get(events.size() - 1);
        assertThat(last.body().get("routing_path_taken").asText()).isEqualTo("Vector Fallback Path (ChromaDB)");
        assertThat(streamedText(events))
                .isEqualTo(last.body().get("final_response").asText())
                .contains("45% coinsurance")
                .doesNotContain(SpringAiCoverageLanguageModel.NO_APPLICABLE_RULE);
    }

    @Test
    void aFuturePlanYearGetsTheNoticeAndNoTokens() throws Exception {
        current.chat.planYears = List.of(2027);

        List<Event> events = stream("torn meniscus MRI in 2027?");

        assertThat(events).extracting(Event::name).containsExactly("notice");
        assertThat(events.get(0).body().get("final_response").asText()).startsWith("📅 Plan year 2027 doesn't exist");
        assertThat(current.store.searches).isEmpty();
    }

    @Test
    void anEmptyQuestionGetsTheEmptyQuestionNotice() throws Exception {
        List<Event> events = stream("");

        assertThat(events).extracting(Event::name).containsExactly("notice");
        assertThat(events.get(0).body().get("final_response").asText())
                .isEqualTo(ChatController.EMPTY_QUERY_NOTICE);
    }

    @Test
    void aModelFailureEndsTheStreamWithAnErrorEvent() throws Exception {
        current.chat = new FakeChatModel() {
            @Override
            public reactor.core.publisher.Flux<org.springframework.ai.chat.model.ChatResponse> stream(
                    org.springframework.ai.chat.prompt.Prompt prompt) {
                return reactor.core.publisher.Flux.error(new IllegalStateException("upstream 500"));
            }
        };

        List<Event> events = stream("Is a CT scan covered?");

        Event last = events.get(events.size() - 1);
        assertThat(last.name()).isEqualTo("error");
        assertThat(last.body().get("detail").asText()).isEqualTo(ChatStreamController.UNAVAILABLE);
    }

    @Test
    void streamingNeedsAToken() throws Exception {
        mvc.perform(post("/api/v1/chat/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"user_query\": \"Is a knee MRI covered?\"}"))
                .andExpect(status().isUnauthorized());
    }
}
