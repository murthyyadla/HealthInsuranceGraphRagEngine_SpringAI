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
 * (:HealthPlan {planId, planName, planType})
 *   -[:HAS_VERSION {planYear}]-> (:PlanVersion {validFrom, validTo})
 *   -[:HAS_RULE]-> (:CoverageRule {service, copay | coinsurance, priorAuth})
 *   -[:APPLIES_TO]-> (:FHIR_Procedure) <-[:INDICATES_PROCEDURE]- (:FHIR_Condition)
 * </pre>
 */
public final class Ontology {

    /**
     * The insurer's brand, as answers show it: written into the handbook's chunks in place of the
     * PDF's and stated in the handbook prompt.
     */
    public static final String INSURER_NAME = "Boston";

    public static final String INSURER_COMPANY_NAME = INSURER_NAME + " Health and Life Insurance Co.";

    /**
     * Coverage paths in the member's plan ({@code $plan_id}, ignoring case), in the plan versions of
     * {@code $plan_years} when that list is not empty, otherwise in the version in effect on
     * {@code $as_of} (a date), oldest plan year first, where ANY of {@code $terms} names the condition or the
     * procedure, ignoring case: the display name contains the term, or the term contains one of the
     * node's aliases as whole words (so "left knee MRI" finds "Knee MRI Scan" through
     * "knee mri").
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
            RETURN plan.planId AS plan_id, plan.planName AS plan_name, plan.planType AS plan_type,
                   version.planYear AS plan_year, properties(pv) AS plan_version,
                   properties(c) AS condition, properties(p) AS procedure, properties(r) AS coverage_rule
            ORDER BY plan_year
            LIMIT 50""";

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
     * A condition or procedure node. The graph seed and the handbook index's chunk metadata both
     * read these.
     *
     * @param code its ICD-10 or CPT code
     * @param bodySites where on the body, as a question would name it ("lumbar", "lower back"); see
     *     {@link #atNamedSite}
     * @param genericAliases names it shares with nodes at other body sites ("mri", "herniated disc").
     *     They match text, but are not seeded: in {@link #COVERAGE_QUERY}, "mri" would make the term
     *     "Brain MRI Scan" find every MRI
     */
    public record ClinicalNode(
            ClinicalKind kind,
            String fhirId,
            String code,
            String displayName,
            List<String> aliases,
            List<String> bodySites,
            List<String> genericAliases) {

        public ClinicalNode {
            for (String literal : List.of(fhirId, code, displayName)) {
                if (literal.contains("'") || literal.contains("\\")) {
                    throw new IllegalArgumentException("Unsafe ontology value: " + literal);
                }
            }
            Ontology.aliases(aliases.toArray(String[]::new));
            Ontology.aliases(genericAliases.toArray(String[]::new));
            aliases = List.copyOf(aliases);
            bodySites = List.copyOf(bodySites);
            genericAliases = List.copyOf(genericAliases);
        }

        public ClinicalNode(
                ClinicalKind kind, String fhirId, String code, String displayName, List<String> aliases) {
            this(kind, fhirId, code, displayName, aliases, List.of(), List.of());
        }

        String createStatement() {
            return "CREATE (:" + kind.label + " {fhir_id: '" + fhirId + "', " + kind.codeProperty
                    + ": '" + code + "', display_name: '" + displayName + "', aliases: "
                    + Ontology.aliases(aliases.toArray(String[]::new)) + "})";
        }
    }

    /** Every MRI's {@link ClinicalNode#genericAliases}. */
    private static final List<String> MRI_ALIASES = List.of("mri", "mri scan", "magnetic resonance imaging");

    /** Every disc herniation's {@link ClinicalNode#genericAliases}: the body site says which disc. */
    private static final List<String> DISC_ALIASES =
            List.of("herniated disc", "herniated disk", "slipped disc", "slipped disk", "disc herniation");

