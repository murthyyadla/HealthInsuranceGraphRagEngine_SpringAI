package com.myhealthinsure.domain.error;

/** The member asked nothing. */
public class EmptyQuestionException extends DomainException {

    public EmptyQuestionException(String message) {
        super(message);
    }

    public EmptyQuestionException(String message, Throwable cause) {
        super(message, cause);
    }
}
