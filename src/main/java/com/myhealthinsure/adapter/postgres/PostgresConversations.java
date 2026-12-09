package com.myhealthinsure.adapter.postgres;

import com.myhealthinsure.domain.model.PausedConversation;
import com.myhealthinsure.domain.port.PausedConversations;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.PostgresSaver;
import org.bsc.langgraph4j.serializer.StateSerializer;
import org.bsc.langgraph4j.state.AgentState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Paused coverage flows kept in Postgres, so they outlive restarts and are shared by every API
 * instance: LangGraph4j's {@link PostgresSaver} holds the checkpoints (tables LG4JThread,
 * LG4JCheckpoint), and {@link JdbcPausedConversations} who each waits for. Connecting, each
 * statement and each socket read have a timeout. A finished flow's checkpoints are only marked
 * released by the saver; as they hold member data (an approved condition), released threads are
 * deleted whenever expired conversations are cleared away.
 */
public final class PostgresConversations implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(PostgresConversations.class);

    static final String DELETE_RELEASED_THREADS = "DELETE FROM LG4JThread WHERE is_released = TRUE";

    private final HikariDataSource dataSource;
    private final BaseCheckpointSaver checkpoints;
    private final PausedConversations paused;

    private PostgresConversations(
            HikariDataSource dataSource, StateSerializer<? extends AgentState> stateSerializer, Duration timeout)
            throws Exception {
        this.dataSource = dataSource;
        this.checkpoints = PostgresSaver.builder()
                .datasource(dataSource)
                .stateSerializer(stateSerializer)
                .createTables(true)
                .build();
        int timeoutSeconds = (int) Math.max(1, timeout.toSeconds());
        JdbcPausedConversations table = new JdbcPausedConversations(dataSource, timeoutSeconds).createTable();
        this.paused = new Purging(table, dataSource, timeoutSeconds);
    }

    /**
     * Connects to {@code jdbcUrl} and creates the tables if they don't exist.
     *
     * @param stateSerializer turns the flow's state into the text a checkpoint stores
     */
    public static PostgresConversations connect(
            String jdbcUrl,
            String user,
            String password,
            Duration timeout,
            StateSerializer<? extends AgentState> stateSerializer) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("conversations");
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(10);
        config.setConnectionTimeout(Math.max(250, timeout.toMillis()));
        config.setValidationTimeout(Math.max(250, Math.min(timeout.toMillis(), 5_000)));
        long seconds = Math.max(1, timeout.toSeconds());
        config.addDataSourceProperty("connectTimeout", String.valueOf(seconds));
        config.addDataSourceProperty("socketTimeout", String.valueOf(seconds * 2));
        config.addDataSourceProperty("options", "-c statement_timeout=" + timeout.toMillis());
        HikariDataSource dataSource = new HikariDataSource(config);
        try {
            PostgresConversations store = new PostgresConversations(dataSource, stateSerializer, timeout);
            log.atInfo().addKeyValue("jdbc_url", jdbcUrl).log("Paused conversations kept in Postgres");
            return store;
        } catch (Exception e) {
            dataSource.close();
            throw new IllegalStateException("Could not set up the conversation store in Postgres", e);
        }
    }

    public BaseCheckpointSaver checkpoints() {
        return checkpoints;
    }

    public PausedConversations paused() {
        return paused;
    }

    /** The pool, for other tables in the same database (e.g. the answer audit). */
    public javax.sql.DataSource dataSource() {
        return dataSource;
    }

    @Override
    public void close() {
        dataSource.close();
    }

    /** Deletes released flows' checkpoints each time expired conversations are cleared away. */
    private static final class Purging implements PausedConversations {
        private final PausedConversations table;
        private final javax.sql.DataSource dataSource;
        private final int timeoutSeconds;

        Purging(PausedConversations table, javax.sql.DataSource dataSource, int timeoutSeconds) {
            this.table = table;
            this.dataSource = dataSource;
            this.timeoutSeconds = timeoutSeconds;
        }

        @Override
        public void save(PausedConversation conversation) {
            table.save(conversation);
        }

        @Override
        public Optional<PausedConversation> claim(String id, String memberId) {
            return table.claim(id, memberId);
        }

        @Override
        public List<String> removeExpired(Instant now) {
            List<String> expired = table.removeExpired(now);
            try (Connection connection = dataSource.getConnection();
                    PreparedStatement delete = connection.prepareStatement(DELETE_RELEASED_THREADS)) {
                delete.setQueryTimeout(timeoutSeconds);
                int threads = delete.executeUpdate();
                if (threads > 0) {
                    log.atDebug().addKeyValue("threads", threads).log("Released flow checkpoints deleted");
                }
            } catch (SQLException e) {
                log.atWarn().setCause(e).log("Could not delete released flow checkpoints");
            }
            return expired;
        }
    }
}
