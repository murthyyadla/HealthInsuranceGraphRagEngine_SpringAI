package com.myhealthinsure.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.domain.model.MemberPrompt;
import com.myhealthinsure.domain.model.PausedConversation;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class InMemoryPausedConversationsTest {

    static final Instant T0 = Instant.parse("2026-06-01T00:00:00Z");

    static PausedConversation paused(String id, String member, Instant expires) {
        return new PausedConversation(id, member, MemberPrompt.Kind.NAME_CONDITION, expires);
    }

    @Test
    void onlyItsMemberCanClaimAConversationAndOnlyOnce() {
        var store = new InMemoryPausedConversations();
        store.save(paused("c1", "M-1", T0));

        assertThat(store.claim("c1", "M-2")).isEmpty();
        assertThat(store.claim("c1", "M-1")).isPresent();
        assertThat(store.claim("c1", "M-1")).isEmpty();
    }

    @Test
    void expiredConversationsAreRemoved() {
        var store = new InMemoryPausedConversations();
        store.save(paused("old", "M-1", T0));
        store.save(paused("new", "M-1", T0.plusSeconds(600)));

        assertThat(store.removeExpired(T0.plusSeconds(1))).containsExactly("old");
        assertThat(store.size()).isEqualTo(1);
    }

    @Test
    void pastTheLimitTheOneExpiringSoonestIsDropped() {
        var store = new InMemoryPausedConversations(2);
        store.save(paused("soon", "M-1", T0));
        store.save(paused("late", "M-1", T0.plusSeconds(600)));
        store.save(paused("newest", "M-1", T0.plusSeconds(900)));

        assertThat(store.claim("soon", "M-1")).isEmpty();
        assertThat(store.claim("late", "M-1")).isPresent();
        assertThat(store.claim("newest", "M-1")).isPresent();
    }
}
