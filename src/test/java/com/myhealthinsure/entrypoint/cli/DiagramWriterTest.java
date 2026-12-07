package com.myhealthinsure.entrypoint.cli;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DiagramWriterTest {

    @Test
    void diagramShowsEveryNodeOfTheFlow() {
        String mermaid = DiagramWriter.mermaid();

        assertThat(mermaid).contains(
                "extract", "execute_neo4j",
                "vector_fallback", "synthesize_graph", "synthesize_vector");
        // The graph is searched with a fixed query; no LLM step writes Cypher.
        assertThat(mermaid).doesNotContain("generate_cypher");
        // Graph records that don't apply to the question fall back to the handbook.
        assertThat(mermaid).containsPattern("synthesize_graph\\S* -\\.->\\|not_applicable\\| vector_fallback");
    }
}
