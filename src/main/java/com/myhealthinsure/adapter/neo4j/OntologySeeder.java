package com.myhealthinsure.adapter.neo4j;

import java.time.Duration;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;
import org.neo4j.driver.TransactionConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Destructively (re)seeds the coverage ontology into Neo4j. */
public final class OntologySeeder {

    private static final Logger log = LoggerFactory.getLogger(OntologySeeder.class);

    private OntologySeeder() {}

    /** Wipe every node, then write the ontology. Neo4j errors propagate to the caller. */
    public static void seed(Driver driver, Duration queryTimeout) {
        TransactionConfig config = TransactionConfig.builder().withTimeout(queryTimeout).build();
        try (Session session = driver.session()) {
            session.run(Ontology.WIPE_STATEMENT, config).consume();
            log.atInfo()
                    .addKeyValue("statements", Ontology.NODE_STATEMENTS.size())
                    .log("Creating ontology nodes");
            for (String statement : Ontology.NODE_STATEMENTS) {
                session.run(statement, config).consume();
            }
            log.atInfo()
                    .addKeyValue("statements", Ontology.RELATIONSHIP_STATEMENTS.size())
                    .log("Creating ontology relationships");
            for (String statement : Ontology.RELATIONSHIP_STATEMENTS) {
                session.run(statement, config).consume();
            }
        }
    }
}
