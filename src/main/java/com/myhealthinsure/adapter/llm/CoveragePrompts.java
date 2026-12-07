package com.myhealthinsure.adapter.llm;

/**
 * Prompt text for each LLM step. Each is sent as a ready-made message, never as a template.
 *
 * <p>There is no prompt for writing Cypher: the graph is searched only with the fixed {@code
 * Ontology.COVERAGE_QUERY}, and the model's extracted terms reach it only as a parameter.
 */
final class CoveragePrompts {

    static final String EXTRACTION_SYSTEM =
            "Analyze user queries and extract clinical terms, mapping them to standard SBC categories.";

    /**
     * Keeps a graph answer to records that match what was asked. Without it, a question about a
     * shoulder MRI could be answered from a knee MRI rule; with it, the model replies with the
     * marker and the flow falls back to the handbook.
     */
    static final String GRAPH_RECORD_SCOPE = "Use a record only if its condition and procedure match "
            + "the ones the user asked about. If no record matches, reply with exactly "
            + SpringAiCoverageLanguageModel.NO_APPLICABLE_RULE
            + " and nothing else.";

    static final String GRAPH_ANSWER_SYSTEM = "You are a myHealthInsure Agent. Generate a definitive "
            + "answer using the following structured graph data records. "
            + GRAPH_RECORD_SCOPE;

    static final String GRAPH_ANSWER_USER = "User: %s\n\nGraph Payload:\n%s";

    static final String HANDBOOK_ANSWER_SYSTEM = "You are a myHealthInsure Agent. The structured "
            + "graph failed, so compile an answer using this backup unstructured handbook context.";

    static final String HANDBOOK_ANSWER_USER = "User: %s\n\nVector Context:\n%s";

    private CoveragePrompts() {}
}
