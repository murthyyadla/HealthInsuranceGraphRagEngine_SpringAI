package com.myhealthinsure.domain.error;

import java.util.List;

/**
 * The question names a procedure but not the condition it is for, and the member's health record
 * doesn't name one either: the member is asked which condition they mean.
 */
public class ClarificationNeededException extends DomainException {

    private final List<String> procedures;
    private final List<String> exampleConditions;

    public ClarificationNeededException(List<String> procedures, List<String> exampleConditions) {
        super("The condition for " + procedures + " is needed");
        this.procedures = List.copyOf(procedures);
        this.exampleConditions = List.copyOf(exampleConditions);
    }

    /** The procedures the question named. */
    public List<String> procedures() {
        return procedures;
    }

    /** Conditions the coverage graph knows, to suggest in the clarifying question. */
    public List<String> exampleConditions() {
        return exampleConditions;
    }
}
