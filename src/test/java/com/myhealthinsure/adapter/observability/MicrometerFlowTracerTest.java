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

    final List<Observation.Context> runs = new ArrayList<>();

    {
        registry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return MicrometerFlowTracer.RUN.equals(context.getName());
            }

            @Override
            public void onStop(Observation.Context context) {
                runs.add(context);
            }
        });
    }

    static String value(Observation.Context context, String key) {
        var kv = context.getHighCardinalityKeyValue(key);
        return kv == null ? null : kv.getValue();
    }

    @Test
    void aRunIsTheConversationsSessionWithoutTheMembersTextByDefault() {
        String result = new MicrometerFlowTracer(registry)
                .run(new com.myhealthinsure.domain.port.FlowTracer.Run("conv-1", "M-1001", "MRI for my tear?"),
                        () -> "state", state -> "Yes, covered");

        assertThat(result).isEqualTo("state");
        assertThat(runs).singleElement().satisfies(run -> {
            assertThat(value(run, LangfuseAttributes.SESSION_ID)).isEqualTo("conv-1");
            assertThat(value(run, LangfuseAttributes.TRACE_NAME)).isEqualTo("coverage inquiry");
            assertThat(run.getLowCardinalityKeyValue(LangfuseAttributes.OBSERVATION_TYPE).getValue()).isEqualTo("agent");
            assertThat(value(run, LangfuseAttributes.USER_ID)).isNull();
            assertThat(value(run, LangfuseAttributes.INPUT)).isNull();
            assertThat(value(run, LangfuseAttributes.OUTPUT)).isNull();
        });
    }

    @Test
    void withCaptureARunCarriesTheMemberTheirMessageAndTheReply() {
        new MicrometerFlowTracer(registry, true)
                .run(new com.myhealthinsure.domain.port.FlowTracer.Run("conv-1", "M-1001", "MRI for my tear?"),
                        () -> "state", state -> "Yes, covered");

        assertThat(runs).singleElement().satisfies(run -> {
            assertThat(value(run, LangfuseAttributes.USER_ID)).isEqualTo("M-1001");
            assertThat(value(run, LangfuseAttributes.INPUT)).isEqualTo("MRI for my tear?");
            assertThat(value(run, LangfuseAttributes.OUTPUT)).isEqualTo("Yes, covered");
        });
    }

    @Test
    void everyObservationAroundAndUnderARunCarriesItsSession() {
        registry.observationConfig().observationFilter(new SessionObservationFilter());
        var sessions = new java.util.LinkedHashMap<String, String>();
        registry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                sessions.put(context.getName(), value(context, LangfuseAttributes.SESSION_ID));
            }
        });
        var tracer = new MicrometerFlowTracer(registry);

        Observation.createNotStarted("http.server.requests", registry).observe(() ->
                tracer.run(new com.myhealthinsure.domain.port.FlowTracer.Run("conv-1", "M-1001", "MRI?"),
                        () -> tracer.step("extract", () ->
                                Observation.createNotStarted("chat", registry).observe(() -> "terms")),
                        state -> "Yes"));
        Observation.createNotStarted("outside a run", registry).observe(() -> {});

        assertThat(sessions).containsEntry("chat", "conv-1")
                .containsEntry("coverage.flow.step", "conv-1")
                .containsEntry("coverage.flow", "conv-1")
                .containsEntry("http.server.requests", "conv-1")
                .containsEntry("outside a run", null);
    }
}
