package com.myhealthinsure.domain.port;

import com.myhealthinsure.domain.model.PausedConversation;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Which conversations are paused for a member's reply. */
public interface PausedConversations {

    void save(PausedConversation conversation);

    /**
     * Removes and returns {@code id}'s paused conversation if it belongs to {@code memberId}, so
     * only one reply resumes it; another member's conversation is left as it is. The caller checks
     * whether it has expired.
     */
    Optional<PausedConversation> claim(String id, String memberId);

    /** Removes the conversations that expired before {@code now}, returning their ids. */
    List<String> removeExpired(Instant now);
}
