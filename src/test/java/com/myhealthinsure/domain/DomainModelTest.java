package com.myhealthinsure.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.myhealthinsure.domain.error.AuthenticationException;
import com.myhealthinsure.domain.error.EmptyQuestionException;
import com.myhealthinsure.domain.model.AuthContext;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.model.CoverageQuestion;
import com.myhealthinsure.domain.model.RoutingPath;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DomainModelTest {

    @Test
    void emptyQuestionIsRejected() {
        assertThatThrownBy(() -> new CoverageQuestion("")).isInstanceOf(EmptyQuestionException.class);
        assertThatThrownBy(() -> new CoverageQuestion(null)).isInstanceOf(EmptyQuestionException.class);
    }

    @ParameterizedTest
    @CsvSource(value = {"'',PPO-GOLD", "M-1001,''", "'  ',PPO-GOLD", "NULL,PPO-GOLD"}, nullValues = "NULL")
    void authContextNeedsBothMemberAndPlan(String memberId, String planId) {
        assertThatThrownBy(() -> new AuthContext(memberId, planId))
                .isInstanceOf(AuthenticationException.class);
    }

    @Test
    void clinicalTermsListSymptomsBeforeBenefits() {
        assertThat(new ClinicalTerms(List.of("meniscus tear"), List.of("Imaging")).all())
                .containsExactly("meniscus tear", "Imaging");
    }

    @Test
    void clinicalTermsPlanYearsAreDistinctAndSortedAndDefaultToNone() {
        assertThat(new ClinicalTerms(List.of(), List.of(), List.of(2026, 2025, 2026)).planYears())
                .containsExactly(2025, 2026);
        assertThat(new ClinicalTerms(List.of("x"), List.of()).planYears()).isEmpty();
        assertThat(new ClinicalTerms(null, null, null).planYears()).isEmpty();
    }

    @Test
    void clinicalTermsKeepOnlyPlausiblePlanYearsAtMostFive() {
        assertThat(new ClinicalTerms(List.of(), List.of(), List.of(73721, 150, 2025)).planYears())
                .containsExactly(2025);
        assertThat(new ClinicalTerms(List.of(), List.of(),
                        List.of(2020, 2021, 2022, 2023, 2024, 2025, 2026)).planYears())
                .containsExactly(2020, 2021, 2022, 2023, 2024);
    }

    @Test
    void clinicalTermsWithOnlyPlanYearsAreEmpty() {
        assertThat(new ClinicalTerms(List.of(), List.of(), List.of(2025)).isEmpty()).isTrue();
        assertThat(new ClinicalTerms(List.of(), List.of("Imaging")).isEmpty()).isFalse();
    }

    @Test
    void routingPathLabelsAreThePublicContract() {
        assertThat(RoutingPath.GRAPH.label()).isEqualTo("Graph Ontology Path (Neo4j)");
        assertThat(RoutingPath.HANDBOOK.label()).isEqualTo("Vector Fallback Path (ChromaDB)");
    }
}
