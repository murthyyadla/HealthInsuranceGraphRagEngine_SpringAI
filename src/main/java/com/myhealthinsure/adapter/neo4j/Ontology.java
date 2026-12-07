package com.myhealthinsure.adapter.neo4j;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The coverage graph's ontology: what the seed command writes and how coverage is looked up.
 * Keep {@link #COVERAGE_QUERY} and the seed statements in step: change the ontology here only.
 */
public final class Ontology {

    /**
     * Coverage paths where ANY of {@code $terms} names the condition or the procedure, ignoring
     * case: the display name contains the term, or the term contains one of the node's aliases as
     * whole words (so "Diagnostic imaging (MRI)" finds "Knee MRI Scan" through "mri").
     *
     * <p>A fixed query, not one the LLM writes: generated queries required a condition term AND a
     * procedure term to match, so one term worded as a benefit category ("Imaging") hid records
     * that were there.
     */
    public static final String COVERAGE_QUERY = """
            MATCH (c:FHIR_Condition)-[:INDICATES_PROCEDURE]->(p:FHIR_Procedure)\
            -[:GOVERNED_BY_RULE]->(r:HL7_CoverageRule)
            WHERE any(term IN $terms WHERE
                    toLower(c.display_name) CONTAINS toLower(term)
                 OR toLower(p.display_name) CONTAINS toLower(term)
                 OR any(alias IN coalesce(c.aliases, []) + coalesce(p.aliases, [])
                        WHERE toLower(term) =~ ('(?s).*\\\\b' + alias + '\\\\b.*')))
            RETURN properties(c) AS condition, properties(p) AS procedure, properties(r) AS coverage_rule
            LIMIT 25""";

    /**
     * Aliases become part of a regular expression in {@link #COVERAGE_QUERY}, so they are limited
     * to lowercase words of letters and digits. Keep them specific: a generic word such as
     * "imaging" would make every imaging question match this procedure.
     */
    static final Pattern SAFE_ALIAS = Pattern.compile("[a-z0-9]+( [a-z0-9]+)*");

    public static final String WIPE_STATEMENT = "MATCH (n) DETACH DELETE n";

    public static final List<String> NODE_STATEMENTS = List.of(
            "CREATE (:FHIR_Condition {fhir_id: 'C001', icd10_code: 'M23.22', "
                    + "display_name: 'Lateral Meniscus Tear', aliases: "
                    + aliases("meniscus tear", "torn meniscus", "meniscal tear", "lateral meniscus")
                    + "})",
            "CREATE (:FHIR_Condition {fhir_id: 'C002', icd10_code: 'M23.23', "
                    + "display_name: 'Medial Meniscus Tear', aliases: "
                    + aliases("meniscus tear", "torn meniscus", "meniscal tear", "medial meniscus")
                    + "})",
            "CREATE (:FHIR_Procedure {fhir_id: 'P001', cpt_code: '29881', "
                    + "display_name: 'Arthroscopic Meniscectomy', aliases: "
                    + aliases("meniscectomy", "knee arthroscopy", "arthroscopic knee surgery")
                    + "})",
            "CREATE (:FHIR_Procedure {fhir_id: 'P002', cpt_code: '73721', "
                    + "display_name: 'Knee MRI Scan', aliases: "
                    + aliases("mri", "mri scan", "knee mri", "magnetic resonance imaging")
                    + "})",
            "CREATE (:HL7_CoverageRule {rule_id: 'R001', requirement: 'Prior Authorization Required', "
                    + "copay: '$250', co_insurance: '20%'})");

    public static final List<String> RELATIONSHIP_STATEMENTS = List.of(
            "MATCH (c:FHIR_Condition {fhir_id: 'C001'}), (p:FHIR_Procedure {fhir_id: 'P002'}) "
                    + "CREATE (c)-[:INDICATES_PROCEDURE]->(p)",
            "MATCH (p:FHIR_Procedure {fhir_id: 'P002'}), (r:HL7_CoverageRule {rule_id: 'R001'}) "
                    + "CREATE (p)-[:GOVERNED_BY_RULE]->(r)");

    /** A Cypher list literal of aliases; fails at class load if one isn't {@link #SAFE_ALIAS}. */
    static String aliases(String... values) {
        for (String value : values) {
            if (!SAFE_ALIAS.matcher(value).matches()) {
                throw new IllegalArgumentException("Unsafe ontology alias: '" + value + "'");
            }
        }
        return Stream.of(values).map(v -> "'" + v + "'").collect(Collectors.joining(", ", "[", "]"));
    }

    private Ontology() {}
}
