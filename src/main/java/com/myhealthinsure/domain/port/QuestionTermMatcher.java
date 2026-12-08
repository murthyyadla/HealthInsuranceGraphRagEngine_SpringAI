package com.myhealthinsure.domain.port;

import com.myhealthinsure.domain.model.ClinicalTerms;

/**
 * Finds the clinical terms a question names using the graph's own vocabulary, without a model
 * call. When it finds none, terms are extracted by the {@link CoverageLanguageModel} instead.
 */
public interface QuestionTermMatcher {

    /** Matches nothing, so every question goes to the model. */
    QuestionTermMatcher NONE = question -> ClinicalTerms.none();

    /** The terms (and plan years) {@code question} names; {@link ClinicalTerms#isEmpty} when none. */
    ClinicalTerms match(String question);
}
