package com.myhealthinsure.adapter.llm;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

/** Structured-output schema for term extraction; validated at this adapter boundary. */
@JsonClassDescription("Clinical terms in a member question, mapped to standard SBC categories.")
public record AnthemSbcStructuredTerms(
        @JsonProperty(value = "extracted_symptoms", required = true)
        @JsonPropertyDescription("Clinical symptoms or conditions mentioned.")
        List<String> extractedSymptoms,
        @JsonProperty(value = "standard_sbc_benefits", required = true)
        @JsonPropertyDescription("SBC terms like 'Specialist visit' or 'Imaging'.")
        List<String> standardSbcBenefits) {}
