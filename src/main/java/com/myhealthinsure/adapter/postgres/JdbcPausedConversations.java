package com.myhealthinsure.adapter.postgres;

import com.myhealthinsure.domain.model.MemberPrompt;
import com.myhealthinsure.domain.model.PausedConversation;
import com.myhealthinsure.domain.port.PausedConversations;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Paused conversations in the {@code paused_conversation} table. The SQL is plain enough for
 * Postgres and H2 alike; a claim deletes the row it read, in one transaction, so only one reply
 * resumes a flow.
 */
public final class JdbcPausedConversations implements PausedConversations {

    static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS paused_conversation (
                conversation_id VARCHAR(64) PRIMARY KEY,
                member_id VARCHAR(255) NOT NULL,
                prompt_kind VARCHAR(40) NOT NULL,
                expires_at TIMESTAMP WITH TIME ZONE NOT NULL
            )""";
    static final String CREATE_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_paused_conversation_expires_at ON paused_conversation(expires_at)";

    private final DataSource dataSource;
    private final int queryTimeoutSeconds;

    public JdbcPausedConversations(DataSource dataSource, int queryTimeoutSeconds) {
        this.dataSource = dataSource;
        this.queryTimeoutSeconds = queryTimeoutSeconds;
    }

    /** Creates the table if it doesn't exist. */
    public JdbcPausedConversations createTable() {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(queryTimeoutSeconds);
            statement.execute(CREATE_TABLE);
            statement.execute(CREATE_INDEX);
            return this;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create the paused_conversation table", e);
        }
    }

    @Override
    public void save(PausedConversation conversation) {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO paused_conversation (conversation_id, member_id, prompt_kind, expires_at) "
                                + "VALUES (?, ?, ?, ?)")) {
            insert.setQueryTimeout(queryTimeoutSeconds);
            insert.setString(1, conversation.id());
            insert.setString(2, conversation.memberId());
            insert.setString(3, conversation.kind().name());
            insert.setObject(4, OffsetDateTime.ofInstant(conversation.expires(), ZoneOffset.UTC));
            insert.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Could not save the paused conversation", e);
        }
    }

    @Override
    public Optional<PausedConversation> claim(String id, String memberId) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Optional<PausedConversation> found = find(connection, id, memberId);
                if (found.isPresent() && !delete(connection, id, memberId)) {
                    found = Optional.empty(); // another reply claimed it first
                }
                connection.commit();
                return found;
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not claim the paused conversation", e);
        }
    }

    private Optional<PausedConversation> find(Connection connection, String id, String memberId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT prompt_kind, expires_at FROM paused_conversation WHERE conversation_id = ? AND member_id = ?")) {
            select.setQueryTimeout(queryTimeoutSeconds);
            select.setString(1, id);
            select.setString(2, memberId);
            try (ResultSet row = select.executeQuery()) {
                if (!row.next()) {
                    return Optional.empty();
                }
                return Optional.of(new PausedConversation(
                        id,
                        memberId,
                        MemberPrompt.Kind.valueOf(row.getString("prompt_kind")),
                        row.getObject("expires_at", OffsetDateTime.class).toInstant()));
            }
        }
    }

    private boolean delete(Connection connection, String id, String memberId) throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM paused_conversation WHERE conversation_id = ? AND member_id = ?")) {
            delete.setQueryTimeout(queryTimeoutSeconds);
            delete.setString(1, id);
            delete.setString(2, memberId);
            return delete.executeUpdate() == 1;
        }
    }

    @Override
    public List<String> removeExpired(Instant now) {
        OffsetDateTime cutoff = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            List<String> ids = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT conversation_id FROM paused_conversation WHERE expires_at < ?")) {
                select.setQueryTimeout(queryTimeoutSeconds);
                select.setObject(1, cutoff);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        ids.add(rows.getString(1));
                    }
                }
            }
            List<String> removed = new ArrayList<>();
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM paused_conversation WHERE conversation_id = ? AND expires_at < ?")) {
                delete.setQueryTimeout(queryTimeoutSeconds);
                for (String id : ids) {
                    delete.setString(1, id);
                    delete.setObject(2, cutoff);
                    if (delete.executeUpdate() == 1) {
                        removed.add(id);
                    }
                }
            }
            connection.commit();
            return removed;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not remove expired paused conversations", e);
        }
    }
}
