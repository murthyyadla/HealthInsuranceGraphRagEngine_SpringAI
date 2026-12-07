package com.myhealthinsure.adapter.vectorstore;

import com.myhealthinsure.domain.error.HandbookUnavailableException;
import com.myhealthinsure.domain.port.HandbookRetriever;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handbook retrieval over the vector index built by the {@code ingest-handbook} command. */
public final class VectorStoreHandbookRetriever implements HandbookRetriever {

    private static final Logger log = LoggerFactory.getLogger(VectorStoreHandbookRetriever.class);

    private final Supplier<Optional<VectorStore>> index;
    private final int topK;

    /** @param index the handbook store, or empty while no index has been built */
    public VectorStoreHandbookRetriever(Supplier<Optional<VectorStore>> index, int topK) {
        this.index = index;
        this.topK = topK;
    }

    @Override
    public List<String> retrieve(String query) {
        long started = System.nanoTime();
        List<Document> docs;
        try {
            Optional<VectorStore> store = index.get();
            if (store.isEmpty()) {
                return List.of();
            }
            docs = store.get().similaritySearch(SearchRequest.builder().query(query).topK(topK).build());
        } catch (RuntimeException e) {
            // The vector store and the embeddings client fail with many unrelated types; each means
            // "the handbook can't be read", which is the only thing the caller can act on.
            throw new HandbookUnavailableException(
                    e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        }
        List<String> passages = docs == null
                ? List.of()
                : docs.stream().map(Document::getText).filter(Objects::nonNull).toList();
        log.atInfo()
                .addKeyValue("chunks", passages.size())
                .addKeyValue("duration_ms", (System.nanoTime() - started) / 1_000_000)
                .log("Handbook retrieval completed");
        return passages;
    }
}