    public static final List<ClinicalNode> CLINICAL_NODES = List.of(
            new ClinicalNode(ClinicalKind.CONDITION, "C001", "M23.26", "Lateral Meniscus Tear",
                    List.of("meniscus tear", "torn meniscus", "meniscal tear", "lateral meniscus")),
            new ClinicalNode(ClinicalKind.CONDITION, "C002", "M23.23", "Medial Meniscus Tear",
                    List.of("meniscus tear", "torn meniscus", "meniscal tear", "medial meniscus")),
            new ClinicalNode(ClinicalKind.CONDITION, "C003", "M75.100", "Rotator Cuff Tear",
                    List.of("rotator cuff", "torn rotator cuff")),
            new ClinicalNode(ClinicalKind.CONDITION, "C004", "M51.26", "Lumbar Disc Herniation",
                    List.of("herniated lumbar disc"), List.of("lumbar", "lower back"), DISC_ALIASES),
            new ClinicalNode(ClinicalKind.CONDITION, "C005", "G40.909", "Epilepsy",
                    List.of("epileptic", "seizure", "seizure disorder")),
            new ClinicalNode(ClinicalKind.CONDITION, "C006", "M87.059", "Hip Avascular Necrosis",
                    List.of("avascular necrosis", "osteonecrosis", "hip necrosis")),
            new ClinicalNode(ClinicalKind.CONDITION, "C007", "M50.20", "Cervical Disc Herniation",
                    List.of("herniated cervical disc"), List.of("cervical", "neck"), DISC_ALIASES),
            new ClinicalNode(ClinicalKind.PROCEDURE, "P001", "29881", "Arthroscopic Meniscectomy",
                    List.of("meniscectomy", "knee arthroscopy", "arthroscopic knee surgery")),
            new ClinicalNode(ClinicalKind.PROCEDURE, "P002", "73721", "Knee MRI Scan",
                    List.of("knee mri"), List.of("knee"), MRI_ALIASES),
            new ClinicalNode(ClinicalKind.PROCEDURE, "P003", "73221", "Shoulder MRI Scan",
                    List.of("shoulder mri"), List.of("shoulder"), MRI_ALIASES),
            new ClinicalNode(ClinicalKind.PROCEDURE, "P004", "72148", "Lumbar Spine MRI Scan",
                    List.of("lumbar mri", "lumbar spine mri", "lower back mri"),
                    List.of("lumbar", "lower back"), MRI_ALIASES),
            new ClinicalNode(ClinicalKind.PROCEDURE, "P005", "70551", "Brain MRI Scan",
                    List.of("brain mri", "head mri"), List.of("brain", "head"), MRI_ALIASES),
            // The CPT code is the knee MRI's too: 73721 is an MRI of any joint of the lower extremity.
            new ClinicalNode(ClinicalKind.PROCEDURE, "P006", "73721", "Hip MRI Scan",
                    List.of("hip mri"), List.of("hip"), MRI_ALIASES),
            // Not "cervical" alone as a site: "an MRI for cervical cancer" isn't of the neck.
            new ClinicalNode(ClinicalKind.PROCEDURE, "P007", "72141", "Cervical Spine MRI Scan",
                    List.of("cervical mri", "cervical spine mri", "neck mri"),
                    List.of("cervical spine", "neck"), MRI_ALIASES));

    /**
     * Body sites no seeded procedure concerns. A question naming a procedure at one of these (and no
     * condition the graph knows) has no rule in the graph: "Is an ankle MRI covered?" goes to the
     * handbook instead of being read as one of the seeded MRIs. Matched as whole words, also in the
     * plural. When a procedure is seeded for one of these, move the site to its body sites.
     */
    static final List<String> OTHER_BODY_SITES = List.of(
            "ankle", "foot", "wrist", "elbow", "spine", "spinal", "upper back", "chest", "breast", "heart",
            "abdomen", "abdominal", "pelvis", "pelvic", "prostate");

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
     * condition with no link here is never answered from the graph. A member asking about a
     * procedure is offered only the conditions linked to it, so every procedure needs one.
     */
    static final List<Indication> INDICATIONS = List.of(
            new Indication("C001", "P001"), // Lateral Meniscus Tear -> Arthroscopic Meniscectomy
            new Indication("C002", "P001"), // Medial Meniscus Tear -> Arthroscopic Meniscectomy
            new Indication("C001", "P002"), // Lateral Meniscus Tear -> Knee MRI Scan
            new Indication("C002", "P002"), // Medial Meniscus Tear -> Knee MRI Scan
            new Indication("C003", "P003"), // Rotator Cuff Tear -> Shoulder MRI Scan
            new Indication("C004", "P004"), // Lumbar Disc Herniation -> Lumbar Spine MRI Scan
            new Indication("C005", "P005"), // Epilepsy -> Brain MRI Scan
            new Indication("C006", "P006"), // Hip Avascular Necrosis -> Hip MRI Scan
            new Indication("C007", "P007")); // Cervical Disc Herniation -> Cervical Spine MRI Scan

