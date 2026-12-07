package com.myhealthinsure.domain.model;

import com.myhealthinsure.domain.error.EmptyQuestionException;

public record CoverageQuestion(String text) {

    public CoverageQuestion {
        if (text == null || text.isEmpty()) {
            throw new EmptyQuestionException("The coverage question is empty.");
        }
    }
}
