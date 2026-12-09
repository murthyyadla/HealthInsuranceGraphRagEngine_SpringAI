package com.myhealthinsure.adapter.neo4j;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Which conditions the graph links to which procedures: the coverage query only follows these. */
class OntologyIndicationsTest {

    @Test
    void aKneeMriIsIndicatedForEitherMeniscusTear() {
        // Regression: only the lateral tear was linked to the knee MRI, so a medial-tear question
        // found the lateral tear's rule, which the model rightly declined, and fell back to the handbook.
        assertThat(Ontology.RELATIONSHIP_STATEMENTS)
                .contains(indication("C001", "P002"))
                .contains(indication("C002", "P002"));
    }

    @Test
    void eachLinkIsSeededOnce() {
        assertThat(Ontology.RELATIONSHIP_STATEMENTS).doesNotHaveDuplicates();
    }

    private static String indication(String conditionId, String procedureId) {
        return "MATCH (c:FHIR_Condition {fhir_id: '" + conditionId + "'}), (p:FHIR_Procedure {fhir_id: '"
                + procedureId + "'}) CREATE (c)-[:INDICATES_PROCEDURE]->(p)";
    }
}
