package com.myhealthinsure.domain.model;

/** Which source the answer was built from. The labels are part of the public API. */
public enum RoutingPath {
    GRAPH("Graph Ontology Path (Neo4j)"),
    HANDBOOK("Vector Fallback Path (ChromaDB)");

    private final String label;

    RoutingPath(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
