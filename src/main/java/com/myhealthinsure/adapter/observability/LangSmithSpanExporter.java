package com.myhealthinsure.adapter.observability;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporterBuilder;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Duration;
import java.util.Collection;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends spans to LangSmith's OTLP/HTTP endpoint, with Langfuse's attributes renamed to LangSmith's.
 * Its own type for the reason {@link LangfuseSpanExporter} is.
 */
public final class LangSmithSpanExporter implements SpanExporter {

    private static final String LANGFUSE_PREFIX = "langfuse.";
    /** What Spring AI names a model call's operation. */
    private static final AttributeKey<String> OPERATION = AttributeKey.stringKey("gen_ai.operation.name");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SpanExporter delegate;

    /**
     * @param endpoint e.g. {@code https://api.smith.langchain.com/otel/v1/traces}
     * @param project blank for the workspace's default project
     * @param timeout for each export, connecting included
     */
    public LangSmithSpanExporter(String endpoint, String apiKey, String project, Duration timeout) {
        this(otlp(endpoint, apiKey, project, timeout));
    }

    LangSmithSpanExporter(SpanExporter delegate) {
        this.delegate = delegate;
    }

    private static SpanExporter otlp(String endpoint, String apiKey, String project, Duration timeout) {
        OtlpHttpSpanExporterBuilder builder = OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint)
                .addHeader("x-api-key", apiKey)
                .setConnectTimeout(timeout)
                .setTimeout(timeout);
        if (project != null && !project.isBlank()) {
            builder.addHeader("Langsmith-Project", project.strip());
        }
        return builder.build();
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        return delegate.export(spans.stream().map(LangSmithSpanExporter::renamed).toList());
    }

    private static SpanData renamed(SpanData span) {
        Attributes attributes = langSmithAttributes(span.getAttributes());
        return new DelegatingSpanData(span) {
            @Override
            public Attributes getAttributes() {
                return attributes;
            }

            @Override
            public int getTotalAttributeCount() {
                return attributes.size();
            }
        };
    }

    /**
     * The span's attributes as LangSmith reads them: Langfuse's become LangSmith's run name, run
     * type, thread and user metadata, inputs and outputs; the others (gen_ai.*, step, http.*) are
     * kept.
     */
    static Attributes langSmithAttributes(Attributes original) {
        AttributesBuilder converted =
                original.toBuilder().removeIf(key -> key.getKey().startsWith(LANGFUSE_PREFIX));
        boolean modelCall = "chat".equals(original.get(OPERATION));
        if (modelCall) {
            converted.put("langsmith.span.kind", "llm");
        } else if ("agent".equals(value(original, LangfuseAttributes.OBSERVATION_TYPE))) {
            converted.put("langsmith.span.kind", "chain");
        }
        rename(original, LangfuseAttributes.TRACE_NAME, converted, "langsmith.trace.name");
        // LangSmith groups runs into a thread by this metadata key (its "session" means project).
        rename(original, LangfuseAttributes.SESSION_ID, converted, "langsmith.metadata.thread_id");
        rename(original, LangfuseAttributes.USER_ID, converted, "langsmith.metadata.user_id");
        if (modelCall) {
            putMessages(converted, value(original, LangfuseAttributes.INPUT));
            String reply = value(original, LangfuseAttributes.OUTPUT);
            if (reply != null) {
                converted.put("gen_ai.completion.0.role", "assistant");
                converted.put("gen_ai.completion.0.content", reply);
            }
        } else {
            rename(original, LangfuseAttributes.INPUT, converted, "input.value");
            rename(original, LangfuseAttributes.OUTPUT, converted, "output.value");
        }
        return converted.build();
    }

    /** The messages {@link ChatContentObservationFilter} recorded; none when it isn't that. */
    private static void putMessages(AttributesBuilder converted, String messages) {
        if (messages == null) {
            return;
        }
        JsonNode parsed;
        try {
            parsed = JSON.readTree(messages);
        } catch (JacksonException e) {
            return;
        }
        if (!parsed.isArray()) {
            return;
        }
        int n = 0;
        for (JsonNode message : parsed) {
            converted.put("gen_ai.prompt." + n + ".role", message.path("role").asString(""));
            converted.put("gen_ai.prompt." + n + ".content", message.path("content").asString(""));
            n++;
        }
    }

    private static void rename(Attributes original, String from, AttributesBuilder converted, String to) {
        String value = value(original, from);
        if (value != null) {
            converted.put(to, value);
        }
    }

    private static String value(Attributes attributes, String key) {
        return attributes.get(AttributeKey.stringKey(key));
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
