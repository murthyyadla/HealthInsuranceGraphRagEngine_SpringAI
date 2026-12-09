package com.myhealthinsure.entrypoint.wiring;

import com.myhealthinsure.adapter.observability.ChatContentObservationFilter;
import com.myhealthinsure.adapter.observability.ContentRedactingSpanExporter;
import com.myhealthinsure.adapter.observability.LangSmithSpanExporter;
import com.myhealthinsure.adapter.observability.LangfuseSpanExporter;
import com.myhealthinsure.adapter.observability.SessionObservationFilter;
import com.myhealthinsure.config.AppProperties;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Langfuse and LangSmith, each when its {@code otlp-endpoint} is set: a span exporter beside Spring
 * Boot's (Jaeger). When either captures content, prompts and replies are put on the model calls'
 * spans, and removed from every exporter that isn't cleared to receive them.
 */
@Configuration
@ConditionalOnWebApplication
public class LlmObservabilityWiring {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(LlmObservabilityWiring.class);

    private static final String LANGFUSE_ON = "!'${app.langfuse.otlp-endpoint:}'.isBlank()";
    private static final String LANGSMITH_ON = "!'${app.langsmith.otlp-endpoint:}'.isBlank()";
    private static final String LANGFUSE_RECEIVES_CONTENT =
            "(" + LANGFUSE_ON + " and ${app.langfuse.capture-content:false})";
    private static final String LANGSMITH_RECEIVES_CONTENT =
            "(" + LANGSMITH_ON + " and ${app.langsmith.capture-content:false})";
    private static final String CONTENT_RECORDED =
            LANGFUSE_RECEIVES_CONTENT + " or " + LANGSMITH_RECEIVES_CONTENT;

    @Bean(destroyMethod = "")
    @ConditionalOnExpression(LANGFUSE_ON)
    LangfuseSpanExporter langfuseSpanExporter(AppProperties properties) {
        AppProperties.Langfuse langfuse = properties.langfuse();
        log.atInfo()
                .addKeyValue("endpoint", langfuse.otlpEndpoint())
                .addKeyValue("capture_content", langfuse.captureContent())
                .log("Traces also sent to Langfuse");
        // Shut down by the tracing SDK with the other exporters, not by the context.
        return new LangfuseSpanExporter(
                langfuse.otlpEndpoint(), langfuse.publicKey(), langfuse.secretKey(), langfuse.timeout());
    }

    @Bean(destroyMethod = "")
    @ConditionalOnExpression(LANGSMITH_ON)
    LangSmithSpanExporter langSmithSpanExporter(AppProperties properties) {
        AppProperties.Langsmith langsmith = properties.langsmith();
        log.atInfo()
                .addKeyValue("endpoint", langsmith.otlpEndpoint())
                .addKeyValue("project", langsmith.project().isBlank() ? "default" : langsmith.project())
                .addKeyValue("capture_content", langsmith.captureContent())
                .log("Traces also sent to LangSmith");
        return new LangSmithSpanExporter(
                langsmith.otlpEndpoint(), langsmith.apiKey(), langsmith.project(), langsmith.timeout());
    }

    @Bean
    SessionObservationFilter sessionObservationFilter() {
        return new SessionObservationFilter();
    }

    @Bean
    @ConditionalOnExpression(CONTENT_RECORDED)
    ChatContentObservationFilter chatContentObservationFilter() {
        return new ChatContentObservationFilter();
    }

    /** Every span exporter not cleared for the member's text loses it before it sends. */
    @Bean
    @ConditionalOnExpression(CONTENT_RECORDED)
    static BeanPostProcessor redactContentFromOtherExporters(
            @org.springframework.beans.factory.annotation.Value("#{" + LANGFUSE_RECEIVES_CONTENT + "}")
                    boolean langfuseCleared,
            @org.springframework.beans.factory.annotation.Value("#{" + LANGSMITH_RECEIVES_CONTENT + "}")
                    boolean langSmithCleared) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                boolean cleared = (bean instanceof LangfuseSpanExporter && langfuseCleared)
                        || (bean instanceof LangSmithSpanExporter && langSmithCleared)
                        || bean instanceof ContentRedactingSpanExporter;
                return bean instanceof SpanExporter exporter && !cleared
                        ? new ContentRedactingSpanExporter(exporter)
                        : bean;
            }
        };
    }
}
