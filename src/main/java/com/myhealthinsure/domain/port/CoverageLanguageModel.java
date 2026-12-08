package com.myhealthinsure.domain.port;

import com.myhealthinsure.domain.model.ClinicalTerms;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The LLM steps of a coverage inquiry. */
public interface CoverageLanguageModel {

    ClinicalTerms extractTerms(String question);

    /**
     * Answer from graph records, or empty when none of them applies to what was asked (e.g. the
     * records describe a knee MRI and the question is about a shoulder MRI).
     */
    Optional<String> answerFromGraph(String question, List<Map<String, Object>> records);

    String answerFromHandbook(String question, String handbookContext);

    /**
     * {@link #answerFromGraph}, handing {@code tokens} the answer's text as it is written. Nothing
     * is handed over when the records don't apply. By default the answer is handed over whole.
     */
    default Optional<String> answerFromGraph(
            String question, List<Map<String, Object>> records, AnswerTokens tokens) {
        Optional<String> answer = answerFromGraph(question, records);
        answer.ifPresent(tokens::accept);
        return answer;
    }

    /** {@link #answerFromHandbook}, handing {@code tokens} the answer's text as it is written. */
    default String answerFromHandbook(String question, String handbookContext, AnswerTokens tokens) {
        String answer = answerFromHandbook(question, handbookContext);
        tokens.accept(answer);
        return answer;
    }
}
