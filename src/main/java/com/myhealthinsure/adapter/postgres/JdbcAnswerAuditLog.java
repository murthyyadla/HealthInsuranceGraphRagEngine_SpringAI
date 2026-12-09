package com.myhealthinsure.adapter.postgres;

import com.myhealthinsure.domain.model.AnswerAuditEntry;
import com.myhealthinsure.domain.port.AnswerAuditLog;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every answer in the {@code answer_audit} table, with the model and prompt version that wrote it
 * and the trace it ran in. Lists and the graph's records are stored as JSON text. Rows are only
 * ever inserted. They hold protected health information (questions, conditions, answers).
 */
public final class JdbcAnswerAuditLog implements AnswerAuditLog {

    static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS answer_audit (
                audit_id VARCHAR(36) PRIMARY KEY,
                answered_at TIMESTAMP WITH TIME ZONE NOT NULL,
                member_id VARCHAR(255) NOT NULL,
                plan_id VARCHAR(255) NOT NULL,
                conversation_id VARCHAR(64) NOT NULL,
                trace_id VARCHAR(64),
                question TEXT NOT NULL,
                routing_path VARCHAR(64) NOT NULL,
                plan_years TEXT NOT NULL,
                terms TEXT NOT NULL,
                graph_records TEXT NOT NULL,
                handbook_context TEXT NOT NULL,
                member_record_read BOOLEAN NOT NULL,
                condition_source VARCHAR(32) NOT NULL,
                added_conditions TEXT NOT NULL,
                model VARCHAR(128) NOT NULL,
                prompt_version VARCHAR(64) NOT NULL,
                answer TEXT NOT NULL
            )""";
    static final String CREATE_INDEXES = """
            CREATE INDEX IF NOT EXISTS idx_answer_audit_member_answered_at ON answer_audit(member_id, answered_at)""";

    private final DataSource dataSource;
    private final int queryTimeoutSeconds;
    private final String model;
    private final String promptVersion;
    private final Supplier<String> traceId;
    private final JsonMapper json = JsonMapper.builder().build();

    /**
     * @param model the chat model answers are written with
     * @param promptVersion the version of the prompts they are written from
     * @param traceId the current trace's id, or null outside a trace
     */
    public JdbcAnswerAuditLog(
            DataSource dataSource, int queryTimeoutSeconds, String model, String promptVersion, Supplier<String> traceId) {
        this.dataSource = dataSource;
        this.queryTimeoutSeconds = queryTimeoutSeconds;
        this.model = model;
        this.promptVersion = promptVersion;
        this.traceId = traceId;
    }

    /** Creates the table if it doesn't exist. */
    public JdbcAnswerAuditLog createTable() {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(queryTimeoutSeconds);
            statement.execute(CREATE_TABLE);
            statement.execute(CREATE_INDEXES);
            return this;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create the answer_audit table", e);
        }
    }

    @Override
    public void record(AnswerAuditEntry entry) {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO answer_audit (audit_id, answered_at, member_id, plan_id, conversation_id,
                            trace_id, question, routing_path, plan_years, terms, graph_records, handbook_context,
                            member_record_read, condition_source, added_conditions, model, prompt_version, answer)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
            insert.setQueryTimeout(queryTimeoutSeconds);
            insert.setString(1, UUID.randomUUID().toString());
            insert.setObject(2, OffsetDateTime.ofInstant(entry.answeredAt(), ZoneOffset.UTC));
            insert.setString(3, entry.memberId());
            insert.setString(4, entry.planId());
            insert.setString(5, entry.conversationId());
            insert.setString(6, traceId.get());
            insert.setString(7, entry.question());
            insert.setString(8, entry.routingPath().label());
            insert.setString(9, json.writeValueAsString(entry.planYears()));
            insert.setString(10, json.writeValueAsString(entry.terms()));
            insert.setString(11, json.writeValueAsString(entry.graphRecords()));
            insert.setString(12, entry.handbookContext());
            insert.setBoolean(13, entry.memberRecordRead());
            insert.setString(14, entry.conditionSource());
            insert.setString(15, json.writeValueAsString(entry.addedConditions()));
            insert.setString(16, model);
            insert.setString(17, promptVersion);
            insert.setString(18, entry.answer());
            insert.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Could not keep the answer audit entry", e);
        }
    }
}
