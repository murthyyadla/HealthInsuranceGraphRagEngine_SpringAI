package com.myhealthinsure.adapter.observability;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.observation.ObservationView;

/**
 * Copies a run's session (its conversation id) onto every observation under it. LangSmith counts a
 * run in a thread, with its tokens and cost, only when the run itself carries the thread id; the
 * model calls and HTTP calls inside a flow run are separate spans that would otherwise lack it.
 */
public final class SessionObservationFilter implements ObservationFilter {

    @Override
    public Observation.Context map(Observation.Context context) {
        if (context.getHighCardinalityKeyValue(LangfuseAttributes.SESSION_ID) != null) {
            return context;
        }
        ObservationView parent = context.getParentObservation();
        while (parent != null) {
            KeyValue session = parent.getContextView().getHighCardinalityKeyValue(LangfuseAttributes.SESSION_ID);
            if (session != null) {
                return context.addHighCardinalityKeyValue(session);
            }
            parent = parent.getContextView().getParentObservation();
        }
        return context;
    }
}
