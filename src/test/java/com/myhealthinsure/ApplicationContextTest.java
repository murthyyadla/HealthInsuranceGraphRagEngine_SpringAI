package com.myhealthinsure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.service.CoverageInquiryService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/** The production wiring starts without reaching Neo4j, Chroma, OpenAI or the JWKS endpoint. */
class ApplicationContextTest {

    static ConfigurableApplicationContext start(String... args) {
        SpringApplication app = new SpringApplication(MyHealthInsureApplication.class);
        app.setWebApplicationType(WebApplicationType.SERVLET);
        return app.run(args);
    }

    @Test
    void productionWiringStartsWithEveryAdapter() {
        try (ConfigurableApplicationContext context = start(
                "--server.port=0",
                "--spring.ai.openai.api-key=test-key",
                "--app.jwt.jwks-url=http://127.0.0.1:1/jwks.json",
                "--app.neo4j.uri=bolt://127.0.0.1:1",
                "--app.handbook.chroma-url=http://127.0.0.1:1")) {
            assertThat(context.getBean(CoverageInquiryService.class)).isNotNull();
            assertThat(context.getBean(CoverageLanguageModel.class)).isNotNull();
            assertThat(context.getBean(GraphStore.class)).isNotNull();
            assertThat(context.getBean(HandbookRetriever.class)).isNotNull();
            assertThat(context.getBean(JwtDecoder.class)).isNotNull();
        }
    }

    @Test
    void refusesToStartWithoutAJwksUrl() {
        assertThatThrownBy(() -> start("--server.port=0", "--spring.ai.openai.api-key=test-key").close())
                .hasRootCauseMessage("JWT_JWKS_URL must be set: the chat API only accepts verified tokens.");
    }
}
