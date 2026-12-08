package com.myhealthinsure.adapter.vectorstore;

import java.nio.file.Path;
import java.util.List;
import org.springframework.ai.chroma.vectorstore.ChromaApi;
import org.springframework.ai.chroma.vectorstore.ChromaVectorStore;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.core.io.FileSystemResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Builds the handbook (vector) index from a Summary of Benefits and Coverage PDF. */
public final class HandbookIndexer {

    private static final Logger log = LoggerFactory.getLogger(HandbookIndexer.class);

    private HandbookIndexer() {}

    /**
     * Destructively rebuild {@code collectionName} from the handbook of seeded plan {@code planId},
     * tagging each chunk with {@link HandbookMetadata}; return the number of chunks indexed.
     *
     * @throws IllegalArgumentException if {@code planId} is not seeded; the old index is kept
     */
    public static int rebuild(
            Path pdfPath,
            String planId,
            ChromaApi api,
            String tenant,
            String database,
            String collectionName,
            EmbeddingModel embeddings,
            int chunkSizeTokens) {
        log.atInfo().addKeyValue("pdf_path", pdfPath).log("Parsing handbook PDF");
        List<Document> pages = new PagePdfDocumentReader(new FileSystemResource(pdfPath)).get();
        List<Document> chunks = HandbookMetadata.tag(
                TokenTextSplitter.builder().withChunkSize(chunkSizeTokens).build().apply(pages),
                planId);

        if (api.getCollection(tenant, database, collectionName) != null) {
            log.atInfo().addKeyValue("collection", collectionName).log("Removing old handbook index");
            api.deleteCollection(tenant, database, collectionName);
        }
        ChromaVectorStore store =
                ChromaStores.open(api, embeddings, tenant, database, collectionName, true);
        log.atInfo()
                .addKeyValue("chunks", chunks.size())
                .addKeyValue("plan_id", planId)
                .log("Embedding handbook chunks");
        store.add(chunks);
        return chunks.size();
    }
}
