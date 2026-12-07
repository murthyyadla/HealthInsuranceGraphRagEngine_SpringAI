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
    void routingPathLabelsAreThePublicContract() {
        assertThat(RoutingPath.GRAPH.label()).isEqualTo("Graph Ontology Path (Neo4j)");
        assertThat(RoutingPath.HANDBOOK.label()).isEqualTo("Vector Fallback Path (ChromaDB)");
    }
}
