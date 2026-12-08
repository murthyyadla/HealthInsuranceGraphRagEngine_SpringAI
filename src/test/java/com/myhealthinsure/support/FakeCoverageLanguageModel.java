package com.myhealthinsure.support;

import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** In-memory {@link CoverageLanguageModel} that records what it was asked. */
public final class FakeCoverageLanguageModel implements CoverageLanguageModel {

    private final ClinicalTerms terms;
    /** When true, graph records are judged not to apply to the question. */
    public boolean declineGraphRecords = false;
    public final List<List<Map<String, Object>>> graphAnswers = new ArrayList<>();
    /** The questions the graph answers were written for, in order. */
    public final List<String> graphQuestions = new ArrayList<>();
    public final List<String> handbookAnswers = new ArrayList<>();
    /** The questions terms were extracted from, in order. */
    public final List<String> extractions = new ArrayList<>();

    public FakeCoverageLanguageModel(List<String> symptoms, List<String> benefits) {
        this(new ClinicalTerms(symptoms, benefits));
    }

    public FakeCoverageLanguageModel(ClinicalTerms terms) {
        this.terms = terms;
    }

    public FakeCoverageLanguageModel() {
        this(List.of("meniscus tear"), List.of("Imaging"));
    }

    @Override
    public ClinicalTerms extractTerms(String question) {
        extractions.add(question);
        return terms;
    }

    @Override
    public Optional<String> answerFromGraph(String question, List<Map<String, Object>> records) {
        graphAnswers.add(List.copyOf(records));
        graphQuestions.add(question);
        return declineGraphRecords ? Optional.empty() : Optional.of("GRAPH ANSWER from " + records);
    }

    @Override
    public String answerFromHandbook(String question, String handbookContext) {
        handbookAnswers.add(handbookContext);
        return "HANDBOOK ANSWER from " + handbookContext;
    }
}
