package com.myhealthinsure.support;

import com.myhealthinsure.domain.port.HandbookRetriever;
import java.util.ArrayList;
import java.util.List;

public final class FakeRetriever implements HandbookRetriever {

    private final List<String> chunks;
    private final RuntimeException error;
    public final List<String> queries = new ArrayList<>();
    public final List<String> planIds = new ArrayList<>();

    private FakeRetriever(List<String> chunks, RuntimeException error) {
        this.chunks = chunks;
        this.error = error;
    }

    public static FakeRetriever returning(List<String> chunks) {
        return new FakeRetriever(chunks, null);
    }

    public static FakeRetriever failingWith(RuntimeException error) {
        return new FakeRetriever(List.of(), error);
    }

    @Override
    public List<String> retrieve(String planId, String query) {
        planIds.add(planId);
        queries.add(query);
        if (error != null) {
            throw error;
        }
        return chunks;
    }
}
