package com.myhealthinsure.domain.port;

import java.util.concurrent.Executor;
import java.util.function.Supplier;

/** Records each step of the coverage flow, e.g. as a tracing span, around the step's work. */
public interface FlowTracer {

    /** Records nothing: runs the step. */
    FlowTracer NONE = new FlowTracer() {
        @Override
        public <T> T step(String name, Supplier<T> work) {
            return work.get();
        }
    };

    /** Runs {@code work}, recording it as the flow step {@code name}. */
    <T> T step(String name, Supplier<T> work);

    /**
     * {@code executor}, carrying the submitting thread's tracing context to the task: the flow's
     * steps run on it, and are recorded in the trace of the request that started them.
     */
    default Executor propagating(Executor executor) {
        return executor;
    }
}
