package com.myhealthinsure.domain.error;

/** The handbook (vector) index could not be read. */
public class HandbookUnavailableException extends DomainException {

    public HandbookUnavailableException(String message) {
        super(message);
    }

    public HandbookUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
