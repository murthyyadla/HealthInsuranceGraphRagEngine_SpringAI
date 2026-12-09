package com.myhealthinsure.adapter.neo4j;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.domain.model.ClinicalTerms;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class OntologyTermMatcherTest {

    final OntologyTermMatcher matcher = new OntologyTermMatcher();

    @Test
    void aProcedureNamedByAliasBecomesItsDisplayName() {
        ClinicalTerms terms = matcher.match("Do I need prior authorization for a knee MRI?");

        assertThat(terms.symptoms()).isEmpty();
        assertThat(terms.benefits()).containsExactly("Knee MRI Scan");
        assertThat(terms.planYears()).isEmpty();
    }

    @Test
    void aComparisonGetsItsConditionsProcedureAndPlanYears() {
        ClinicalTerms terms = matcher.match("compare plan details for torn meniscus MRI in 2026 and 2025.");

        assertThat(terms.symptoms()).containsExactly("Lateral Meniscus Tear", "Medial Meniscus Tear");
        assertThat(terms.benefits()).containsExactly("Knee MRI Scan");
        assertThat(terms.planYears()).containsExactly(2025, 2026);
    }

    @Test
    void aSpecificConditionIsNotAlsoMatchedByTheAliasItsNameContains() {
        // Regression: "meniscus tear" is an alias of both tears, so "medial meniscus tear" also
        // matched the lateral tear, and its coverage rule was quoted for a medial tear.
        assertThat(matcher.match("MRI for a medial meniscus tear in 2027").symptoms())
                .containsExactly("Medial Meniscus Tear");
        assertThat(matcher.match("is it for my Lateral Meniscus Tear?").symptoms())
                .containsExactly("Lateral Meniscus Tear");
        assertThat(matcher.match("medial meniscus").symptoms()).containsExactly("Medial Meniscus Tear");
    }

    @Test
    void aGenericMentionElsewhereStillMatchesBoth() {
        assertThat(matcher.match("a medial meniscus tear, or is any meniscal tear covered?").symptoms())
                .containsExactly("Lateral Meniscus Tear", "Medial Meniscus Tear");
    }

    @Test
    void pluralsAndCaseStillMatch() {
        assertThat(matcher.match("ARE MRIs COVERED FOR MENISCAL TEARS?").all())
                .containsExactly("Lateral Meniscus Tear", "Medial Meniscus Tear", "Knee MRI Scan");
    }

    @Test
    void aQuestionNamingNothingTheGraphKnowsMatchesNothing() {
        assertThat(matcher.match("Is a CT scan covered in 2026?").isEmpty()).isTrue();
        assertThat(matcher.match("Is primary care covered?").isEmpty()).isTrue();
        assertThat(matcher.match(null).isEmpty()).isTrue();
    }

    @Test
    void codesAndAmountsAreNotPlanYears() {
        assertThat(OntologyTermMatcher.years("CPT 73721 MRI, $2025 or 2,025 dollars")).isEmpty();
        assertThat(OntologyTermMatcher.years("MRI in 2025, and 2026")).containsExactly(2025, 2026);
    }

    @Test
    void conditionsAreFoundByTheirIcd10CodeIgnoringCaseAndSpaces() {
        var matcher = new OntologyTermMatcher();

        assertThat(matcher.conditionsCoded(List.of(" m23.26 ", "E11.9"), ALL_MRIS))
                .containsExactly("Lateral Meniscus Tear");
        assertThat(matcher.conditionsCoded(List.of("E11.9"), ALL_MRIS)).isEmpty();
    }

    static final List<String> ALL_MRIS = List.of("Knee MRI Scan", "Shoulder MRI Scan", "Lumbar Spine MRI Scan",
            "Brain MRI Scan", "Hip MRI Scan", "Cervical Spine MRI Scan");

    @Test
    void theLateralTearHasALateralMeniscusCode() {
        // Regression: it was seeded with ICD-10-CM M23.22, the posterior horn of the medial meniscus.
        assertThat(matcher.conditionsCoded(List.of("M23.22"), ALL_MRIS)).doesNotContain("Lateral Meniscus Tear");
    }

    @Test
    void onlyConditionsThatIndicateTheProcedureAreOffered() {
        assertThat(matcher.conditionsCoded(List.of("M23.26", "G40.909"), List.of("Knee MRI Scan")))
                .containsExactly("Lateral Meniscus Tear");
        assertThat(matcher.knownConditions(List.of("Knee MRI Scan")))
                .containsExactly("Lateral Meniscus Tear", "Medial Meniscus Tear");
        assertThat(matcher.knownConditions(List.of("Brain MRI Scan"))).containsExactly("Epilepsy");
        assertThat(matcher.knownConditions(ALL_MRIS)).hasSize(7);
    }

    @Test
    void aConditionPicksTheProceduresItIndicatesAndKeepsThemAllWhenNone() {
        assertThat(matcher.proceduresFor(List.of("Rotator Cuff Tear"), ALL_MRIS)).containsExactly("Shoulder MRI Scan");
        assertThat(matcher.proceduresFor(List.of("Epilepsy"), List.of("Knee MRI Scan"))).containsExactly("Knee MRI Scan");
    }

    @Test
    void aProcedureAtABodySiteTheGraphHasNoRulesForMatchesNoTerms() {
        for (String question : List.of("Is an ankle MRI covered?", "How much will I pay for an MRI of my wrist?",
                "Do I need prior authorization for a chest MRI in 2027?")) {
            ClinicalTerms terms = matcher.match(question);
            assertThat(terms.isEmpty()).as(question).isTrue();
            assertThat(terms.otherBodySite()).as(question).isNotEmpty();
        }
        assertThat(matcher.match("Do I need prior authorization for a chest MRI in 2027?").planYears())
                .containsExactly(2027);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Is a knee MRI covered?|Knee MRI Scan",
        "Is an MRI of my knee or ankle covered?|Knee MRI Scan",
        "Is a shoulder MRI covered?|Shoulder MRI Scan",
        "How much will I pay for an MRI of my lower back?|Lumbar Spine MRI Scan",
        "Is a lumbar spine MRI covered?|Lumbar Spine MRI Scan",
        "Is a head MRI covered?|Brain MRI Scan",
        "Is a hip MRI covered?|Hip MRI Scan",
        "How much will I pay for an MRI of my neck?|Cervical Spine MRI Scan",
        "Is a cervical spine MRI covered?|Cervical Spine MRI Scan",
        "Is magnetic resonance imaging of the brain covered?|Brain MRI Scan",
        "Is an MRI of my knee or shoulder covered?|Knee MRI Scan,Shoulder MRI Scan",
        "Is an ankle MRI covered for a torn meniscus?|Knee MRI Scan"
    })
    void anMriIsTheOneAtTheBodySiteTheQuestionNames(String question, String procedures) {
        assertThat(matcher.match(question).benefits()).containsExactly(procedures.split(","));
        assertThat(matcher.match(question).otherBodySite()).isEmpty();
    }

    @Test
    void anMriAtNoNamedSiteAndForNoKnownConditionIsAnyOfThem() {
        assertThat(matcher.match("Is an MRI covered?").benefits()).isEqualTo(ALL_MRIS);
        assertThat(matcher.match("Is an MRI covered?").otherBodySite()).isEmpty();
        assertThat(matcher.match("Is an MRI for cervical cancer covered?").benefits()).isEqualTo(ALL_MRIS);
    }

    @ParameterizedTest
    @CsvSource({
        "a torn rotator cuff,Rotator Cuff Tear,Shoulder MRI Scan",
        "a herniated disc in my lower back,Lumbar Disc Herniation,Lumbar Spine MRI Scan",
        "a slipped cervical disc or disc herniation,Cervical Disc Herniation,Cervical Spine MRI Scan",
        "a herniated disc in my neck,Cervical Disc Herniation,Cervical Spine MRI Scan",
        "avascular necrosis,Hip Avascular Necrosis,Hip MRI Scan",
        "epilepsy,Epilepsy,Brain MRI Scan",
        "a medial meniscus tear,Medial Meniscus Tear,Knee MRI Scan"
    })
    void anMriAtNoNamedSiteIsTheOneItsConditionIndicates(String condition, String name, String procedure) {
        ClinicalTerms terms = matcher.match("Is an MRI covered for " + condition + "?");

        assertThat(terms.symptoms()).containsExactly(name);
        assertThat(terms.benefits()).containsExactly(procedure);
    }

    @Test
    void aHerniatedDiscAtNoNamedSiteIsEitherOne() {
        ClinicalTerms terms = matcher.match("Is an MRI covered for a herniated disc?");

        assertThat(terms.symptoms()).containsExactly("Lumbar Disc Herniation", "Cervical Disc Herniation");
        assertThat(terms.benefits()).containsExactly("Lumbar Spine MRI Scan", "Cervical Spine MRI Scan");
    }

    @Test
    void aBodySiteWithoutAProcedureIsNotFlagged() {
        assertThat(matcher.match("Is physical therapy for my shoulder covered?")).isEqualTo(ClinicalTerms.none());
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026,2027", "2026, 2027", "2026/2027", "2026-2027", "2026 and 2027"})
    void everyYearOfAListIsReadWithOrWithoutSpaces(String listed) {
        // Regression: "2026,2027" was taken for one number with a thousands comma, so neither year was looked up.
        assertThat(matcher.match("compare plan benefits for Lateral Meniscus Tear in years " + listed).planYears())
                .containsExactly(2026, 2027);
        assertThat(OntologyTermMatcher.years("2025,2026,2027")).containsExactly(2025, 2026, 2027);
    }
}
