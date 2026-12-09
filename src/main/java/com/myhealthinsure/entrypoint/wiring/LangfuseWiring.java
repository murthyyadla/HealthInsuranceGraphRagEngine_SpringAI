package com.myhealthinsure.entrypoint.wiring;

import com.myhealthinsure.adapter.observability.ChatContentObservationFilter;
import com.myhealthinsure.adapter.observability.ContentRedactingSpanExporter;
import com.myhealthinsure.adapter.observability.LangfuseSpanExporter;
import com.myhealthinsure.config.AppProperties;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Langfuse, when {@code app.langfuse.otlp-endpoint} is set: a span exporter beside Spring Boot's
 * (Jaeger), and, when content capture is on, prompts and replies on the model calls' spans,
 * removed from every other exporter.
 */
@Configuration
@ConditionalOnWebApplication
@ConditionalOnExpression("!'${app.langfuse.otlp-endpoint:}'.isBlank()")
public class LangfuseWiring {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(LangfuseWiring.class);

    @Bean(destroyMethod = "")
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

    @Bean
    @ConditionalOnExpression("${app.langfuse.capture-content:false}")
    ChatContentObservationFilter chatContentObservationFilter() {
        return new ChatContentObservationFilter();
    }

    /** Every other span exporter (Jaeger's) loses the member's text before it sends. */
    @Bean
    @ConditionalOnExpression("${app.langfuse.capture-content:false}")
    static BeanPostProcessor redactContentFromOtherExporters() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof SpanExporter exporter
                        && !(bean instanceof LangfuseSpanExporter)
                        && !(bean instanceof ContentRedactingSpanExporter)) {
                    return new ContentRedactingSpanExporter(exporter);
                }
                return bean;
            }
        };
    }
}