    /** Run after the conditions and procedures exist. */
    public static final List<String> RELATIONSHIP_STATEMENTS =
            INDICATIONS.stream().map(Indication::createStatement).toList();

    /** A coverage rule in one plan version, and the procedure ({@code fhir_id}) it applies to. */
    record Rule(String procedureId, Map<String, Object> properties) {}

    /**
     * The seeded plan the handbook PDF describes: the handbook's chunks are tagged with it and name
     * it in place of the PDF's own plan name (the HANDBOOK_PLAN_ID default), so graph and handbook
     * answers name the same plan.
     */
    public static final String PPO_GOLD = "PPO-Gold";

    /**
     * Each seeded plan's name, as answers show it; the id (in members' tokens) is what lookups match.
     * Seeded on the plan node (planName), returned by {@link #COVERAGE_QUERY} (plan_name), and written
     * into the handbook's chunks in place of the PDF's plan name and as their plan_name metadata.
     */
    static final Map<String, String> PLAN_NAMES = Map.of(PPO_GOLD, "PPO Gold");

    /**
     * Each seeded plan's type (PPO, EPO, HMO...). Seeded on the plan node (planType) and returned by
     * {@link #COVERAGE_QUERY} (plan_type); the handbook's chunks state it in place of the PDF's own
     * type. A plan with no entry has no type in the graph and keeps the PDF's in the handbook.
     */
    static final Map<String, String> PLAN_TYPES = Map.of(PPO_GOLD, "PPO");

    static final List<String> MRI_PROCEDURE_IDS = List.of("P002", "P003", "P004", "P005", "P006", "P007");

    /** The plan's one MRI benefit, as a rule for each MRI: plans price MRIs alike at every body site. */
    private static List<Rule> mriRules(Map<String, Object> terms) {
        Map<String, Object> properties = new LinkedHashMap<>(terms);
        properties.put("service", "MRI");
        return MRI_PROCEDURE_IDS.stream().map(id -> new Rule(id, Map.copyOf(properties))).toList();
    }

    /**
     * Each health plan's rules, by the plan year they apply to. For a new plan year, add its
     * entry and re-run seed-graph; until then the plan has no version that year, the graph finds
     * nothing and answers fall back to the handbook. Earlier entries never change. A plan year runs
     * from 1 January to 31 December.
     *
     * <p>2026 matches the handbook PDF (2026 coverage period): MRIs at 45% coinsurance, no limitation
     * listed (so no prior authorization), deductible does not apply.
     */
    static final Map<String, SortedMap<Year, List<Rule>>> PLANS = Map.of(
            PPO_GOLD, new TreeMap<>(Map.of(
                    Year.of(2025), mriRules(Map.of("copay", 150, "priorAuth", false)),
                    Year.of(2026), mriRules(Map.of(
                            "coinsurance", 0.45, "priorAuth", false, "deductibleApplies", false)),
                    Year.of(2027), mriRules(Map.of(
                            "coinsurance", 0.45, "priorAuth", false, "deductibleApplies", false)))));

