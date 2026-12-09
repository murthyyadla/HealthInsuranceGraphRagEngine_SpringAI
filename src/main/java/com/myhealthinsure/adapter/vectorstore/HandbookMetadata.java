package com.myhealthinsure.adapter.vectorstore;

import com.myhealthinsure.adapter.neo4j.Ontology;
import com.myhealthinsure.adapter.neo4j.Ontology.ClinicalKind;
import com.myhealthinsure.adapter.neo4j.Ontology.ClinicalNode;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.ai.document.Document;

/**
 * Tags handbook chunks with the coverage graph's metadata, taken from {@link Ontology}: the health
 * plan the handbook belongs to, and the conditions and procedures each chunk mentions, by
 * {@link Ontology#mentionedIn}.
 *
 * <p>Chroma metadata values are scalars, so several ids or codes are joined with commas.
 */
public final class HandbookMetadata {

    /** The plan's id as seeded in Neo4j ({@code HealthPlan.planId}). */
    public static final String PLAN_ID = "plan_id";
    /** The plan's name as answers show it ({@code HealthPlan.planName}). */
    public static final String PLAN_NAME = "plan_name";
    /**
     * The plan's type ({@code HealthPlan.planType}); left out for a plan without one, since Chroma
     * refuses empty metadata values.
     */
    public static final String PLAN_TYPE = "plan_type";
    /** {@link #PLAN_ID} in lowercase: retrieval filters on it, since plan ids match ignoring case. */
    public static final String PLAN_KEY = "plan_key";
    public static final String CONDITION_IDS = "condition_ids";
    public static final String ICD10_CODES = "icd10_codes";
    public static final String PROCEDURE_IDS = "procedure_ids";
    public static final String CPT_CODES = "cpt_codes";

    private HandbookMetadata() {}

    /** The {@link #PLAN_KEY} value for {@code planId}. */
    public static String planKey(String planId) {
        return planId.toLowerCase(Locale.ROOT);
    }

    /**
     * Copies of {@code chunks}, each tagged with seeded plan {@code planId} and the clinical nodes
     * it mentions. Existing metadata (page number, file name) is kept.
     *
     * @throws IllegalArgumentException if {@code planId} is not a plan the ontology seeds
     */
    public static List<Document> tag(List<Document> chunks, String planId) {
        String plan = Ontology.seededPlanId(planId).orElseThrow(() -> new IllegalArgumentException(
                "Handbook plan '" + planId + "' is not seeded in the graph; seeded plans: "
                        + Ontology.planIds()));
        return chunks.stream()
                .map(chunk -> chunk.mutate().metadata(metadata(chunk, plan)).build())
                .toList();
    }

    static Map<String, Object> metadata(Document chunk, String planId) {
        Map<String, Object> metadata = new HashMap<>(chunk.getMetadata());
        metadata.put(PLAN_ID, planId);
        metadata.put(PLAN_NAME, Ontology.planName(planId));
        Ontology.planType(planId).ifPresent(type -> metadata.put(PLAN_TYPE, type));
        metadata.put(PLAN_KEY, planKey(planId));
        List<ClinicalNode> mentioned = Ontology.mentionedIn(chunk.getText());
        putJoined(metadata, CONDITION_IDS, ICD10_CODES, mentioned, ClinicalKind.CONDITION);
        putJoined(metadata, PROCEDURE_IDS, CPT_CODES, mentioned, ClinicalKind.PROCEDURE);
        return metadata;
    }

    private static void putJoined(Map<String, Object> metadata, String idKey, String codeKey,
            List<ClinicalNode> mentioned, ClinicalKind kind) {
        List<ClinicalNode> ofKind = mentioned.stream().filter(n -> n.kind() == kind).toList();
        if (ofKind.isEmpty()) {
            return;
        }
        metadata.put(idKey, String.join(",", ofKind.stream().map(ClinicalNode::fhirId).toList()));
        metadata.put(codeKey, String.join(",", ofKind.stream().map(ClinicalNode::code).toList()));
    }
}
