package com.myhealthinsure.domain.model;

import java.util.ArrayList;
import java.util.List;

/** Clinical symptoms/conditions and the standard SBC benefit categories they map to. */
public record ClinicalTerms(List<String> symptoms, List<String> benefits) {

    public ClinicalTerms {
        symptoms = symptoms == null ? List.of() : List.copyOf(symptoms);
        benefits = benefits == null ? List.of() : List.copyOf(benefits);
    }

    public static ClinicalTerms none() {
        return new ClinicalTerms(List.of(), List.of());
    }

    public List<String> all() {
        List<String> all = new ArrayList<>(symptoms);
        all.addAll(benefits);
        return List.copyOf(all);
    }
}
