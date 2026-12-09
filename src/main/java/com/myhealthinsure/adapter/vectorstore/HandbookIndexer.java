package com.myhealthinsure.adapter.vectorstore;

import com.myhealthinsure.adapter.neo4j.Ontology;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.ai.chroma.vectorstore.ChromaApi;
import org.springframework.ai.chroma.vectorstore.ChromaVectorStore;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Builds the handbook (vector) index from a Summary of Benefits and Coverage PDF. */
public final class HandbookIndexer {

    private static final Logger log = LoggerFactory.getLogger(HandbookIndexer.class);

    /**
     * The plan's name in the handbook PDF (Cigna's Summary of Benefits and Coverage), also when the PDF
     * wraps it over lines. Chunks name the plan they are tagged with instead ({@link #namedForPlan}),
     * so handbook answers name the same plan as graph answers.
     */
    private static final Pattern SOURCE_PLAN_NAME =
            Pattern.compile("Connect\\s+Silver\\s+3250/4900(?:\\s+Indiv\\s+Medical/Rx\\s+Deductible)?");

    /**
     * The insurer's brand wherever the handbook PDF names it. Its web and email addresses
     * (www.cigna.com, @CignaHealthcare.com) don't match, so they still work.
     */
    private static final Pattern SOURCE_INSURER_NAME = Pattern.compile("\\bCigna\\b");

    /** The plan type the handbook PDF states ("Plan Type: EPO"). */
    private static final Pattern SOURCE_PLAN_TYPE = Pattern.compile("(Plan\\s+Type:\\s*)EPO\\b");

    private HandbookIndexer() {}

    /**
     * {@code pages} giving the name of plan {@code planId} ({@link Ontology#planName}) in place of the
     * PDF's, its type ({@link Ontology#planType}) in place of the PDF's when it has one, and
     * {@link Ontology#INSURER_NAME} in place of the insurer's. Done before splitting, so a chunk
     * boundary can't cut any of them in two.
     */
    static List<Document> namedForPlan(List<Document> pages, String planId) {
        return pages.stream().map(page -> namedForPlan(page, planId)).toList();
    }

    private static Document namedForPlan(Document page, String planId) {
        if (page.getText() == null) {
            return page;
        }
        String text = SOURCE_PLAN_NAME
                .matcher(page.getText())
                .replaceAll(Matcher.quoteReplacement(Ontology.planName(planId)));
        text = SOURCE_INSURER_NAME.matcher(text).replaceAll(Ontology.INSURER_NAME);
        Optional<String> planType = Ontology.planType(planId);
        if (planType.isPresent()) {
            text = SOURCE_PLAN_TYPE.matcher(text).replaceAll("$1" + Matcher.quoteReplacement(planType.get()));
        }
        return text.equals(page.getText()) ? page : page.mutate().text(text).build();
    }

    /**
     * One document per page, with its page number and file name. Plain text, not Spring AI's
     * PagePdfDocumentReader: that keeps the page's layout by padding with spaces, which filled the
     * chunks and parted a table row's label from its price.
     */
    static List<Document> readPages(Path pdfPath) {
        try (PDDocument pdf = Loader.loadPDF(pdfPath.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            List<Document> pages = new ArrayList<>();
            for (int number = 1; number <= pdf.getNumberOfPages(); number++) {
                stripper.setStartPage(number);
                stripper.setEndPage(number);
                pages.add(new Document(
                        stripper.getText(pdf),
                        Map.of("page_number", number, "file_name", pdfPath.getFileName().toString())));
            }
            return pages;
        } catch (IOException e) {
            throw new UncheckedIOException("Handbook PDF could not be read: " + pdfPath, e);
        }
    }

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
        List<Document> pages = readPages(pdfPath);
        List<Document> chunks = HandbookMetadata.tag(
                TokenTextSplitter.builder().withChunkSize(chunkSizeTokens).build().apply(namedForPlan(pages, planId)),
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
