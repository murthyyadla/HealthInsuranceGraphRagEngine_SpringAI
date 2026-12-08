package com.myhealthinsure.domain.port;

/** Receives an answer's text in pieces, in order, as the model writes it. */
@FunctionalInterface
public interface AnswerTokens {

    /** Wants no pieces: answers are written whole. */
    AnswerTokens NONE = text -> {};

    void accept(String text);
}
