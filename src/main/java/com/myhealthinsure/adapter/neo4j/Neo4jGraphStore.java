package com.myhealthinsure.adapter.neo4j;

import com.myhealthinsure.domain.error.GraphUnavailableException;
import com.myhealthinsure.domain.port.GraphStore;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.neo4j.driver.AccessMode;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.neo4j.driver.SessionConfig;
import org.neo4j.driver.TransactionConfig;
import org.neo4j.driver.exceptions.Neo4jException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Looks coverage up with the fixed {@link Ontology#COVERAGE_QUERY}, read-only and with a timeout,
 * over one long-lived driver. Terms and plan years reach Neo4j only as query parameters. Coverage
 * rules are looked up in the member's plan: in the plan years the question named, or else as of
 * today on {@code clock}, so only the plan version in effect today answers.
 */
public final class Neo4jGraphStore implements GraphStore, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(Neo4jGraphStore.class);
    /** Shorter terms match by accident: "" matches every name and "er" matches "Lateral". */
    static final int MIN_TERM_LENGTH = 3;
    private static final SessionConfig READ_ONLY =
            SessionConfig.builder().withDefaultAccessMode(AccessMode.READ).build();

    private final Driver driver;
    private final TransactionConfig transactionConfig;
    private final Clock clock;

    public Neo4jGraphStore(Driver driver, Duration queryTimeout, Clock clock) {
        this.driver = driver;
        this.transactionConfig = TransactionConfig.builder().withTimeout(queryTimeout).build();
        this.clock = clock;
    }

    @Override
    public List<Map<String, Object>> findCoverage(String planId, List<String> terms, List<Integer> planYears) {
        List<String> searchable = searchableTerms(terms);
        if (searchable.isEmpty()) {
            return List.of();
        }
        return runRead(Ontology.COVERAGE_QUERY, Map.of(
                "plan_id", planId,
                "terms", searchable,
                "plan_years", List.copyOf(planYears),
                "as_of", LocalDate.now(clock)));
    }

    @Override
    public String coverageQuery() {
        return Ontology.COVERAGE_QUERY;
    }

    /** Trimmed, at least {@link #MIN_TERM_LENGTH} characters, without case-insensitive repeats. */
    static List<String> searchableTerms(List<String> terms) {
        Map<String, String> byLowerCase = new LinkedHashMap<>();
        for (String term : terms) {
            String trimmed = term == null ? "" : term.strip();
            if (trimmed.length() >= MIN_TERM_LENGTH) {
                byLowerCase.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
            }
        }
        return List.copyOf(byLowerCase.values());
    }

    private List<Map<String, Object>> runRead(String cypher, Map<String, Object> parameters) {
        long started = System.nanoTime();
        List<Map<String, Object>> records;
        try (Session session = driver.session(READ_ONLY)) {
            records = session.executeRead(
                    tx -> tx.run(cypher, parameters).list(Record::asMap), transactionConfig);
        } catch (Neo4jException e) {
            log.atWarn()
                    .addKeyValue("error_type", e.getClass().getSimpleName())
                    .addKeyValue("timeout", transactionConfig.timeout())
                    .log("Neo4j read failed");
            throw new GraphUnavailableException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        }
        log.atInfo()
                .addKeyValue("records", records.size())
                .addKeyValue("duration_ms", (System.nanoTime() - started) / 1_000_000)
                .log("Neo4j read completed");
        return records;
    }

    @Override
    public void close() {
        driver.close();
    }
}
