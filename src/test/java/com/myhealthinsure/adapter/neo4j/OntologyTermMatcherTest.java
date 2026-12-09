package com.myhealthinsure.adapter.neo4j;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhealthinsure.domain.model.ClinicalTerms;
import java.util.List;
import org.junit.jupiter.api.Test;

class OntologyTermMatcherTest {

    final OntologyTermMatcher matcher = new OntologyTermMatcher();

    @Test
    void aProcedureNamedByAliasBecomesItsDisplayName() {
        ClinicalTerms terms = matcher.match("Do I need prior authorization for an MRI?");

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

        assertThat(matcher.conditionsCoded(List.of(" m23.22 ", "E11.9"))).containsExactly("Lateral Meniscus Tear");
        assertThat(matcher.conditionsCoded(List.of("E11.9"))).isEmpty();
        assertThat(matcher.knownConditions()).contains("Lateral Meniscus Tear", "Medial Meniscus Tear");
    }
}
