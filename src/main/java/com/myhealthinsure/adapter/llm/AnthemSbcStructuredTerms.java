package com.myhealthinsure.adapter.llm;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.myhealthinsure.domain.model.ClinicalTerms;
import java.util.List;
import java.util.Objects;

/** Structured-output schema for term extraction; validated at this adapter boundary. */
@JsonClassDescription("Clinical terms in a member question, mapped to standard SBC categories.")
public record AnthemSbcStructuredTerms(
        @JsonProperty(value = "extracted_symptoms", required = true)
        @JsonPropertyDescription("Clinical symptoms or conditions mentioned.")
        List<String> extractedSymptoms,
        @JsonProperty(value = "standard_sbc_benefits", required = true)
        @JsonPropertyDescription("SBC terms like 'Specialist visit' or 'Imaging'.")
        List<String> standardSbcBenefits,
        @JsonProperty(value = "plan_years")
        @JsonPropertyDescription("Four-digit plan years the question asks about, such as [2025, 2026] "
                + "for a comparison. Empty when the question names no year.")
        List<Integer> planYears) {

    /** The plan years without nulls; {@link ClinicalTerms} keeps only plausible ones. */
    List<Integer> validPlanYears() {
        return planYears == null ? List.of() : planYears.stream().filter(Objects::nonNull).toList();
    }
}
