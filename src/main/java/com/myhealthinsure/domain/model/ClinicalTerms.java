package com.myhealthinsure.domain.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Clinical symptoms/conditions and the standard SBC benefit categories they map to, plus the plan
 * years the question asks about (such as 2025 and 2026 for a comparison). No plan years means
 * "the plan year in effect today". Plan years are kept only if plausible ({@link #MIN_PLAN_YEAR}
 * to {@link #MAX_PLAN_YEAR}: not a CPT code or a dollar amount), distinct and sorted, at most
 * {@link #MAX_PLAN_YEARS} of them.
 *
 * @param otherBodySite the question names a procedure the graph knows, but at this body site, which
 *     the graph has no rules for ("an ankle MRI", where the graph holds the knee MRI); it then has no
 *     terms. "" otherwise
 */
public record ClinicalTerms(
        List<String> symptoms, List<String> benefits, List<Integer> planYears, String otherBodySite) {

    public static final int MIN_PLAN_YEAR = 2000;
    public static final int MAX_PLAN_YEAR = 2100;
    /** At most this many years are looked up, so one question can't pull in every version. */
    public static final int MAX_PLAN_YEARS = 5;

    public ClinicalTerms {
        otherBodySite = otherBodySite == null ? "" : otherBodySite;
        symptoms = symptoms == null ? List.of() : List.copyOf(symptoms);
        benefits = benefits == null ? List.of() : List.copyOf(benefits);
        planYears = planYears == null
                ? List.of()
                : planYears.stream()
                        .filter(year -> year != null && year >= MIN_PLAN_YEAR && year <= MAX_PLAN_YEAR)
                        .distinct()
                        .sorted()
                        .limit(MAX_PLAN_YEARS)
                        .toList();
    }

    public ClinicalTerms(List<String> symptoms, List<String> benefits, List<Integer> planYears) {
        this(symptoms, benefits, planYears, "");
    }

    public ClinicalTerms(List<String> symptoms, List<String> benefits) {
        this(symptoms, benefits, List.of());
    }

    /** A procedure at {@code bodySite}, which the graph has no rules for: no terms to search. */
    public static ClinicalTerms atOtherBodySite(String bodySite, List<Integer> planYears) {
        return new ClinicalTerms(List.of(), List.of(), planYears, bodySite);
    }

    public static ClinicalTerms none() {
        return new ClinicalTerms(List.of(), List.of());
    }

    /** True when no symptom or benefit was found (plan years alone search nothing). */
    public boolean isEmpty() {
        return symptoms.isEmpty() && benefits.isEmpty();
    }

    public List<String> all() {
        List<String> all = new ArrayList<>(symptoms);
        all.addAll(benefits);
        return List.copyOf(all);
    }
}
