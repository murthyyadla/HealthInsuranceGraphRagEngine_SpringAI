package com.myhealthinsure.adapter.vectorstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

class HandbookMetadataTest {

    static Map<String, Object> tagged(String text) {
        return HandbookMetadata.tag(List.of(new Document(text, Map.of("page_number", 3))), "ppo-gold")
                .get(0)
                .getMetadata();
    }

    @Test
    void everyChunkCarriesTheSeededPlanIdAndKeepsItsOwnMetadata() {
        Map<String, Object> metadata = tagged("Annual deductible: $500");

        assertThat(metadata)
                .containsEntry("plan_id", "PPO-Gold")
                .containsEntry("plan_name", "PPO Gold")
                .containsEntry("plan_type", "PPO")
                .containsEntry("plan_key", "ppo-gold")
                .containsEntry("page_number", 3)
                .doesNotContainKeys("condition_ids", "icd10_codes", "procedure_ids", "cpt_codes");
    }

    @Test
    void aChunkMentioningAProcedureByAliasCarriesItsIdAndCptCode() {
        assertThat(tagged("Diagnostic imaging (MRI): 20% coinsurance after deductible"))
                .containsEntry("procedure_ids", "P002,P003,P004,P005,P006,P007")
                .containsEntry("cpt_codes", "73721,73221,72148,70551,73721,72141")
                .doesNotContainKey("condition_ids");
    }

    @Test
    void aChunkMentioningConditionsByNameOrAliasCarriesEveryMatchInOntologyOrder() {
        assertThat(tagged("Medial meniscus tear or any meniscal tear; knee arthroscopy needs approval"))
                .containsEntry("condition_ids", "C001,C002")
                .containsEntry("icd10_codes", "M23.26,M23.23")
                .containsEntry("procedure_ids", "P001")
                .containsEntry("cpt_codes", "29881");
    }

    @Test
    void aliasesMatchInThePlural() {
        // Regression: the handbook PDF says "MRIs", which the alias "mri" didn't match as a whole
        // word, so no chunk was tagged with the procedure.
        assertThat(tagged("Imaging (CT/PET scans, MRIs) deductible does not apply"))
                .containsEntry("procedure_ids", "P002,P003,P004,P005,P006,P007")
                .containsEntry("cpt_codes", "73721,73221,72148,70551,73721,72141");
        assertThat(tagged("Meniscal tears are covered"))
                .containsEntry("condition_ids", "C001,C002")
                .containsEntry("icd10_codes", "M23.26,M23.23");
    }

    @Test
    void aliasesMatchOnlyAsWholeWords() {
        assertThat(tagged("Chemrich supplements are not covered")).doesNotContainKey("procedure_ids");
    }

    @Test
    void aPlanTheGraphDoesNotSeedIsRejected() {
        assertThatThrownBy(() -> HandbookMetadata.tag(List.of(new Document("x")), "HMO-Silver"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HMO-Silver")
                .hasMessageContaining("PPO-Gold");
    }
}
