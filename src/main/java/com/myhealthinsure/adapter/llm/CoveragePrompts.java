package com.myhealthinsure.adapter.llm;

import com.myhealthinsure.adapter.neo4j.Ontology;

/**
 * Prompt text for each LLM step. Each is sent as a ready-made message, never as a template.
 *
 * <p>There is no prompt for writing Cypher: the graph is searched only with the fixed {@code
 * Ontology.COVERAGE_QUERY}, and the model's extracted terms reach it only as a parameter.
 */
final class CoveragePrompts {

    /** Change when a prompt changes, so audited answers say which prompts wrote them. */
    public static final String VERSION = "2026-12-09.2";

    static final String EXTRACTION_SYSTEM =
            "Analyze user queries and extract clinical terms, mapping them to standard SBC categories. "
                    + "Also list every plan year the user names as a four-digit year (for example "
                    + "2025 and 2026 when they compare those years); leave plan_years empty when "
                    + "they name none.";

    /**
     * Keeps a graph answer to records that match what was asked. Without it, a question about a
     * shoulder MRI could be answered from a knee MRI rule; with it, the model replies with the
     * marker and the flow falls back to the handbook. Records of several plan years come only
     * from a question that named those years, so a comparison is answered year by year.
     */
    static final String GRAPH_RECORD_SCOPE = "Use a record only if its condition and procedure match "
            + "the ones the user asked about. If no record matches, reply with exactly "
            + SpringAiCoverageLanguageModel.NO_APPLICABLE_RULE
            + " and nothing else. Each record has a plan_year: when the user asks about "
            + "particular years or compares them, answer for each year from that year's records, "
            + "and say so if a year they asked about has no record.";

    static final String GRAPH_ANSWER_SYSTEM = "You are a myHealthInsure Agent. Generate a definitive "
            + "answer using the following structured graph data records. "
            + GRAPH_RECORD_SCOPE;

    static final String GRAPH_ANSWER_USER = "User: %s\n\nGraph Payload:\n%s";

    /**
     * Names the insurer because the passages retrieved may hold only its web address
     * (www.cigna.com), which the model would otherwise take the name from.
     */
    static final String HANDBOOK_ANSWER_SYSTEM = "You are a myHealthInsure Agent. The structured "
            + "graph failed, so compile an answer using this backup unstructured handbook context. "
            + "The member's insurer is " + Ontology.INSURER_COMPANY_NAME + " "
            + "Web and email addresses in the context may carry another company's name: quote them "
            + "exactly when they help, but never take the insurer's name from them.";

    static final String HANDBOOK_ANSWER_USER = "User: %s\n\nVector Context:\n%s";

    private CoveragePrompts() {}
}
