package com.myhealthinsure.domain.port;

import com.myhealthinsure.domain.model.ClinicalTerms;
import java.util.Collection;
import java.util.List;

/**
 * Finds the clinical terms a question names using the graph's own vocabulary, without a model
 * call. When it finds none, terms are extracted by the {@link CoverageLanguageModel} instead.
 */
public interface QuestionTermMatcher {

    /** Matches nothing, so every question goes to the model. */
    QuestionTermMatcher NONE = question -> ClinicalTerms.none();

    /** The terms (and plan years) {@code question} names; {@link ClinicalTerms#isEmpty} when none. */
    ClinicalTerms match(String question);

    /**
     * The conditions the graph knows by these ICD-10 codes that are a reason for any of
     * {@code procedures}, as {@link #match} would name them.
     */
    default List<String> conditionsCoded(Collection<String> icd10Codes, Collection<String> procedures) {
        return List.of();
    }

    /**
     * Every condition the graph knows that is a reason for any of {@code procedures}, as
     * {@link #match} would name them.
     */
    default List<String> knownConditions(Collection<String> procedures) {
        return List.of();
    }

    /** The {@code procedures} any of {@code conditions} is a reason for; all of them when none is. */
    default List<String> proceduresFor(Collection<String> conditions, Collection<String> procedures) {
        return List.copyOf(procedures);
    }
}
