package com.myhealthinsure.adapter.neo4j;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhealthinsure.domain.error.GraphUnavailableException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.neo4j.driver.AccessMode;
import org.neo4j.driver.Config;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Result;
import org.neo4j.driver.Session;
import org.neo4j.driver.SessionConfig;
import org.neo4j.driver.TransactionCallback;
import org.neo4j.driver.TransactionConfig;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.exceptions.ClientException;
import org.neo4j.driver.exceptions.Neo4jException;
import org.neo4j.driver.exceptions.ServiceUnavailableException;
import org.neo4j.driver.exceptions.TransientException;

/** Neo4jGraphStore at its own interface, against a mocked neo4j driver. */
class Neo4jGraphStoreTest {

    static final Map<String, Object> MRI_RULE = Map.of("procedure", "Knee MRI Scan", "copay", "$250");
    static final String PLAN = "PPO-Gold";
    static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T15:00:00Z"), ZoneId.of("UTC"));

    final Driver driver = mock(Driver.class);
    final Session session = mock(Session.class);
    final TransactionContext tx = mock(TransactionContext.class);

    @SuppressWarnings("unchecked")
    void graphReturns(List<Map<String, Object>> rows) {
        when(driver.session(any(SessionConfig.class))).thenReturn(session);
        Result result = mock(Result.class);
        when(tx.run(any(String.class), anyMap())).thenReturn(result);
        when(result.list(any())).thenAnswer(inv -> {
            Function<Record, Map<String, Object>> mapper = inv.getArgument(0);
            return rows.stream().map(row -> {
                Record record = mock(Record.class);
                when(record.asMap()).thenReturn(row);
                return mapper.apply(record);
            }).toList();
        });
        when(session.executeRead(any(TransactionCallback.class), any(TransactionConfig.class)))
                .thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).execute(tx));
    }

    Neo4jGraphStore store() {
        return new Neo4jGraphStore(driver, Duration.ofSeconds(5), CLOCK);
    }

    static Map<String, Object> params(List<String> terms) {
        return Map.of("plan_id", PLAN, "terms", terms, "plan_years", List.of(), "as_of", TODAY);
    }

    @Test
    void looksCoverageUpAsOfTodaySoOnlyTheCurrentPlanYearAnswers() {
        graphReturns(List.of());
        // 23:30 on 31 Dec in New York is already 1 Jan in UTC: the clock's zone decides the day.
        Clock newYearsEve = Clock.fixed(Instant.parse("2027-01-01T04:30:00Z"), ZoneId.of("America/New_York"));

        new Neo4jGraphStore(driver, Duration.ofSeconds(5), newYearsEve).findCoverage(PLAN, List.of("MRI"), List.of());

        verify(tx).run(Ontology.COVERAGE_QUERY,
                Map.of("plan_id", PLAN, "terms", List.of("MRI"), "plan_years", List.of(), "as_of", LocalDate.of(2026, 12, 31)));
        assertThat(Ontology.COVERAGE_QUERY)
                .contains("size($plan_years) = 0 AND pv.validFrom <= $as_of AND $as_of <= pv.validTo");
    }

    @Test
    void namedPlanYearsAreLookedUpInsteadOfTodaysVersionOldestFirst() {
        // Regression: the query only ever used the version in effect today, so "compare 2025 and
        // 2026" got the 2026 rule alone and the comparison fell back to the handbook.
        graphReturns(List.of());

        store().findCoverage(PLAN, List.of("meniscus tear"), List.of(2025, 2026));

        verify(tx).run(Ontology.COVERAGE_QUERY, Map.of(
                "plan_id", PLAN, "terms", List.of("meniscus tear"), "plan_years", List.of(2025, 2026), "as_of", TODAY));
        assertThat(Ontology.COVERAGE_QUERY)
                .contains("version.planYear IN $plan_years")
                .contains("ORDER BY plan_year");
    }

    @Test
    void looksCoverageUpOnlyInTheMembersPlan() {
        graphReturns(List.of());

        store().findCoverage("HMO-Silver", List.of("MRI"), List.of());

        verify(tx).run(Ontology.COVERAGE_QUERY,
                Map.of("plan_id", "HMO-Silver", "terms", List.of("MRI"), "plan_years", List.of(), "as_of", TODAY));
        assertThat(Ontology.COVERAGE_QUERY).contains("toLower(plan.planId) = toLower($plan_id)");
    }

    @Test
    void returnsEachMatchingRecordAsAMap() {
        graphReturns(List.of(MRI_RULE));

        assertThat(store().findCoverage(PLAN, List.of("meniscus tear", "Imaging"), List.of())).containsExactly(MRI_RULE);
        verify(tx).run(Ontology.COVERAGE_QUERY, params(List.of("meniscus tear", "Imaging")));
    }

    @Test
    void termsReachNeo4jOnlyAsAParameterNeverInTheQueryText() {
        graphReturns(List.of());
        String hostile = "x' OR 1=1 DETACH DELETE c //";

        store().findCoverage(PLAN, List.of(hostile), List.of());

        verify(tx).run(Ontology.COVERAGE_QUERY, params(List.of(hostile)));
        assertThat(store().coverageQuery()).isEqualTo(Ontology.COVERAGE_QUERY);
    }

    @Test
    void blankTooShortAndRepeatedTermsAreNotSearched() {
        graphReturns(List.of());

        // "" matches every name and "er" matches "Lateral"; "mri" repeats "MRI".
        store().findCoverage(PLAN, Arrays.asList(" MRI ", "", "  ", null, "er", "mri", "Imaging"), List.of());

        verify(tx).run(Ontology.COVERAGE_QUERY, params(List.of("MRI", "Imaging")));
    }

    @Test
    void noSearchableTermsMeansNoQueryAtAll() {
        assertThat(store().findCoverage(PLAN, List.of("", "er"), List.of())).isEmpty();
        verifyNoInteractions(driver);
    }

    @Test
    @SuppressWarnings("unchecked")
    void runsOnlyInAReadTransactionWithATimeout() {
        graphReturns(List.of(MRI_RULE));

        store().findCoverage(PLAN, List.of("meniscus tear"), List.of());

        ArgumentCaptor<SessionConfig> sessionConfig = ArgumentCaptor.forClass(SessionConfig.class);
        verify(driver).session(sessionConfig.capture());
        assertThat(sessionConfig.getValue().defaultAccessMode()).isEqualTo(AccessMode.READ);
        ArgumentCaptor<TransactionConfig> txConfig = ArgumentCaptor.forClass(TransactionConfig.class);
        verify(session).executeRead(any(TransactionCallback.class), txConfig.capture());
        assertThat(txConfig.getValue().timeout()).isEqualTo(Duration.ofSeconds(5));
        verify(session, never()).executeWrite(any(TransactionCallback.class), any(TransactionConfig.class));
        verify(session).close();
    }

    static Stream<Neo4jException> driverFailures() {
        return Stream.of(
                new ServiceUnavailableException("Couldn't connect to neo4j-db:7687"),
                new ClientException("Writing in read access mode not allowed"),
                new TransientException("Neo.TransientError.Transaction.Terminated", "query exceeded 5s"));
    }

    @ParameterizedTest
    @MethodSource("driverFailures")
    @SuppressWarnings("unchecked")
    void driverFailuresSurfaceAsGraphUnavailable(Neo4jException error) {
        when(driver.session(any(SessionConfig.class))).thenReturn(session);
        when(session.executeRead(any(TransactionCallback.class), any(TransactionConfig.class)))
                .thenThrow(error);

        assertThatThrownBy(() -> store().findCoverage(PLAN, List.of("meniscus tear"), List.of()))
                .isInstanceOf(GraphUnavailableException.class)
                .hasCause(error);
        verify(session).close();
    }

    @Test
    void oneDriverServesEveryQueryUntilClosed() {
        graphReturns(List.of(MRI_RULE));
        Neo4jGraphStore store = store();

        store.findCoverage(PLAN, List.of("meniscus tear"), List.of());
        store.findCoverage(PLAN, List.of("Knee MRI"), List.of());
        verify(driver, never()).close();

        store.close();
        verify(driver).close();
    }

    @Test
    void driverHasAConnectionTimeoutAndNeverRetriesTransactions() {
        Config config = Neo4jDrivers.config(Duration.ofSeconds(3));

        assertThat(config.connectionTimeoutMillis()).isEqualTo(TimeUnit.SECONDS.toMillis(3));
        // Managed transactions retry for 30 s by default; the fallback must not wait.
        assertThat(config.maxTransactionRetryTimeMillis()).isZero();
    }
}
