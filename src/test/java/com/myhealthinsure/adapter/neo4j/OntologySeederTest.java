package com.myhealthinsure.adapter.neo4j;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Result;
import org.neo4j.driver.Session;
import org.neo4j.driver.TransactionConfig;

class OntologySeederTest {

    @Test
    void wipesThenCreatesNodesThenRelationshipsWithATimeout() {
        Driver driver = mock(Driver.class);
        Session session = mock(Session.class);
        when(driver.session()).thenReturn(session);
        List<String> statements = new ArrayList<>();
        List<Duration> timeouts = new ArrayList<>();
        when(session.run(any(String.class), any(TransactionConfig.class))).thenAnswer(inv -> {
            statements.add(inv.getArgument(0));
            timeouts.add(inv.<TransactionConfig>getArgument(1).timeout());
            return mock(Result.class);
        });

        OntologySeeder.seed(driver, Duration.ofSeconds(7));

        List<String> expected = new ArrayList<>();
        expected.add(Ontology.WIPE_STATEMENT);
        expected.addAll(Ontology.NODE_STATEMENTS);
        expected.addAll(Ontology.RELATIONSHIP_STATEMENTS);
        assertThat(statements).isEqualTo(expected);
        assertThat(timeouts).containsOnly(Duration.ofSeconds(7));
        verify(session).close();
    }

    @Test
    void everySeededLabelAndRelationshipIsUsedByTheCoverageQuery() {
        List<String> all = new ArrayList<>(Ontology.NODE_STATEMENTS);
        all.addAll(Ontology.RELATIONSHIP_STATEMENTS);
        for (String name : List.of("FHIR_Condition", "FHIR_Procedure", "HL7_CoverageRule",
                "INDICATES_PROCEDURE", "GOVERNED_BY_RULE")) {
            assertThat(all).anyMatch(s -> s.contains(name));
            assertThat(Ontology.COVERAGE_QUERY).contains(name);
        }
    }

    @Test
    void everyConditionAndProcedureIsSeededWithAliases() {
        assertThat(Ontology.NODE_STATEMENTS)
                .filteredOn(s -> s.contains(":FHIR_Condition") || s.contains(":FHIR_Procedure"))
                .hasSize(4)
                .allSatisfy(s -> assertThat(s).contains("aliases: ['"));
        assertThat(Ontology.COVERAGE_QUERY).contains("aliases");
    }

    @Test
    void aliasesRenderAsACypherList() {
        assertThat(Ontology.aliases("mri", "knee mri")).isEqualTo("['mri', 'knee mri']");
    }

    @Test
    void aliasesThatCouldBreakTheQueryOrItsRegexAreRejected() {
        for (String unsafe : List.of("MRI", "mri.*", "o'neil", " mri", "mri  scan", "")) {
            assertThatThrownBy(() -> Ontology.aliases(unsafe))
                    .as(unsafe)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
