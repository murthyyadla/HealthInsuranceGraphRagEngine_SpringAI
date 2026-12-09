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

    static final String[] BASE = {
        "--server.port=0",
        "--spring.ai.openai.api-key=test-key",
        "--app.jwt.jwks-url=http://127.0.0.1:1/jwks.json",
        "--app.neo4j.uri=bolt://127.0.0.1:1",
        "--app.handbook.chroma-url=http://127.0.0.1:1",
        "--management.opentelemetry.tracing.export.otlp.endpoint=http://127.0.0.1:1/v1/traces"
    };

    static String[] with(String... more) {
        String[] args = java.util.Arrays.copyOf(BASE, BASE.length + more.length);
        System.arraycopy(more, 0, args, BASE.length, more.length);
        return args;
    }

    static java.util.List<Class<?>> exporters(ConfigurableApplicationContext context) {
        return context.getBeansOfType(io.opentelemetry.sdk.trace.export.SpanExporter.class).values().stream()
                .<Class<?>>map(Object::getClass)
                .toList();
    }

    @Test
    void withLangfuseAndContentCaptureOnlyLangfuseGetsTheContent() {
        try (ConfigurableApplicationContext context = start(with(
                "--app.langfuse.otlp-endpoint=http://127.0.0.1:1/api/public/otel/v1/traces",
                "--app.langfuse.public-key=pk", "--app.langfuse.secret-key=sk",
                "--app.langfuse.capture-content=true"))) {
            assertThat(exporters(context)).containsExactlyInAnyOrder(
                    com.myhealthinsure.adapter.observability.LangfuseSpanExporter.class,
                    com.myhealthinsure.adapter.observability.ContentRedactingSpanExporter.class);
            assertThat(context.getBeansOfType(
                    com.myhealthinsure.adapter.observability.ChatContentObservationFilter.class)).hasSize(1);
        }
    }

    @Test
    void withLangfuseButNoCaptureNoContentIsRecorded() {
        try (ConfigurableApplicationContext context = start(with(
                "--app.langfuse.otlp-endpoint=http://127.0.0.1:1/api/public/otel/v1/traces",
                "--app.langfuse.public-key=pk", "--app.langfuse.secret-key=sk"))) {
            assertThat(exporters(context))
                    .contains(com.myhealthinsure.adapter.observability.LangfuseSpanExporter.class)
                    .doesNotContain(com.myhealthinsure.adapter.observability.ContentRedactingSpanExporter.class);
            assertThat(context.getBeansOfType(
                    com.myhealthinsure.adapter.observability.ChatContentObservationFilter.class)).isEmpty();
        }
    }

    @Test
    void withoutLangfuseOnlyBootsExporterRuns() {
        try (ConfigurableApplicationContext context = start(with("--app.langfuse.capture-content=true"))) {
            assertThat(exporters(context)).hasSize(1)
                    .doesNotContain(com.myhealthinsure.adapter.observability.LangfuseSpanExporter.class,
                            com.myhealthinsure.adapter.observability.ContentRedactingSpanExporter.class);
            assertThat(context.getBeansOfType(
                    com.myhealthinsure.adapter.observability.ChatContentObservationFilter.class)).isEmpty();
        }
    }

    @Test
    void refusesToStartWithoutAJwksUrl() {
        assertThatThrownBy(() -> start("--server.port=0", "--spring.ai.openai.api-key=test-key").close())
                .hasRootCauseMessage("JWT_JWKS_URL must be set: the chat API only accepts verified tokens.");
    }

    @Test
    void enoughPassagesAreReadByDefaultToIncludeOneRankedThird() {
        // Regression: "What is the family deductible?" was answered $9,800, the drug deductible. The
        // passage with the overall one ($6,500) ranked third, and only two were read.
        try (ConfigurableApplicationContext context = start(with())) {
            assertThat(context.getBean(com.myhealthinsure.config.AppProperties.class).handbook().topK())
                    .isGreaterThan(3);
        }
    }

    static final String[] BOTH = {
        "--app.langfuse.otlp-endpoint=http://127.0.0.1:1/api/public/otel/v1/traces",
        "--app.langfuse.public-key=pk", "--app.langfuse.secret-key=sk", "--app.langfuse.capture-content=true",
        "--app.langsmith.otlp-endpoint=http://127.0.0.1:1/otel/v1/traces", "--app.langsmith.api-key=key"
    };

    @Test
    void langSmithGetsNoContentUntilItsOwnCaptureIsOn() {
        try (ConfigurableApplicationContext context = start(with(BOTH))) {
            assertThat(context.getBean("langSmithSpanExporter"))
                    .isInstanceOfSatisfying(
                            com.myhealthinsure.adapter.observability.ContentRedactingSpanExporter.class,
                            redacting -> assertThat(redacting.delegate()).isInstanceOf(
                                    com.myhealthinsure.adapter.observability.LangSmithSpanExporter.class));
            assertThat(context.getBean("langfuseSpanExporter"))
                    .isInstanceOf(com.myhealthinsure.adapter.observability.LangfuseSpanExporter.class);
        }
    }

    @Test
    void withLangSmithsCaptureAloneOnlyLangSmithGetsTheContent() {
        try (ConfigurableApplicationContext context = start(with(
                "--app.langfuse.otlp-endpoint=http://127.0.0.1:1/api/public/otel/v1/traces",
                "--app.langfuse.public-key=pk", "--app.langfuse.secret-key=sk",
                "--app.langsmith.otlp-endpoint=http://127.0.0.1:1/otel/v1/traces",
                "--app.langsmith.api-key=key", "--app.langsmith.capture-content=true"))) {
            assertThat(exporters(context)).containsExactlyInAnyOrder(
                    com.myhealthinsure.adapter.observability.LangSmithSpanExporter.class,
                    com.myhealthinsure.adapter.observability.ContentRedactingSpanExporter.class,
                    com.myhealthinsure.adapter.observability.ContentRedactingSpanExporter.class);
        }
    }
}
