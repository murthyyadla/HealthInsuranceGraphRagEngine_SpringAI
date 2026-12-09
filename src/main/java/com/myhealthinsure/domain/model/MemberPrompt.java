package com.myhealthinsure.domain.model;

import java.util.List;

/**
 * A question the flow asks the member before it can answer. The flow is paused until the member
 * replies in the same conversation.
 *
 * @param conversationId names the paused flow; the member's reply carries it back
 * @param procedures the procedures the question named
 * @param conditions for {@link Kind#CONFIRM_RECORD_CONDITION}, the conditions found in the member's
 *     health record; for {@link Kind#NAME_CONDITION}, conditions the graph knows, as examples
 */
public record MemberPrompt(String conversationId, Kind kind, List<String> procedures, List<String> conditions) {

    public enum Kind {
        /** May the condition in the member's health record be used for this question? */
        CONFIRM_RECORD_CONDITION,
        /** Which condition is the procedure for? */
        NAME_CONDITION
    }

    public MemberPrompt {
        procedures = List.copyOf(procedures);
        conditions = List.copyOf(conditions);
    }
}
