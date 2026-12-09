package com.myhealthinsure.adapter.observability;

import com.myhealthinsure.domain.port.FlowTracer;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Each flow step as a Micrometer observation ("coverage.flow.step", tag {@code step}), which the
 * OpenTelemetry bridge turns into a span: the model, FHIR and database calls a step makes nest
 * under it.
 */
public final class MicrometerFlowTracer implements FlowTracer {

    static final String NAME = "coverage.flow.step";
    static final String RUN = "coverage.flow";

    private final ObservationRegistry registry;
    private final boolean captureContent;
    private final ContextSnapshotFactory snapshots = ContextSnapshotFactory.builder().build();

    /** Records no member identifiers or text. */
    public MicrometerFlowTracer(ObservationRegistry registry) {
        this(registry, false);
    }

    /**
     * @param captureContent whether a run also records the member id, their message and the reply
     *     (for Langfuse and LangSmith): protected health information
     */
    public MicrometerFlowTracer(ObservationRegistry registry, boolean captureContent) {
        this.registry = registry;
        this.captureContent = captureContent;
    }

    /**
     * The run as observation "coverage.flow": Langfuse's agent observation, in the session of the
     * conversation, so a paused run and its resumption are grouped. The observation the run is in (the
     * HTTP request) gets the session too: it is the trace's root, which LangSmith groups into threads.
     */
    @Override
    public <T> T run(Run run, Supplier<T> work, Function<? super T, String> output) {
        Observation enclosing = registry.getCurrentObservation();
        if (enclosing != null) {
            enclosing.highCardinalityKeyValue(LangfuseAttributes.SESSION_ID, run.conversationId());
        }
        Observation observation = Observation.createNotStarted(RUN, registry)
                .contextualName("coverage inquiry")
                .lowCardinalityKeyValue(LangfuseAttributes.OBSERVATION_TYPE, "agent")
                .highCardinalityKeyValue(LangfuseAttributes.TRACE_NAME, "coverage inquiry")
                .highCardinalityKeyValue(LangfuseAttributes.SESSION_ID, run.conversationId());
        if (captureContent) {
            observation
                    .highCardinalityKeyValue(LangfuseAttributes.USER_ID, run.memberId())
                    .highCardinalityKeyValue(LangfuseAttributes.INPUT, run.message());
        }
        return observation.observe(() -> {
            T result = work.get();
            if (captureContent) {
                observation.highCardinalityKeyValue(LangfuseAttributes.OUTPUT, output.apply(result));
            }
            return result;
        });
    }

    /** Tasks run with the submitter's context (current observation, trace, MDC) restored. */
    @Override
    public Executor propagating(Executor executor) {
        return task -> executor.execute(snapshots.captureAll().wrap(task));
    }

    @Override
    public <T> T step(String name, Supplier<T> work) {
        return Observation.createNotStarted(NAME, registry)
                .contextualName("flow " + name)
                .lowCardinalityKeyValue("step", name)
                .observe(work);
    }
}
