package com.myhealthinsure.adapter.observability;

import com.myhealthinsure.domain.port.FlowTracer;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Each flow step as a Micrometer observation ("coverage.flow.step", tag {@code step}), which the
 * OpenTelemetry bridge turns into a span: the model, FHIR and database calls a step makes nest
 * under it.
 */
public final class MicrometerFlowTracer implements FlowTracer {

    static final String NAME = "coverage.flow.step";

    private final ObservationRegistry registry;
    private final ContextSnapshotFactory snapshots = ContextSnapshotFactory.builder().build();

    public MicrometerFlowTracer(ObservationRegistry registry) {
        this.registry = registry;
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
