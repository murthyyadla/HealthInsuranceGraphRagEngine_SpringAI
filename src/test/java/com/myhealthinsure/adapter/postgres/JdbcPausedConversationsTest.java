package com.myhealthinsure.adapter.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.domain.model.MemberPrompt;
import com.myhealthinsure.domain.model.PausedConversation;
import java.time.Instant;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/** The paused_conversation table, on an in-memory H2 database in PostgreSQL mode. */
class JdbcPausedConversationsTest {

    static final Instant T0 = Instant.parse("2026-06-01T00:00:00Z");

    final JdbcPausedConversations store = new JdbcPausedConversations(h2(), 2).createTable();

    static JdbcDataSource h2() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        return dataSource;
    }

    @Test
    void aSavedConversationIsClaimedOnceByItsMemberWithEverythingIntact() {
        var saved = new PausedConversation("c1", "M-1", MemberPrompt.Kind.CONFIRM_RECORD_CONDITION, T0);
        store.save(saved);

        assertThat(store.claim("c1", "M-2")).as("another member's").isEmpty();
        assertThat(store.claim("c1", "M-1")).contains(saved);
        assertThat(store.claim("c1", "M-1")).as("already claimed").isEmpty();
    }

    @Test
    void expiredConversationsAreRemovedAndTheRestKept() {
        store.save(new PausedConversation("old", "M-1", MemberPrompt.Kind.NAME_CONDITION, T0));
        store.save(new PausedConversation("new", "M-1", MemberPrompt.Kind.NAME_CONDITION, T0.plusSeconds(600)));

        assertThat(store.removeExpired(T0.plusSeconds(1))).containsExactly("old");
        assertThat(store.claim("new", "M-1")).isPresent();
    }

    @Test
    void creatingTheTableTwiceIsHarmless() {
        store.createTable();
    }
}
