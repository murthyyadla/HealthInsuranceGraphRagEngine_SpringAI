package com.myhealthinsure.domain.port;

import com.myhealthinsure.domain.model.AnswerAuditEntry;

/**
 * Keeps an {@link AnswerAuditEntry} for every answer given. Entries hold protected health
 * information (questions, conditions, answers).
 */
public interface AnswerAuditLog {

    /** Keeps nothing. */
    AnswerAuditLog NONE = entry -> {};

    void record(AnswerAuditEntry entry);
}
