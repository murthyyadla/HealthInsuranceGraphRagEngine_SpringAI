package com.myhealthinsure.domain.error;

/** The coverage graph could not answer: unreachable, timed out, or the query was rejected. */
public class GraphUnavailableException extends DomainException {

    public GraphUnavailableException(String message) {
        super(message);
    }

    public GraphUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
