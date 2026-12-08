package com.myhealthinsure.adapter.llm;

import com.myhealthinsure.domain.port.AnswerTokens;

/**
 * Passes streamed text on unless the reply opens with {@code marker}: text is held back only until
 * the reply (ignoring leading whitespace) is either known to start with the marker, in which case
 * nothing is passed on, or known not to.
 */
final class MarkerGate {

    private final String marker;
    private final AnswerTokens tokens;
    private final StringBuilder held = new StringBuilder();
    private Boolean declined;

    MarkerGate(String marker, AnswerTokens tokens) {
        this.marker = marker;
        this.tokens = tokens;
    }

    void accept(String text) {
        if (declined == null) {
            held.append(text);
            String opening = held.toString().stripLeading();
            if (opening.length() >= marker.length() || !marker.startsWith(opening)) {
                declined = opening.startsWith(marker);
                if (!declined) {
                    tokens.accept(held.toString());
                }
            }
        } else if (!declined) {
            tokens.accept(text);
        }
    }

    /** Called when the reply is complete: passes on what was held if it wasn't the marker after all. */
    void finish() {
        if (declined == null) {
            declined = held.toString().strip().startsWith(marker);
            if (!declined && !held.isEmpty()) {
                tokens.accept(held.toString());
            }
        }
    }

    boolean declined() {
        return Boolean.TRUE.equals(declined);
    }
}
