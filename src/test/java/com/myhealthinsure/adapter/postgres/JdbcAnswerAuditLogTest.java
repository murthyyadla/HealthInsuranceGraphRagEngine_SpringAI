package com.myhealthinsure.adapter.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.domain.model.AnswerAuditEntry;
import com.myhealthinsure.domain.model.RoutingPath;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/** The answer_audit table, on an in-memory H2 database in PostgreSQL mode. */
class JdbcAnswerAuditLogTest {

    final JdbcDataSource dataSource = JdbcPausedConversationsTest.h2();

    @Test
    void anAnswerIsKeptWithItsEvidenceModelPromptVersionAndTrace() throws Exception {
        var log = new JdbcAnswerAuditLog(dataSource, 2, "gpt-5-mini", "2026-12-09", () -> "trace-abc").createTable();

        log.record(new AnswerAuditEntry(
                Instant.parse("2026-06-01T12:00:00Z"),
                "M-1001",
                "PPO-Gold",
                "conv-1",
                "Do I need prior authorization for an MRI?",
                RoutingPath.GRAPH,
                List.of(2027),
                List.of("Knee MRI Scan", "Lateral Meniscus Tear"),
                List.of(Map.of("coinsurance", 0.25, "priorAuth", true, "validFrom", LocalDate.of(2027, 1, 1))),
                "",
                true,
                "health_record",
                List.of("Lateral Meniscus Tear"),
                "Yes, prior authorization is required."));

        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("SELECT * FROM answer_audit")) {
            assertThat(row.next()).isTrue();
            assertThat(row.getString("member_id")).isEqualTo("M-1001");
            assertThat(row.getString("conversation_id")).isEqualTo("conv-1");
            assertThat(row.getString("trace_id")).isEqualTo("trace-abc");
            assertThat(row.getString("routing_path")).isEqualTo(RoutingPath.GRAPH.label());
            assertThat(row.getString("plan_years")).isEqualTo("[2027]");
            assertThat(row.getString("terms")).isEqualTo("[\"Knee MRI Scan\",\"Lateral Meniscus Tear\"]");
            assertThat(row.getString("graph_records"))
                    .contains("\"coinsurance\":0.25").contains("\"priorAuth\":true").contains("2027-01-01");
            assertThat(row.getBoolean("member_record_read")).isTrue();
            assertThat(row.getString("condition_source")).isEqualTo("health_record");
            assertThat(row.getString("added_conditions")).isEqualTo("[\"Lateral Meniscus Tear\"]");
            assertThat(row.getString("model")).isEqualTo("gpt-5-mini");
            assertThat(row.getString("prompt_version")).isEqualTo("2026-12-09");
            assertThat(row.getString("answer")).isEqualTo("Yes, prior authorization is required.");
            assertThat(row.next()).isFalse();
        }
    }

    @Test
    void outsideATraceTheTraceIdIsEmpty() throws Exception {
        var log = new JdbcAnswerAuditLog(dataSource, 2, "m", "v", () -> null).createTable();

        log.record(new AnswerAuditEntry(Instant.EPOCH, "M-1", "P", "c", "q", RoutingPath.HANDBOOK,
                List.of(), List.of(), List.of(), "passage", false, "", List.of(), "a"));

        try (Connection connection = dataSource.getConnection();
                ResultSet row = connection.createStatement().executeQuery("SELECT trace_id, handbook_context FROM answer_audit")) {
            assertThat(row.next()).isTrue();
            assertThat(row.getString("trace_id")).isNull();
            assertThat(row.getString("handbook_context")).isEqualTo("passage");
        }
    }
}
