package com.myhealthinsure.adapter.observability;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.Collection;
import java.util.List;

/**
 * An exporter that never sends {@link LangfuseAttributes#CONTENT}: put in front of every
 * exporter not cleared to receive prompts and answers (Jaeger always; Langfuse and LangSmith unless
 * their capture is on).
 */
public final class ContentRedactingSpanExporter implements SpanExporter {

    private final SpanExporter delegate;

    public ContentRedactingSpanExporter(SpanExporter delegate) {
        this.delegate = delegate;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        List<SpanData> redacted = spans.stream().map(ContentRedactingSpanExporter::redact).toList();
        return delegate.export(redacted);
    }

    static SpanData redact(SpanData span) {
        if (LangfuseAttributes.CONTENT.stream().noneMatch(key -> span.getAttributes().asMap().keySet().stream()
                .anyMatch(attribute -> attribute.getKey().equals(key)))) {
            return span;
        }
        Attributes kept = span.getAttributes().toBuilder()
                .removeIf(key -> LangfuseAttributes.CONTENT.contains(key.getKey()))
                .build();
        return new DelegatingSpanData(span) {
            @Override
            public Attributes getAttributes() {
                return kept;
            }

            @Override
            public int getTotalAttributeCount() {
                return kept.size();
            }
        };
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }

    /** The exporter this one sends to. */
    public SpanExporter delegate() {
        return delegate;
    }
}
