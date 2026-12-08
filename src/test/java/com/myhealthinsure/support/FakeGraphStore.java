package com.myhealthinsure.support;

import com.myhealthinsure.domain.port.GraphStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class FakeGraphStore implements GraphStore {

    public static final String QUERY = "FAKE COVERAGE QUERY";

    private final List<Map<String, Object>> records;
    private final RuntimeException error;
    /** The terms of every coverage lookup, in order. */
    public final List<List<String>> searches = new ArrayList<>();
    /** The plan id of every coverage lookup, in order. */
    public final List<String> planIds = new ArrayList<>();
    /** The plan years of every coverage lookup, in order. */
    public final List<List<Integer>> planYears = new ArrayList<>();

    private FakeGraphStore(List<Map<String, Object>> records, RuntimeException error) {
        this.records = records;
        this.error = error;
    }

    public static FakeGraphStore returning(List<Map<String, Object>> records) {
        return new FakeGraphStore(records, null);
    }

    public static FakeGraphStore failingWith(RuntimeException error) {
        return new FakeGraphStore(List.of(), error);
    }

    @Override
    public List<Map<String, Object>> findCoverage(String planId, List<String> terms, List<Integer> planYears) {
        planIds.add(planId);
        this.planYears.add(List.copyOf(planYears));
        searches.add(List.copyOf(terms));
        if (error != null) {
            throw error;
        }
        return records;
    }

    @Override
    public String coverageQuery() {
        return QUERY;
    }
}
