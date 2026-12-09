package com.myhealthinsure.adapter.neo4j;

import java.time.Year;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The coverage graph's ontology: what the seed command writes and how coverage is looked up.
 * Keep {@link #COVERAGE_QUERY} and the seed statements in step: change the ontology here only.
 *
 * <pre>
 * (:HealthPlan {planId})
 *   -[:HAS_VERSION {planYear}]-> (:PlanVersion {validFrom, validTo})
 *   -[:HAS_RULE]-> (:CoverageRule {service, copay | coinsurance, priorAuth})
 *   -[:APPLIES_TO]-> (:FHIR_Procedure) <-[:INDICATES_PROCEDURE]- (:FHIR_Condition)
 * </pre>
 */
public final class Ontology {

    /**
     * Coverage paths in the member's plan ({@code $plan_id}, ignoring case), in the plan versions of
     * {@code $plan_years} when that list is not empty, otherwise in the version in effect on
     * {@code $as_of} (a date), oldest plan year first, where ANY of {@code $terms} names the condition or the
     * procedure, ignoring case: the display name contains the term, or the term contains one of the
     * node's aliases as whole words (so "Diagnostic imaging (MRI)" finds "Knee MRI Scan" through
     * "mri").
     *
     * <p>A fixed query, not one the LLM writes: generated queries required a condition term AND a
     * procedure term to match, so one term worded as a benefit category ("Imaging") hid records
     * that were there.
     */
    public static final String COVERAGE_QUERY = """
            MATCH (plan:HealthPlan)-[version:HAS_VERSION]->(pv:PlanVersion)-[:HAS_RULE]->(r:CoverageRule)\
            -[:APPLIES_TO]->(p:FHIR_Procedure)<-[:INDICATES_PROCEDURE]-(c:FHIR_Condition)
            WHERE toLower(plan.planId) = toLower($plan_id)
              AND (version.planYear IN $plan_years
                   OR (size($plan_years) = 0 AND pv.validFrom <= $as_of AND $as_of <= pv.validTo))
              AND any(term IN $terms WHERE
                    toLower(c.display_name) CONTAINS toLower(term)
                 OR toLower(p.display_name) CONTAINS toLower(term)
                 OR any(alias IN coalesce(c.aliases, []) + coalesce(p.aliases, [])
                        WHERE toLower(term) =~ ('(?s).*\\\\b' + alias + '\\\\b.*')))
            RETURN plan.planId AS plan_id, version.planYear AS plan_year, properties(pv) AS plan_version,
                   properties(c) AS condition, properties(p) AS procedure, properties(r) AS coverage_rule
            ORDER BY plan_year
            LIMIT 25""";

    /**
     * Aliases become part of a regular expression in {@link #COVERAGE_QUERY}, so they are limited
     * to lowercase words of letters and digits. Keep them specific: a generic word such as
     * "imaging" would make every imaging question match this procedure.
     */
    static final Pattern SAFE_ALIAS = Pattern.compile("[a-z0-9]+( [a-z0-9]+)*");

    public static final String WIPE_STATEMENT = "MATCH (n) DETACH DELETE n";

    /**
     * Constraints outlive the wipe. This one belonged to coverage rules versioned on the rule node
     * (HL7_CoverageRule), which this ontology replaced with plan versions.
     */
    public static final String DROP_LEGACY_CONSTRAINT = "DROP CONSTRAINT coverage_rule_version IF EXISTS";

    /** One node per health plan, so its versions hang off a single plan. */
    public static final String PLAN_ID_CONSTRAINT = """
            CREATE CONSTRAINT health_plan_id IF NOT EXISTS
            FOR (plan:HealthPlan) REQUIRE plan.planId IS UNIQUE""";

    /** The kinds of clinical node, each with its Neo4j label and the property holding its code. */
    public enum ClinicalKind {
        CONDITION("FHIR_Condition", "icd10_code"),
        PROCEDURE("FHIR_Procedure", "cpt_code");

        public final String label;
        public final String codeProperty;

        ClinicalKind(String label, String codeProperty) {
            this.label = label;
            this.codeProperty = codeProperty;
        }
    }

    /**
     * A condition or procedure node: {@code fhir_id}, its ICD-10 or CPT code, {@code display_name}
     * and {@code aliases}. The graph seed and the handbook index's chunk metadata both read these.
     */
    public record ClinicalNode(
            ClinicalKind kind, String fhirId, String code, String displayName, List<String> aliases) {

        public ClinicalNode {
            for (String literal : List.of(fhirId, code, displayName)) {
                if (literal.contains("'") || literal.contains("\\")) {
                    throw new IllegalArgumentException("Unsafe ontology value: " + literal);
                }
            }
            Ontology.aliases(aliases.toArray(String[]::new));
            aliases = List.copyOf(aliases);
        }

        String createStatement() {
            return "CREATE (:" + kind.label + " {fhir_id: '" + fhirId + "', " + kind.codeProperty
                    + ": '" + code + "', display_name: '" + displayName + "', aliases: "
                    + Ontology.aliases(aliases.toArray(String[]::new)) + "})";
        }
    }

    public static final List<ClinicalNode> CLINICAL_NODES = List.of(
            new ClinicalNode(ClinicalKind.CONDITION, "C001", "M23.22", "Lateral Meniscus Tear",
                    List.of("meniscus tear", "torn meniscus", "meniscal tear", "lateral meniscus")),
            new ClinicalNode(ClinicalKind.CONDITION, "C002", "M23.23", "Medial Meniscus Tear",
                    List.of("meniscus tear", "torn meniscus", "meniscal tear", "medial meniscus")),
            new ClinicalNode(ClinicalKind.PROCEDURE, "P001", "29881", "Arthroscopic Meniscectomy",
                    List.of("meniscectomy", "knee arthroscopy", "arthroscopic knee surgery")),
            new ClinicalNode(ClinicalKind.PROCEDURE, "P002", "73721", "Knee MRI Scan",
                    List.of("mri", "mri scan", "knee mri", "magnetic resonance imaging")));

    public static final List<String> NODE_STATEMENTS =
            CLINICAL_NODES.stream().map(ClinicalNode::createStatement).toList();

    /** The procedure ids {@link #NODE_STATEMENTS} creates; every rule must apply to one of them. */
    static final List<String> PROCEDURE_IDS = CLINICAL_NODES.stream()
            .filter(node -> node.kind() == ClinicalKind.PROCEDURE)
            .map(ClinicalNode::fhirId)
            .toList();

    /** A procedure ({@code fhir_id}) a condition ({@code fhir_id}) is a reason for. */
    record Indication(String conditionId, String procedureId) {

        String createStatement() {
            return "MATCH (c:FHIR_Condition {fhir_id: '" + conditionId + "'}), (p:FHIR_Procedure {fhir_id: '"
                    + procedureId + "'}) CREATE (c)-[:INDICATES_PROCEDURE]->(p)";
        }
    }

    /**
     * The coverage query reaches a rule only through a condition linked to its procedure: a
     * condition with no link here is never answered from the graph.
     */
    static final List<Indication> INDICATIONS = List.of(
            new Indication("C001", "P002"), // Lateral Meniscus Tear -> Knee MRI Scan
            new Indication("C002", "P002")); // Medial Meniscus Tear -> Knee MRI Scan

    /** Run after the conditions and procedures exist. */
    public static final List<String> RELATIONSHIP_STATEMENTS =
            INDICATIONS.stream().map(Indication::createStatement).toList();

    /** A coverage rule in one plan version, and the procedure ({@code fhir_id}) it applies to. */
    record Rule(String procedureId, Map<String, Object> properties) {}

    /**
     * Each health plan's rules, by the plan year they apply to. For a new plan year, add its
     * entry and re-run seed-graph; until then the plan has no version that year, the graph finds
     * nothing and answers fall back to the handbook. Earlier entries never change. A plan year runs
     * from 1 January to 31 December.
     */
    static final Map<String, SortedMap<Year, List<Rule>>> PLANS = Map.of(
            "PPO-Gold", new TreeMap<>(Map.of(
                    Year.of(2025), List.of(new Rule("P002",
                            Map.of("service", "MRI", "copay", 150, "priorAuth", false))),
                    Year.of(2026), List.of(new Rule("P002",
                            Map.of("service", "MRI", "coinsurance", 0.20, "priorAuth", true))),
                    Year.of(2027), List.of(new Rule("P002",
                            Map.of("service", "MRI", "coinsurance", 0.25, "priorAuth", true))))));

    /**
     * Writes one plan ({@code $plan_id}) with a version per entry of {@code $versions}, as built by
     * {@link #planVersions}, and the rules of each version. Run after the procedures exist: a rule
     * whose procedure is missing would be dropped, so {@code OntologySeederTest} checks they match.
     */
    public static final String PLAN_STATEMENT = """
            CREATE (plan:HealthPlan {planId: $plan_id})
            WITH plan
            UNWIND $versions AS v
            CREATE (plan)-[:HAS_VERSION {planYear: v.planYear}]->\
            (pv:PlanVersion {validFrom: v.validFrom, validTo: v.validTo})
            WITH pv, v
            UNWIND v.rules AS rule
            MATCH (p:FHIR_Procedure {fhir_id: rule.procedure})
            CREATE (pv)-[:HAS_RULE]->(r:CoverageRule)-[:APPLIES_TO]->(p)
            SET r = rule.properties""";

    /** The plan ids to seed, each written by {@link #PLAN_STATEMENT}. */
    public static List<String> planIds() {
        return PLANS.keySet().stream().sorted().toList();
    }

    /**
     * The clinical nodes {@code text} names, in ontology order: it contains a node's display name,
     * or one of its aliases as whole words, also in the plural ("MRIs", "meniscal tears"), ignoring
     * case. A node is left out when every mention of it lies inside a longer mention of another
     * node: "medial meniscus tear" names the medial tear only, though "meniscus tear" is an alias of
     * both tears. Handbook chunks are tagged, and questions matched, by this rule.
     */
    public static List<ClinicalNode> mentionedIn(String text) {
        String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        Map<ClinicalNode, List<int[]>> mentions = new LinkedHashMap<>();
        for (ClinicalNode node : CLINICAL_NODES) {
            List<int[]> spans = new ArrayList<>();
            addSpans(spans, Pattern.compile(Pattern.quote(node.displayName().toLowerCase(Locale.ROOT))), lower);
            node.aliases().forEach(alias -> addSpans(spans, wholeWords(alias), lower));
            if (!spans.isEmpty()) {
                mentions.put(node, spans);
            }
        }
        return mentions.keySet().stream()
                .filter(node -> mentions.get(node).stream().anyMatch(span -> !insideLongerMention(span, node, mentions)))
                .toList();
    }

    private static void addSpans(List<int[]> spans, Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            spans.add(new int[] {matcher.start(), matcher.end()});
        }
    }

    private static boolean insideLongerMention(int[] span, ClinicalNode node, Map<ClinicalNode, List<int[]>> mentions) {
        return mentions.entrySet().stream()
                .filter(other -> other.getKey() != node)
                .flatMap(other -> other.getValue().stream())
                .anyMatch(longer -> longer[0] <= span[0] && span[1] <= longer[1]
                        && longer[1] - longer[0] > span[1] - span[0]);
    }

    private static Pattern wholeWords(String alias) {
        return Pattern.compile("\\b" + Pattern.quote(alias) + "(?:s|es)?\\b");
    }

    /** The seeded plan id that {@code planId} names, ignoring case as {@link #COVERAGE_QUERY} does. */
    public static Optional<String> seededPlanId(String planId) {
        return planIds().stream().filter(id -> id.equalsIgnoreCase(planId)).findFirst();
    }

    /** The {@code $versions} of {@code planId} for {@link #PLAN_STATEMENT}, oldest first. */
    public static List<Map<String, Object>> planVersions(String planId) {
        List<Map<String, Object>> versions = new ArrayList<>();
        PLANS.get(planId).forEach((planYear, rules) -> versions.add(Map.of(
                "planYear", planYear.getValue(),
                "validFrom", planYear.atDay(1),
                "validTo", planYear.atMonth(12).atEndOfMonth(),
                "rules", rules.stream()
                        .map(rule -> Map.of("procedure", rule.procedureId(), "properties", rule.properties()))
                        .toList())));
        return List.copyOf(versions);
    }

    /** The latest plan year of seeded plan {@code planId} (ignoring case), or empty when not seeded. */
    public static Optional<Year> latestPlanYear(String planId) {
        return seededPlanId(planId).map(id -> PLANS.get(id).lastKey());
    }

    /** The plans with no version for {@code planYear}: lookups in that year find none of their rules. */
    public static List<String> plansWithoutVersion(Year planYear) {
        return planIds().stream().filter(id -> !PLANS.get(id).containsKey(planYear)).toList();
    }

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
