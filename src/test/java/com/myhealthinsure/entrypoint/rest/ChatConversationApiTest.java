package com.myhealthinsure.entrypoint.rest;

import static com.myhealthinsure.support.JwtTestSupport.claims;
import static com.myhealthinsure.support.JwtTestSupport.sign;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.myhealthinsure.adapter.auth.MemberJwtDecoders;
import com.myhealthinsure.adapter.auth.MemberJwtValidators;
import com.myhealthinsure.adapter.neo4j.OntologyTermMatcher;
import com.myhealthinsure.config.AppProperties;
import com.myhealthinsure.domain.model.RoutingPath;
import com.myhealthinsure.domain.port.PlanCalendar;
import com.myhealthinsure.entrypoint.security.SecurityConfig;
import com.myhealthinsure.service.CoverageInquiryService;
import com.myhealthinsure.support.FakeCoverageLanguageModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import com.myhealthinsure.support.JwtTestSupport;
import com.myhealthinsure.support.JwtTestSupport.JwksServer;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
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
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** POST /api/v1/chat across turns: a prompt, then the member's reply with its conversation id. */
@WebMvcTest(controllers = ChatController.class)
@Import({SecurityConfig.class, RestExceptionHandler.class, ChatConversationApiTest.Wiring.class})
class ChatConversationApiTest {

    static final JwksServer JWKS;

    static {
        try {
            JWKS = new JwksServer();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static final String TOKEN = sign(claims());
    static final FakeGraphStore STORE = FakeGraphStore.returning(
            List.of(Map.of("condition", "Lateral Meniscus Tear", "procedure", "Knee MRI Scan")));
    static final JsonMapper JSON = JsonMapper.builder().build();

    @TestConfiguration
    @EnableConfigurationProperties(AppProperties.class)
    static class Wiring {

        @Bean
        JwtDecoder jwtDecoder() {
            return MemberJwtDecoders.fromJwksUrl(
                    JWKS.url(),
                    List.of("RS256"),
                    Duration.ofSeconds(2),
                    MemberJwtValidators.create(JwtTestSupport.ISSUER, JwtTestSupport.AUDIENCE, Duration.ZERO));
        }

        @Bean
        CoverageInquiryService coverageInquiryService() {
            return CoverageInquiryService.build(
                    new FakeCoverageLanguageModel(List.of(), List.of()),
                    STORE,
                    FakeRetriever.returning(List.of()),
                    new OntologyTermMatcher(),
                    PlanCalendar.NONE,
                    memberId -> List.of("M23.22"),
                    Clock.systemUTC());
        }
    }

    @Autowired
    MockMvc mvc;

    ResultActions ask(String body) throws Exception {
        return mvc.perform(post("/api/v1/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("Authorization", "Bearer " + TOKEN));
    }

    @Test
    void theMemberApprovesTheRecordsConditionAndTheFlowResumes() throws Exception {
        String prompt = ask("{\"user_query\": \"Do I need prior authorization for an MRI?\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.awaiting").value("condition_approval"))
                .andExpect(jsonPath("$.final_response").value(org.hamcrest.Matchers.startsWith(
                        "🩺 Your health record shows Lateral Meniscus Tear.")))
                .andExpect(jsonPath("$.routing_path_taken").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String conversationId = JSON.readTree(prompt).get("conversation_id").asString();
        assertThat(STORE.searches).isEmpty();

        ask("{\"user_query\": \"yes\", \"conversation_id\": \"" + conversationId + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routing_path_taken").value(RoutingPath.GRAPH.label()))
                .andExpect(jsonPath("$.extracted_entities[1]").value("Lateral Meniscus Tear"))
                .andExpect(jsonPath("$.conversation_id").doesNotExist());
        assertThat(STORE.searches).containsExactly(List.of("Knee MRI Scan", "Lateral Meniscus Tear"));
    }

    @Test
    void aConversationIdTheApiDidNotIssueIsRejected() throws Exception {
        ask("{\"user_query\": \"yes\", \"conversation_id\": \"../../etc\"}")
                .andExpect(status().isUnprocessableContent());
    }
}
