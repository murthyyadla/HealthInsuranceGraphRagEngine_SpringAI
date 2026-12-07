package com.myhealthinsure.domain.port;

import java.util.List;

public interface HandbookRetriever {

    /**
     * Return relevant handbook passages (empty when there is no index).
     *
     * @throws com.myhealthinsure.domain.error.HandbookUnavailableException on read faults
     */
    List<String> retrieve(String query);
}
