package com.myhealthinsure.domain.port;

import java.util.List;
import java.util.Map;

/** Read-only access to the coverage graph. */
public interface GraphStore {

    /**
     * Find the coverage paths (condition, procedure, coverage rule) whose condition or procedure
     * name contains any of {@code terms}, ignoring case. Each record is column name to value.
     *
     * @throws com.myhealthinsure.domain.error.GraphUnavailableException when the graph can't answer
     */
    List<Map<String, Object>> findCoverage(List<String> terms);

    /** The query {@link #findCoverage} runs, as shown to API callers. */
    String coverageQuery();
}
