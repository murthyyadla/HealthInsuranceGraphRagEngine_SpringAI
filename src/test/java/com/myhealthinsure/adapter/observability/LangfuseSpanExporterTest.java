package com.myhealthinsure.adapter.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Spans go to Langfuse's OTLP endpoint, signed with the project's keys, on a local server. */
class LangfuseSpanExporterTest {

    final CopyOnWriteArrayList<String> received = new CopyOnWriteArrayList<>();
    HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void spansArePostedWithBasicAuthAndTheRealTimeIngestionHeader() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/public/otel/v1/traces", exchange -> {
            received.add(exchange.getRequestMethod() + " "
                    + exchange.getRequestHeaders().getFirst("Authorization") + " "
                    + exchange.getRequestHeaders().getFirst("x-langfuse-ingestion-version"));
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/public/otel/v1/traces";
        var exporter = new LangfuseSpanExporter(endpoint, "pk-lf-test", "sk-lf-test", Duration.ofSeconds(2));
        var collected = InMemorySpanExporter.create();
        try (var tracing = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(collected)).build()) {
            tracing.get("test").spanBuilder("coverage inquiry").startSpan().end();
        }

        CompletableResultCode result = exporter.export(collected.getFinishedSpanItems());

        assertThat(result.join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
        assertThat(received).containsExactly("POST Basic cGstbGYtdGVzdDpzay1sZi10ZXN0 4");
        exporter.shutdown().join(5, TimeUnit.SECONDS);
    }

    @Test
    void anUnreachableLangfuseFailsTheExportWithinTheTimeout() {
        var exporter = new LangfuseSpanExporter(
                "http://127.0.0.1:1/api/public/otel/v1/traces", "pk", "sk", Duration.ofMillis(500));
        var collected = InMemorySpanExporter.create();
        try (var tracing = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(collected)).build()) {
            tracing.get("test").spanBuilder("x").startSpan().end();
        }

        long started = System.nanoTime();
        CompletableResultCode result = exporter.export(collected.getFinishedSpanItems()).join(10, TimeUnit.SECONDS);

        assertThat(result.isSuccess()).isFalse();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        exporter.shutdown();
    }
}
