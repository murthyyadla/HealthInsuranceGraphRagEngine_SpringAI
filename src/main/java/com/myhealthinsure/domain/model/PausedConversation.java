package com.myhealthinsure.domain.model;

import java.time.Instant;

/**
 * A coverage flow paused for a member's reply: whose it is, what they were asked, and until when
 * the reply is accepted. The flow's own state is kept separately, by the same id.
 */
public record PausedConversation(String id, String memberId, MemberPrompt.Kind kind, Instant expires) {

    public boolean expiredAt(Instant now) {
        return expires.isBefore(now);
    }
}
