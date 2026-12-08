package com.myhealthinsure.domain.port;

import java.util.List;
import java.util.Map;

/** Read-only access to the coverage graph. */
public interface GraphStore {

    /**
     * Find the coverage paths (condition, procedure, coverage rule) in health plan {@code planId}
     * whose condition or procedure name contains any of {@code terms}, ignoring case: in the plan
     * versions of {@code planYears} when it names any, otherwise in the version in effect today.
     * Each record is column name to value, oldest plan year first.
     *
     * @throws com.myhealthinsure.domain.error.GraphUnavailableException when the graph can't answer
     */
    List<Map<String, Object>> findCoverage(String planId, List<String> terms, List<Integer> planYears);

    /** The query {@link #findCoverage} runs, as shown to API callers. */
    String coverageQuery();
}
