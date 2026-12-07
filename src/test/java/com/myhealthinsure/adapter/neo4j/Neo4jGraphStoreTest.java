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
import java.time.Duration;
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
        return new Neo4jGraphStore(driver, Duration.ofSeconds(5));
    }

    @Test
    void returnsEachMatchingRecordAsAMap() {
        graphReturns(List.of(MRI_RULE));

        assertThat(store().findCoverage(List.of("meniscus tear", "Imaging"))).containsExactly(MRI_RULE);
        verify(tx).run(Ontology.COVERAGE_QUERY, Map.of("terms", List.of("meniscus tear", "Imaging")));
    }

    @Test
    void termsReachNeo4jOnlyAsAParameterNeverInTheQueryText() {
        graphReturns(List.of());
        String hostile = "x' OR 1=1 DETACH DELETE c //";

        store().findCoverage(List.of(hostile));

        verify(tx).run(Ontology.COVERAGE_QUERY, Map.of("terms", List.of(hostile)));
        assertThat(store().coverageQuery()).isEqualTo(Ontology.COVERAGE_QUERY);
    }

    @Test
    void blankTooShortAndRepeatedTermsAreNotSearched() {
        graphReturns(List.of());

        // "" matches every name and "er" matches "Lateral"; "mri" repeats "MRI".
        store().findCoverage(Arrays.asList(" MRI ", "", "  ", null, "er", "mri", "Imaging"));

        verify(tx).run(Ontology.COVERAGE_QUERY, Map.of("terms", List.of("MRI", "Imaging")));
    }

    @Test
    void noSearchableTermsMeansNoQueryAtAll() {
        assertThat(store().findCoverage(List.of("", "er"))).isEmpty();
        verifyNoInteractions(driver);
    }

    @Test
    @SuppressWarnings("unchecked")
    void runsOnlyInAReadTransactionWithATimeout() {
        graphReturns(List.of(MRI_RULE));

        store().findCoverage(List.of("meniscus tear"));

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

        assertThatThrownBy(() -> store().findCoverage(List.of("meniscus tear")))
                .isInstanceOf(GraphUnavailableException.class)
                .hasCause(error);
        verify(session).close();
    }

    @Test
    void oneDriverServesEveryQueryUntilClosed() {
        graphReturns(List.of(MRI_RULE));
        Neo4jGraphStore store = store();

        store.findCoverage(List.of("meniscus tear"));
        store.findCoverage(List.of("Knee MRI"));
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
