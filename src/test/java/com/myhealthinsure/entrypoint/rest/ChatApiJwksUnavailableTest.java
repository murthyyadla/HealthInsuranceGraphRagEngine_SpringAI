package com.myhealthinsure.entrypoint.rest;

import static com.myhealthinsure.support.JwtTestSupport.claims;
import static com.myhealthinsure.support.JwtTestSupport.sign;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.myhealthinsure.adapter.auth.MemberJwtDecoders;
import com.myhealthinsure.adapter.auth.MemberJwtValidators;
import com.myhealthinsure.config.AppProperties;
import com.myhealthinsure.entrypoint.security.SecurityConfig;
import com.myhealthinsure.service.CoverageInquiryService;
import com.myhealthinsure.support.FakeCoverageLanguageModel;
import com.myhealthinsure.support.FakeGraphStore;
import com.myhealthinsure.support.FakeRetriever;
import com.myhealthinsure.support.JwtTestSupport;
import com.myhealthinsure.support.JwtTestSupport.JwksServer;
import java.time.Duration;
import java.util.List;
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

/** POST /api/v1/chat when the issuer's JWKS endpoint can't be reached. */
@WebMvcTest(controllers = ChatController.class)
@Import({SecurityConfig.class, RestExceptionHandler.class, ChatApiJwksUnavailableTest.Wiring.class})
class ChatApiJwksUnavailableTest {

    static final FakeGraphStore STORE = FakeGraphStore.returning(List.of());

    @TestConfiguration
    @EnableConfigurationProperties(AppProperties.class)
    static class Wiring {

        @Bean
        JwtDecoder jwtDecoder() throws Exception {
            String unreachable;
            try (JwksServer closed = new JwksServer()) {
                unreachable = closed.url();
            }
            return MemberJwtDecoders.fromJwksUrl(
                    unreachable,
                    List.of("RS256"),
                    Duration.ofSeconds(2),
                    MemberJwtValidators.create(JwtTestSupport.ISSUER, JwtTestSupport.AUDIENCE, Duration.ZERO));
        }

        @Bean
        CoverageInquiryService coverageInquiryService() {
            return CoverageInquiryService.build(
                    new FakeCoverageLanguageModel(List.of("meniscus tear"), List.of()),
                    STORE,
                    FakeRetriever.returning(List.of()));
        }
    }

    @Autowired
    MockMvc mvc;

    @Test
    void anUnreachableJwksIs503WithAJsonDetailAndRunsNothing() throws Exception {
        // Regression: Spring Security rethrew the JWKS fetch failure, so callers got a bare 500
        // in Spring's own error format instead of the API's {"detail": ...}.
        mvc.perform(post("/api/v1/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"user_query\": \"Is a knee MRI covered?\"}")
                        .header("Authorization", "Bearer " + sign(claims())))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.detail").value("Token verification is unavailable; try again shortly."));
        assertThat(STORE.searches).isEmpty();
    }
}
