package com.myhealthinsure.adapter.vectorstore;

import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.ai.chroma.vectorstore.ChromaApi;
import org.springframework.ai.chroma.vectorstore.ChromaVectorStore;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Opens the handbook collection on first use rather than at startup, so the API starts even
 * when Chroma or the index isn't there yet. A missing collection means "no index": empty.
 */
public final class ChromaHandbookIndex implements Supplier<Optional<VectorStore>> {

    private static final Logger log = LoggerFactory.getLogger(ChromaHandbookIndex.class);

    private final ChromaApi api;
    private final EmbeddingModel embeddings;
    private final String tenant;
    private final String database;
    private final String collectionName;
    private volatile ChromaVectorStore store;

    public ChromaHandbookIndex(
            ChromaApi api,
            EmbeddingModel embeddings,
            String tenant,
            String database,
            String collectionName) {
        this.api = api;
        this.embeddings = embeddings;
        this.tenant = tenant;
        this.database = database;
        this.collectionName = collectionName;
    }

    @Override
    public Optional<VectorStore> get() {
        ChromaVectorStore opened = store;
        if (opened != null) {
            return Optional.of(opened);
        }
        synchronized (this) {
            if (store == null) {
                if (api.getCollection(tenant, database, collectionName) == null) {
                    log.atWarn().addKeyValue("collection", collectionName).log("Handbook index missing");
                    return Optional.empty();
                }
                store = ChromaStores.open(api, embeddings, tenant, database, collectionName, false);
            }
            return Optional.of(store);
        }
    }
}
