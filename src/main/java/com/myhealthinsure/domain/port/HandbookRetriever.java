package com.myhealthinsure.domain.port;

import java.util.List;

public interface HandbookRetriever {

    /**
     * Return handbook passages of health plan {@code planId} (ignoring case) relevant to
     * {@code query}; empty when there is no index or no handbook for that plan.
     *
     * @throws com.myhealthinsure.domain.error.HandbookUnavailableException on read faults
     */
    List<String> retrieve(String planId, String query);
}
