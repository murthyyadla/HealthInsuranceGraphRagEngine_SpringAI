package com.myhealthinsure.domain.port;

import java.util.concurrent.Executor;
import java.util.function.Function;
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

    /**
     * One run of the flow, for one message from a member: a new question, or a reply that resumes
     * a paused run under the same {@code conversationId}.
     *
     * @param message the member's text: protected health information
     */
    record Run(String conversationId, String memberId, String message) {}

    /**
     * Runs {@code work}, the whole flow for {@code run}, recording it as one unit that its steps
     * belong to.
     *
     * @param output what the member is told, from {@code work}'s result
     */
    default <T> T run(Run run, Supplier<T> work, Function<? super T, String> output) {
        return work.get();
    }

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
