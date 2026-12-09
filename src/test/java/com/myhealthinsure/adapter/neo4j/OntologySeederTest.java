package com.myhealthinsure.adapter.neo4j;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.LocalDate;
import java.time.Year;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Query;
import org.neo4j.driver.Result;
import org.neo4j.driver.Session;
import org.neo4j.driver.TransactionConfig;
import org.neo4j.driver.Value;

class OntologySeederTest {

    /** Every statement {@link OntologySeeder#seed} runs when seeding in {@code seededIn}. */
    static List<Query> seed(Year seededIn, List<Duration> timeouts) {
        Driver driver = mock(Driver.class);
        Session session = mock(Session.class);
        when(driver.session()).thenReturn(session);
        List<Query> statements = new ArrayList<>();
        when(session.run(any(Query.class), any(TransactionConfig.class))).thenAnswer(inv -> {
            statements.add(inv.getArgument(0));
            timeouts.add(inv.<TransactionConfig>getArgument(1).timeout());
            return mock(Result.class);
        });
        OntologySeeder.seed(driver, Duration.ofSeconds(7), seededIn);
        verify(session).close();
        return statements;
    }

    /** The {@code $versions} the plan statement writes for PPO-Gold when seeding in {@code seededIn}. */
    static List<Map<String, Object>> seededVersions(Year seededIn) {
        Query plan = seed(seededIn, new ArrayList<>()).stream()
                .filter(q -> q.text().equals(Ontology.PLAN_STATEMENT))
                .filter(q -> q.parameters().get("plan_id").asString().equals("PPO-Gold"))
                .findFirst()
                .orElseThrow();
        return plan.parameters().get("versions").asList(Value::asMap);
    }

    @Test
    void wipesThenConstrainsThenCreatesNodesRelationshipsAndPlansWithATimeout() {
        List<Duration> timeouts = new ArrayList<>();
        List<Query> statements = seed(Year.of(2026), timeouts);

        List<String> expected = new ArrayList<>();
        expected.add(Ontology.WIPE_STATEMENT);
        expected.add(Ontology.DROP_LEGACY_CONSTRAINT);
        expected.add(Ontology.PLAN_ID_CONSTRAINT);
        expected.addAll(Ontology.NODE_STATEMENTS);
        expected.addAll(Ontology.RELATIONSHIP_STATEMENTS);
        expected.add(Ontology.PLAN_STATEMENT);
        assertThat(statements).extracting(Query::text).isEqualTo(expected);
        assertThat(statements.get(statements.size() - 1).parameters().get("plan_id").asString())
                .isEqualTo("PPO-Gold");
        assertThat(timeouts).containsOnly(Duration.ofSeconds(7));
    }

    @Test
    void ppoGoldHasA2025A2026AndA2027VersionWithTheirOwnMriRule() {
        List<Map<String, Object>> versions = Ontology.planVersions("PPO-Gold");

        assertThat(versions).extracting(v -> v.get("planYear")).containsExactly(2025, 2026, 2027);
        for (Map<String, Object> version : versions) {
            int year = (int) version.get("planYear");
            assertThat(version.get("validFrom")).isEqualTo(LocalDate.of(year, 1, 1));
            assertThat(version.get("validTo")).isEqualTo(LocalDate.of(year, 12, 31));
        }
        assertThat(ruleOf(versions.get(0)))
                .isEqualTo(Map.of("service", "MRI", "copay", 150, "priorAuth", false));
        assertThat(ruleOf(versions.get(1)))
                .isEqualTo(Map.of("service", "MRI", "coinsurance", 0.45, "priorAuth", false, "deductibleApplies", false));
        assertThat(ruleOf(versions.get(2)))
                .isEqualTo(Map.of("service", "MRI", "coinsurance", 0.45, "priorAuth", false, "deductibleApplies", false));
    }

    @Test
    void aPlansLatestPlanYearIsItsLastVersion() {
        assertThat(Ontology.latestPlanYear("ppo-gold")).contains(Year.of(2027));
        assertThat(Ontology.latestPlanYear("HMO-Silver")).isEmpty();
        assertThat(new OntologyPlanCalendar().latestPlanYear("PPO-GOLD")).hasValue(2027);
        assertThat(new OntologyPlanCalendar().latestPlanYear("HMO-Silver")).isEmpty();
    }

