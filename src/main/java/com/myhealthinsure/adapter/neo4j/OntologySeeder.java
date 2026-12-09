package com.myhealthinsure.adapter.neo4j;

import java.time.Duration;
import java.time.Year;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Query;
import org.neo4j.driver.Session;
import org.neo4j.driver.TransactionConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Destructively (re)seeds the coverage ontology into Neo4j. */
public final class OntologySeeder {

    private static final Logger log = LoggerFactory.getLogger(OntologySeeder.class);

    private OntologySeeder() {}

    /**
     * Wipe every node, then write the ontology: conditions and procedures, then each health plan
     * with every plan version that has rules. Warns when a plan has no version for
     * {@code currentPlanYear}, since its lookups this year will then fall back to the handbook.
     * Neo4j errors propagate to the caller.
     */
    public static void seed(Driver driver, Duration queryTimeout, Year currentPlanYear) {
        TransactionConfig config = TransactionConfig.builder().withTimeout(queryTimeout).build();
        List<Query> statements = statements();
        log.atInfo()
                .addKeyValue("statements", statements.size())
                .addKeyValue("plans", Ontology.planIds())
                .log("Seeding ontology");
        List<String> missing = Ontology.plansWithoutVersion(currentPlanYear);
        if (!missing.isEmpty()) {
            log.atWarn()
                    .addKeyValue("plan_year", currentPlanYear)
                    .addKeyValue("plans", missing)
                    .log("No plan version for the current plan year: add its rules to Ontology; "
                            + "until then these plans' rules are never found and answers come from the handbook");
        }
        try (Session session = driver.session()) {
            for (Query statement : statements) {
                session.run(statement, config).consume();
            }
        }
    }

    /**
     * In order: wipe, constraints, condition and procedure nodes, their relationships, then one
     * statement per health plan. The same whatever year the seed runs in.
     */
    static List<Query> statements() {
        List<Query> statements = new ArrayList<>();
        statements.add(new Query(Ontology.WIPE_STATEMENT));
        statements.add(new Query(Ontology.DROP_LEGACY_CONSTRAINT));
        statements.add(new Query(Ontology.PLAN_ID_CONSTRAINT));
        Ontology.NODE_STATEMENTS.forEach(s -> statements.add(new Query(s)));
        Ontology.RELATIONSHIP_STATEMENTS.forEach(s -> statements.add(new Query(s)));
        for (String planId : Ontology.planIds()) {
            // Not Map.of: a plan without a type has a null plan_type, which leaves the property out.
            Map<String, Object> parameters = new HashMap<>();
            parameters.put("plan_id", planId);
            parameters.put("plan_name", Ontology.planName(planId));
            parameters.put("plan_type", Ontology.planType(planId).orElse(null));
            parameters.put("versions", Ontology.planVersions(planId));
            statements.add(new Query(Ontology.PLAN_STATEMENT, parameters));
        }
        return List.copyOf(statements);
    }
}
