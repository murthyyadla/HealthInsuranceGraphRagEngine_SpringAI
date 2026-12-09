package com.myhealthinsure.adapter.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Prompts, replies and member ids never reach an exporter other than Langfuse's. */
class ContentRedactingSpanExporterTest {

    final InMemorySpanExporter jaeger = InMemorySpanExporter.create();
    final InMemorySpanExporter langfuse = InMemorySpanExporter.create();
    final SdkTracerProvider tracing = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(new ContentRedactingSpanExporter(jaeger)))
            .addSpanProcessor(SimpleSpanProcessor.create(langfuse))
            .build();

    @Test
    void contentIsRemovedAndEverythingElseKept() {
        tracing.get("test").spanBuilder("chat gpt-5-mini")
                .setAttribute(LangfuseAttributes.INPUT, "[{\"role\":\"user\",\"content\":\"MRI for my M23.22?\"}]")
                .setAttribute(LangfuseAttributes.OUTPUT, "Yes, 25% coinsurance")
                .setAttribute(LangfuseAttributes.USER_ID, "M-1001")
                .setAttribute(LangfuseAttributes.SESSION_ID, "conv-1")
                .setAttribute("gen_ai.request.model", "gpt-5-mini")
                .startSpan()
                .end();

        SpanData sent = jaeger.getFinishedSpanItems().get(0);
        assertThat(sent.getAttributes().asMap().keySet()).extracting(AttributeKey::getKey)
                .containsExactlyInAnyOrder(LangfuseAttributes.SESSION_ID, "gen_ai.request.model");
        assertThat(sent.getTotalAttributeCount()).isEqualTo(2);
        assertThat(sent.getName()).isEqualTo("chat gpt-5-mini");

        assertThat(langfuse.getFinishedSpanItems().get(0).getAttributes().asMap().keySet())
                .extracting(AttributeKey::getKey)
                .contains(LangfuseAttributes.INPUT, LangfuseAttributes.OUTPUT, LangfuseAttributes.USER_ID);
    }

    @Test
    void aSpanWithoutContentIsSentAsItIs() {
        tracing.get("test").spanBuilder("flow extract").setAttribute("step", "extract").startSpan().end();

        SpanData original = langfuse.getFinishedSpanItems().get(0);
        SpanData redacted = ContentRedactingSpanExporter.redact(original);

        assertThat(redacted).isSameAs(original);
        assertThat(jaeger.getFinishedSpanItems()).extracting(SpanData::getName).isEqualTo(List.of("flow extract"));
    }
}