    /**
     * Writes one plan ({@code $plan_id}, its {@code $plan_name} and {@code $plan_type}) with a version per entry of {@code $versions}, as built by
     * {@link #planVersions}, and the rules of each version. Run after the procedures exist: a rule
     * whose procedure is missing would be dropped, so {@code OntologySeederTest} checks they match.
     */
    public static final String PLAN_STATEMENT = """
            CREATE (plan:HealthPlan {planId: $plan_id, planName: $plan_name, planType: $plan_type})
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
     * or one of its aliases (generic ones too) as whole words, also in the plural ("MRIs", "meniscal tears"), ignoring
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
            node.genericAliases().forEach(alias -> addSpans(spans, wholeWords(alias), lower));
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

    private static boolean namesSiteOf(ClinicalNode node, String text) {
        String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        return node.bodySites().stream().anyMatch(site -> wholeWords(site).matcher(lower).find());
    }

    /**
     * {@code nodes} without those at body sites other than the ones {@code text} names: "a herniated
     * disc in my neck" leaves the cervical one. All of them when it names none of their sites.
     */
    static List<ClinicalNode> atNamedSite(String text, List<ClinicalNode> nodes) {
        List<ClinicalNode> here = nodes.stream().filter(node -> namesSiteOf(node, text)).toList();
        return here.isEmpty()
                ? nodes
                : nodes.stream().filter(node -> here.contains(node) || node.bodySites().isEmpty()).toList();
    }

    /** The {@code mentioned} conditions {@code text} is about, narrowed by the body site it names. */
    static List<ClinicalNode> conditionsMeant(String text, List<ClinicalNode> mentioned) {
        return atNamedSite(text, ofKind(ClinicalKind.CONDITION, mentioned));
    }

    /**
     * The {@code mentioned} procedures {@code text} is about. "MRI" mentions every MRI, so those are
     * narrowed to the ones at a body site it names ("an MRI of my lower back"), otherwise to the ones
     * indicated by a condition it names ("an MRI for a rotator cuff tear"); "an MRI" alone leaves
     * them all.
     */
    static List<ClinicalNode> proceduresMeant(String text, List<ClinicalNode> mentioned) {
        List<ClinicalNode> procedures = ofKind(ClinicalKind.PROCEDURE, mentioned);
        if (procedures.stream().anyMatch(procedure -> namesSiteOf(procedure, text))) {
            return atNamedSite(text, procedures);
        }
        return proceduresIndicated(procedures, conditionsMeant(text, mentioned));
    }

    /** The {@code procedures} any of {@code conditions} is a reason for; all of them when none is. */
    static List<ClinicalNode> proceduresIndicated(List<ClinicalNode> procedures, List<ClinicalNode> conditions) {
        List<ClinicalNode> indicated = procedures.stream()
                .filter(procedure -> conditions.stream().anyMatch(condition -> indicates(condition, procedure)))
                .toList();
        return indicated.isEmpty() ? procedures : indicated;
    }

    static boolean indicates(ClinicalNode condition, ClinicalNode procedure) {
        return INDICATIONS.contains(new Indication(condition.fhirId(), procedure.fhirId()));
    }

    /**
     * The body site {@code text} names that none of the {@code mentioned} procedures concerns, when it
     * names a procedure but no condition and none of those procedures' own sites; "" otherwise. "an
     * MRI" and "a knee MRI" name none; "an ankle MRI" names "ankle".
     */
    static String otherBodySite(String text, List<ClinicalNode> mentioned) {
        List<ClinicalNode> procedures = ofKind(ClinicalKind.PROCEDURE, mentioned);
        if (procedures.isEmpty()
                || !ofKind(ClinicalKind.CONDITION, mentioned).isEmpty()
                || procedures.stream().anyMatch(procedure -> namesSiteOf(procedure, text))) {
            return "";
        }
        String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        return OTHER_BODY_SITES.stream().filter(site -> wholeWords(site).matcher(lower).find()).findFirst().orElse("");
    }

    static List<ClinicalNode> ofKind(ClinicalKind kind, List<ClinicalNode> nodes) {
        return nodes.stream().filter(node -> node.kind() == kind).toList();
    }

    /**
     * The name of seeded plan {@code planId} (ignoring case), from {@link #PLAN_NAMES}; the id itself
     * for a plan without one.
     */
    public static String planName(String planId) {
        return seededPlanId(planId).map(PLAN_NAMES::get).orElse(planId);
    }

    /** The type of seeded plan {@code planId} (ignoring case), from {@link #PLAN_TYPES}, if it has one. */
    public static Optional<String> planType(String planId) {
        return seededPlanId(planId).map(PLAN_TYPES::get);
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
