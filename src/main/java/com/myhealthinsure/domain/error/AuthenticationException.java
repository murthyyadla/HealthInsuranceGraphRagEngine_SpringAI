package com.myhealthinsure.domain.error;

/** The caller's credentials are missing, invalid, expired, or lack required claims. */
public class AuthenticationException extends DomainException {

    public AuthenticationException(String message) {
        super(message);
    }

    public AuthenticationException(String message, Throwable cause) {
        super(message, cause);
    }
}
