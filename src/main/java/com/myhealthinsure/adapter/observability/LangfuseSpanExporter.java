package com.myhealthinsure.adapter.observability;

import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Collection;

/**
 * Sends spans to Langfuse's OTLP/HTTP endpoint, signed with a project's API keys. Its own type,
 * not an {@link OtlpHttpSpanExporter} bean: that would stand in for Spring Boot's exporter (Jaeger)
 * instead of running beside it.
 */
public final class LangfuseSpanExporter implements SpanExporter {

    private final SpanExporter delegate;

    /**
     * @param endpoint e.g. {@code http://langfuse-web:3000/api/public/otel/v1/traces}
     * @param timeout for each export, connecting included
     */
    public LangfuseSpanExporter(String endpoint, String publicKey, String secretKey, Duration timeout) {
        this(OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint)
                .addHeader("Authorization", authorization(publicKey, secretKey))
                // Without it, Langfuse may take minutes to show a trace.
                .addHeader("x-langfuse-ingestion-version", "4")
                .setConnectTimeout(timeout)
                .setTimeout(timeout)
                .build());
    }

    LangfuseSpanExporter(SpanExporter delegate) {
        this.delegate = delegate;
    }

    static String authorization(String publicKey, String secretKey) {
        String credentials = publicKey + ":" + secretKey;
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        return delegate.export(spans);
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }
}
