package com.myhealthinsure.adapter.vectorstore;

import java.time.Duration;
import org.springframework.ai.chroma.vectorstore.ChromaApi;
import org.springframework.ai.chroma.vectorstore.ChromaVectorStore;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Builds the Chroma client and handbook store with explicit HTTP timeouts. */
public final class ChromaStores {

    private ChromaStores() {}

    public static ChromaApi api(String baseUrl, Duration timeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        return ChromaApi.builder()
                .baseUrl(baseUrl)
                .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
                .build();
    }

    /** Open (and with {@code createIfMissing}, create) a collection. Contacts Chroma now. */
    public static ChromaVectorStore open(
            ChromaApi api,
            EmbeddingModel embeddings,
            String tenant,
            String database,
            String collectionName,
            boolean createIfMissing) {
        ChromaVectorStore store = ChromaVectorStore.builder(api, embeddings)
                .tenantName(tenant)
                .databaseName(database)
                .collectionName(collectionName)
                .initializeSchema(createIfMissing)
                .build();
        try {
            store.afterPropertiesSet();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Could not open Chroma collection " + collectionName, e);
        }
        return store;
    }
}
