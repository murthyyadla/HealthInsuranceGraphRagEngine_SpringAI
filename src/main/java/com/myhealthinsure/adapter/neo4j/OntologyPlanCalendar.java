package com.myhealthinsure.adapter.neo4j;

import com.myhealthinsure.domain.port.PlanCalendar;
import java.util.OptionalInt;

/** The plan years {@link Ontology} seeds into the graph: a plan's latest is its last version. */
public final class OntologyPlanCalendar implements PlanCalendar {

    @Override
    public OptionalInt latestPlanYear(String planId) {
        return Ontology.latestPlanYear(planId)
                .map(year -> OptionalInt.of(year.getValue()))
                .orElseGet(OptionalInt::empty);
    }
}
