package com.myhealthinsure.service.agent;

import java.util.Locale;
import java.util.Set;

/** Reads a member's short reply to a prompt: an approval, a refusal, or neither. */
public final class MemberReplies {

    private static final Set<String> YES = Set.of(
            "yes", "y", "yeah", "yep", "yup", "sure", "ok", "okay", "correct", "right", "confirm",
            "confirmed", "approve", "approved", "go ahead", "yes please", "please do", "that's right",
            "that is right", "it is", "yes it is");
    private static final Set<String> NO = Set.of(
            "no", "n", "nope", "nah", "not that", "no it isn't", "no it is not", "wrong", "incorrect",
            "don't", "do not", "not sure", "i don't know", "i do not know", "don't know", "dont know",
            "skip", "none", "no thanks");

    private MemberReplies() {}

    public static boolean isApproval(String reply) {
        return YES.contains(normalize(reply));
    }

    public static boolean isRefusal(String reply) {
        return NO.contains(normalize(reply));
    }

    /** Lower case, typographic apostrophes straightened, end punctuation and extra spaces dropped. */
    static String normalize(String reply) {
        String text = reply == null ? "" : reply.toLowerCase(Locale.ROOT).replace('’', '\'');
        return text.replaceAll("[.!?,;:]+", " ").replaceAll("\\s+", " ").strip();
    }
}
