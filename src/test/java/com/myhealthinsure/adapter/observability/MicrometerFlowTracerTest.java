package com.myhealthinsure.adapter.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MicrometerFlowTracerTest {

    final List<String> stopped = new ArrayList<>();
    final List<Throwable> errors = new ArrayList<>();
    final ObservationRegistry registry = ObservationRegistry.create();

    {
        registry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onError(Observation.Context context) {
                errors.add(context.getError());
            }

            @Override
            public void onStop(Observation.Context context) {
                var step = context.getLowCardinalityKeyValue("step");
                if (step != null) {
                    stopped.add(context.getName() + " " + context.getContextualName() + " step=" + step.getValue());
                }
            }
        });
    }

    @Test
    void aStepIsObservedWithItsNameAndItsResultReturned() {
        String result = new MicrometerFlowTracer(registry).step("execute_neo4j", () -> "records");

        assertThat(result).isEqualTo("records");
        assertThat(stopped).containsExactly("coverage.flow.step flow execute_neo4j step=execute_neo4j");
    }

    @Test
    void aFailingStepIsRecordedAsAnErrorAndRethrown() {
        var failure = new IllegalStateException("Neo4j down");

        assertThatThrownBy(() -> new MicrometerFlowTracer(registry).step("execute_neo4j", () -> {
                    throw failure;
                }))
                .isSameAs(failure);
        assertThat(errors).containsExactly(failure);
    }

    @Test
    void aTaskOnAnotherThreadRunsUnderTheSubmittersObservation() throws Exception {
        var tracer = new MicrometerFlowTracer(registry);
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        var parent = new java.util.concurrent.atomic.AtomicReference<String>();
        try {
            Observation request = Observation.start("http.server.requests", registry);
            try (Observation.Scope scope = request.openScope()) {
                var done = new java.util.concurrent.CountDownLatch(1);
                tracer.propagating(pool).execute(() -> {
                    Observation current = registry.getCurrentObservation();
                    parent.set(current == null ? null : current.getContext().getName());
                    done.countDown();
                });
                assertThat(done.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            } finally {
                request.stop();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(parent.get()).isEqualTo("http.server.requests");
    }
}
