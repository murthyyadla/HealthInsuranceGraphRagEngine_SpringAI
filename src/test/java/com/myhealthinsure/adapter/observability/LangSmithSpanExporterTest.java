package com.myhealthinsure.adapter.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** LangSmith gets the same spans as Langfuse, with the attributes renamed to its own. */
class LangSmithSpanExporterTest {

    static final Attributes RUN = Attributes.builder()
            .put(LangfuseAttributes.OBSERVATION_TYPE, "agent")
            .put(LangfuseAttributes.TRACE_NAME, "coverage inquiry")
            .put(LangfuseAttributes.SESSION_ID, "conv-1")
            .put(LangfuseAttributes.USER_ID, "M-1001")
            .put(LangfuseAttributes.INPUT, "MRI for my tear?")
            .put(LangfuseAttributes.OUTPUT, "Yes, covered")
            .put("step", "extract")
            .build();

    @Test
    void langfuseAttributesBecomeLangSmithsRunNameTypeThreadAndIo() {
        assertThat(LangSmithSpanExporter.langSmithAttributes(RUN)).isEqualTo(Attributes.builder()
                .put("langsmith.span.kind", "chain")
                .put("langsmith.trace.name", "coverage inquiry")
                .put("langsmith.metadata.thread_id", "conv-1")
                .put("langsmith.metadata.user_id", "M-1001")
                .put("input.value", "MRI for my tear?")
                .put("output.value", "Yes, covered")
                .put("step", "extract")
                .build());
    }

    @Test
    void aModelCallBecomesAnLlmRunWithItsMessagesModelAndTokens() {
        Attributes converted = LangSmithSpanExporter.langSmithAttributes(Attributes.builder()
                .put("gen_ai.operation.name", "chat")
                .put("gen_ai.request.model", "gpt-5-mini")
                .put("gen_ai.usage.input_tokens", "120")
                .put(LangfuseAttributes.INPUT,
                        "[{\"role\":\"system\",\"content\":\"Answer from {records}\"},{\"role\":\"user\",\"content\":\"MRI?\"}]")
                .put(LangfuseAttributes.OUTPUT, "Yes, 45% coinsurance")
                .build());

        assertThat(converted).isEqualTo(Attributes.builder()
                .put("gen_ai.operation.name", "chat")
                .put("gen_ai.request.model", "gpt-5-mini")
                .put("gen_ai.usage.input_tokens", "120")
                .put("langsmith.span.kind", "llm")
                .put("gen_ai.prompt.0.role", "system")
                .put("gen_ai.prompt.0.content", "Answer from {records}")
                .put("gen_ai.prompt.1.role", "user")
                .put("gen_ai.prompt.1.content", "MRI?")
                .put("gen_ai.completion.0.role", "assistant")
                .put("gen_ai.completion.0.content", "Yes, 45% coinsurance")
                .build());
    }

    @Test
    void aModelCallsInputThatIsNotMessagesIsLeftOut() {
        Attributes converted = LangSmithSpanExporter.langSmithAttributes(Attributes.builder()
                .put("gen_ai.operation.name", "chat").put(LangfuseAttributes.INPUT, "{not json").build());

        assertThat(converted).isEqualTo(Attributes.builder()
                .put("gen_ai.operation.name", "chat").put("langsmith.span.kind", "llm").build());
    }

    @Test
    void behindTheRedactorItNeverGetsContent() {
        var received = InMemorySpanExporter.create();
        var exporter = new ContentRedactingSpanExporter(new LangSmithSpanExporter(received));
        try (var tracing = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()) {
            tracing.get("test").spanBuilder("coverage inquiry").setAllAttributes(RUN).startSpan().end();

            assertThat(received.getFinishedSpanItems()).singleElement()
                    .satisfies(span -> assertThat(span.getAttributes()).isEqualTo(Attributes.builder()
                            .put("langsmith.span.kind", "chain")
                            .put("langsmith.trace.name", "coverage inquiry")
                            .put("langsmith.metadata.thread_id", "conv-1")
                            .put("step", "extract")
                            .build()));
        }
    }

    @Test
    void spansArePostedWithTheApiKeyAndProject() throws Exception {
        var received = new CopyOnWriteArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/otel/v1/traces", exchange -> {
            received.add(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("x-api-key") + " "
                    + exchange.getRequestHeaders().getFirst("Langsmith-Project"));
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            var collected = InMemorySpanExporter.create();
            try (var tracing =
                    SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(collected)).build()) {
                tracing.get("test").spanBuilder("coverage inquiry").startSpan().end();
                var exporter = new LangSmithSpanExporter(
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/otel/v1/traces",
                        "lsv2-test", "coverage-engine", Duration.ofSeconds(2));

                CompletableResultCode result = exporter.export(collected.getFinishedSpanItems());

                assertThat(result.join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
                exporter.shutdown().join(5, TimeUnit.SECONDS);
            }
        } finally {
            server.stop(0);
        }
        assertThat(received).containsExactly("POST lsv2-test coverage-engine");
    }
}