    /** The version's one MRI benefit, the same for every MRI. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> ruleOf(Map<String, Object> version) {
        List<Map<String, Object>> rules = (List<Map<String, Object>>) version.get("rules");
        assertThat(rules).extracting(r -> r.get("procedure")).isEqualTo(Ontology.MRI_PROCEDURE_IDS);
        assertThat(rules).extracting(r -> r.get("properties")).containsOnly(rules.get(0).get("properties"));
        return (Map<String, Object>) rules.get(0).get("properties");
    }

    @Test
    void reseedingInALaterYearKeepsEveryPlanVersionUnchanged() {
        // Regression: terms were once keyed by years back from the seed date, so re-seeding in a
        // new year shifted every year's terms onto the next and filled the new year with copies.
        List<Map<String, Object>> in2026 = seededVersions(Year.of(2026));
        List<Map<String, Object>> in2027 = seededVersions(Year.of(2027));

        assertThat(in2027).isEqualTo(in2026);
        assertThat(in2027).extracting(v -> v.get("planYear")).containsExactly(2025L, 2026L, 2027L);
    }

    @Test
    void aPlanWithoutAVersionThisYearIsReportedRatherThanFilledIn() {
        assertThat(Ontology.plansWithoutVersion(Year.of(2027))).isEmpty();
        assertThat(Ontology.plansWithoutVersion(Year.of(2028))).containsExactly("PPO-Gold");
    }

    @Test
    void everyRuleAppliesToASeededProcedure() {
        // The plan statement MATCHes the procedure; a missing one would silently drop the rule.
        for (String planId : Ontology.planIds()) {
            for (Map<String, Object> version : Ontology.planVersions(planId)) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rules = (List<Map<String, Object>>) version.get("rules");
                assertThat(rules).extracting(r -> r.get("procedure")).allSatisfy(id -> {
                    assertThat(Ontology.PROCEDURE_IDS).contains((String) id);
                    assertThat(Ontology.NODE_STATEMENTS).anyMatch(s -> s.contains("fhir_id: '" + id + "'"));
                });
            }
        }
    }

    @Test
    void everySeededLabelAndRelationshipIsUsedByTheCoverageQuery() {
        List<String> all = new ArrayList<>(Ontology.NODE_STATEMENTS);
        all.addAll(Ontology.RELATIONSHIP_STATEMENTS);
        all.add(Ontology.PLAN_STATEMENT);
        for (String name : List.of("FHIR_Condition", "FHIR_Procedure", "HealthPlan", "PlanVersion",
                "CoverageRule", "INDICATES_PROCEDURE", "HAS_VERSION", "HAS_RULE", "APPLIES_TO")) {
            assertThat(all).anyMatch(s -> s.contains(name));
            assertThat(Ontology.COVERAGE_QUERY).contains(name);
        }
    }

    @Test
    void everyVersionPropertyIsWrittenByThePlanStatement() {
        for (String key : List.of("planYear", "validFrom", "validTo")) {
            assertThat(Ontology.PLAN_STATEMENT).contains(key + ": v." + key);
        }
    }

    @Test
    void onePlanNodePerPlanIdIsEnforcedAndTheOldRuleConstraintIsDropped() {
        assertThat(Ontology.PLAN_ID_CONSTRAINT).contains("IF NOT EXISTS").contains("plan.planId IS UNIQUE");
        assertThat(Ontology.DROP_LEGACY_CONSTRAINT).isEqualTo("DROP CONSTRAINT coverage_rule_version IF EXISTS");
    }

    @Test
    void everyConditionAndProcedureIsSeededWithAliases() {
        assertThat(Ontology.NODE_STATEMENTS)
                .filteredOn(s -> s.contains(":FHIR_Condition") || s.contains(":FHIR_Procedure"))
                .hasSize(14)
                .allSatisfy(s -> assertThat(s).contains("aliases: ['"));
        assertThat(Ontology.COVERAGE_QUERY).contains("aliases");
    }

    @Test
    void clinicalNodesRenderAsTheSeedStatements() {
        assertThat(Ontology.NODE_STATEMENTS).first().isEqualTo(
                "CREATE (:FHIR_Condition {fhir_id: 'C001', icd10_code: 'M23.26', "
                        + "display_name: 'Lateral Meniscus Tear', aliases: "
                        + "['meniscus tear', 'torn meniscus', 'meniscal tear', 'lateral meniscus']})");
        assertThat(Ontology.NODE_STATEMENTS).contains(
                "CREATE (:FHIR_Procedure {fhir_id: 'P002', cpt_code: '73721', "
                        + "display_name: 'Knee MRI Scan', aliases: "
                        + "['knee mri']})");
        assertThat(Ontology.PROCEDURE_IDS).containsExactly("P001", "P002", "P003", "P004", "P005", "P006", "P007");
    }

    @Test
    void clinicalValuesThatCouldBreakASeedStatementAreRejected() {
        assertThatThrownBy(() -> new Ontology.ClinicalNode(
                        Ontology.ClinicalKind.CONDITION, "C9", "X", "O'Brien Syndrome", List.of("obrien")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void seededPlanIdsMatchIgnoringCase() {
        assertThat(Ontology.seededPlanId("ppo-GOLD")).contains("PPO-Gold");
        assertThat(Ontology.seededPlanId("HMO-Silver")).isEmpty();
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

    @Test
    void aPlanIsSeededAndReturnedWithItsNameAndTypeBesideItsId() {
        Query plan = OntologySeeder.statements().get(OntologySeeder.statements().size() - 1);

        assertThat(plan.parameters().get("plan_name").asString()).isEqualTo("PPO Gold");
        assertThat(plan.parameters().get("plan_type").asString()).isEqualTo("PPO");
        assertThat(Ontology.PLAN_STATEMENT)
                .contains("{planId: $plan_id, planName: $plan_name, planType: $plan_type}");
        assertThat(Ontology.COVERAGE_QUERY)
                .contains("plan.planName AS plan_name").contains("plan.planType AS plan_type");
        assertThat(Ontology.planName("ppo-gold")).isEqualTo("PPO Gold");
        assertThat(Ontology.planName("HMO-Silver")).isEqualTo("HMO-Silver");
        assertThat(Ontology.planType("ppo-gold")).contains("PPO");
        assertThat(Ontology.planType("HMO-Silver")).isEmpty();
    }

    @Test
    void genericAliasesAreNotSeeded() {
        // COVERAGE_QUERY matches aliases inside a term: "mri" would make "Brain MRI Scan" find every MRI.
        for (Ontology.ClinicalNode node : Ontology.CLINICAL_NODES) {
            for (String generic : node.genericAliases()) {
                assertThat(node.createStatement()).doesNotContain("'" + generic + "'");
            }
        }
    }

    @Test
    void everyProcedureIsIndicatedByAConditionTheMemberCanBeOffered() {
        for (Ontology.ClinicalNode node : Ontology.ofKind(Ontology.ClinicalKind.PROCEDURE, Ontology.CLINICAL_NODES)) {
            assertThat(new OntologyTermMatcher().knownConditions(List.of(node.displayName())))
                    .as(node.displayName()).isNotEmpty();
        }
    }

    @Test
    void aSeededProceduresBodySiteIsNotListedAsOneWithoutRules() {
        for (Ontology.ClinicalNode node : Ontology.CLINICAL_NODES) {
            assertThat(node.bodySites()).doesNotContainAnyElementsOf(Ontology.OTHER_BODY_SITES);
        }
    }

    @Test
    void theQueryLimitFitsEveryRuleOfAQuestionAboutTheMostPlanYears() {
        String query = Ontology.COVERAGE_QUERY;
        int limit = Integer.parseInt(query.substring(query.lastIndexOf("LIMIT ") + 6).strip());
        long paths = Ontology.INDICATIONS.stream()
                .filter(i -> Ontology.MRI_PROCEDURE_IDS.contains(i.procedureId())).count();

        assertThat(paths * com.myhealthinsure.domain.model.ClinicalTerms.MAX_PLAN_YEARS).isLessThanOrEqualTo(limit);
    }
}
