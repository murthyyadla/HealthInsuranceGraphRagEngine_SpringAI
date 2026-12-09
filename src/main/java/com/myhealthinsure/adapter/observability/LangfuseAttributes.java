package com.myhealthinsure.adapter.observability;

import java.util.Set;

/**
 * Span attributes Langfuse reads (its OpenTelemetry mapping); {@link LangSmithSpanExporter} renames
 * them to LangSmith's.
 */
public final class LangfuseAttributes {

    public static final String TRACE_NAME = "langfuse.trace.name";
    public static final String SESSION_ID = "langfuse.session.id";
    public static final String USER_ID = "langfuse.user.id";
    public static final String OBSERVATION_TYPE = "langfuse.observation.type";
    public static final String INPUT = "langfuse.observation.input";
    public static final String OUTPUT = "langfuse.observation.output";

    /**
     * The attributes that hold members' identifiers or health information: only Langfuse and
     * LangSmith receive them, each only when its content capture is on.
     */
    public static final Set<String> CONTENT = Set.of(USER_ID, INPUT, OUTPUT);

    private LangfuseAttributes() {}
}
