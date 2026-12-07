package com.myhealthinsure.domain.model;

/** What querying the coverage graph produced. Only FOUND answers from the graph. */
public enum GraphOutcome {
    FOUND,
    EMPTY,
    FAILED,
    /** Records matched, but none applies to what was asked. */
    NOT_APPLICABLE
}
