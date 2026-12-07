package com.myhealthinsure.domain.model;

import java.util.List;

public record CoverageAnswer(
        AuthContext auth,
        String question,
        List<String> extractedTerms,
        String executedCypher,
        RoutingPath routingPath,
        String response) {

    public CoverageAnswer {
        extractedTerms = List.copyOf(extractedTerms);
    }
}
