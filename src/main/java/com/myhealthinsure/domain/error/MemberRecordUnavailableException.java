package com.myhealthinsure.domain.error;

/** The member's health record could not be read (unreachable, timed out, or ambiguous). */
public class MemberRecordUnavailableException extends DomainException {

    public MemberRecordUnavailableException(String message) {
        super(message);
    }

    public MemberRecordUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
