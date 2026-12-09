package com.myhealthinsure.adapter.llm;

import com.myhealthinsure.domain.port.AnswerTokens;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps a marker out of the text members see: a reply that opens with it is declined, and one that
 * closes an answer, on a line of its own, is dropped.
 *
 * <p>Passes streamed text on. The opening is held back only until the reply (ignoring leading
 * whitespace) is either known to start with {@code marker}, in which case nothing is passed on, or
 * known not to; after that, only a last line that could still be the marker is held.
 */
final class MarkerGate {

    private static final Pattern SPACES = Pattern.compile("\\s+");

    private final String marker;
    private final AnswerTokens tokens;
    private String held = "";
    private Boolean declined;

    MarkerGate(String marker, AnswerTokens tokens) {
        this.marker = marker;
        this.tokens = tokens;
    }

    void accept(String text) {
        held += text;
        if (declined == null) {
            String opening = held.stripLeading();
            if (opening.length() >= marker.length() || !marker.startsWith(opening)) {
                declined = opening.startsWith(marker);
            }
        }
        if (Boolean.FALSE.equals(declined)) {
            passOn(closingLine(held, marker, true));
        }
    }

    /** Called when the reply is complete: passes on what was held if it wasn't the marker after all. */
    void finish() {
        if (declined == null) {
            declined = held.strip().startsWith(marker);
        }
        if (!declined) {
            passOn(closingLine(held, marker, false));
        }
    }

    boolean declined() {
        return Boolean.TRUE.equals(declined);
    }

    private void passOn(int end) {
        String ready = held.substring(0, end);
        held = held.substring(end);
        if (!ready.isEmpty()) {
            tokens.accept(ready);
        }
    }

    /** {@code text} without a last line that is only {@code marker}. */
    static String withoutClosingMarker(String text, String marker) {
        return text.substring(0, closingLine(text, marker, false));
    }

    /**
     * Where the line break before a last line holding only {@code marker} starts; the text's length
     * when it has none. With {@code partial}, also a last line that could still become the marker.
     */
    private static int closingLine(String text, String marker, boolean partial) {
        Matcher gap = SPACES.matcher(text);
        while (gap.find()) {
            if (gap.group().indexOf('\n') < 0) {
                continue;
            }
            String rest = text.substring(gap.end());
            boolean isMarker = rest.startsWith(marker)
                    && rest.substring(marker.length()).chars().allMatch(c -> c == '.' || Character.isWhitespace(c));
            if (isMarker || (partial && marker.startsWith(rest))) {
                return gap.start();
            }
        }
        return text.length();
    }
}
