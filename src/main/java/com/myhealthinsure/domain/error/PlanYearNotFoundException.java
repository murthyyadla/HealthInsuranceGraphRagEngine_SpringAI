package com.myhealthinsure.domain.error;

import java.util.List;

/** The question asks about plan years after the plan's latest one: those plan years don't exist. */
public class PlanYearNotFoundException extends DomainException {

    private final List<Integer> years;
    private final int latestPlanYear;

    public PlanYearNotFoundException(List<Integer> years, int latestPlanYear) {
        super("Plan years " + years + " are after the latest plan year " + latestPlanYear);
        this.years = List.copyOf(years);
        this.latestPlanYear = latestPlanYear;
    }

    /** The plan years asked about that don't exist. */
    public List<Integer> years() {
        return years;
    }

    public int latestPlanYear() {
        return latestPlanYear;
    }
}
