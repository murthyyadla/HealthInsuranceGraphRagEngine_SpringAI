package com.myhealthinsure.domain.port;

import java.util.OptionalInt;

/** Which plan years each health plan has. */
public interface PlanCalendar {

    /** Knows no plan: the current calendar year is taken as every plan's latest. */
    PlanCalendar NONE = planId -> OptionalInt.empty();

    /** The latest plan year of {@code planId} (ignoring case), or empty when the plan is unknown. */
    OptionalInt latestPlanYear(String planId);
}
