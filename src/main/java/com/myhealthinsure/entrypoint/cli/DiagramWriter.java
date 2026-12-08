package com.myhealthinsure.entrypoint.cli;

import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.port.CoverageLanguageModel;
import com.myhealthinsure.domain.port.GraphStore;
import com.myhealthinsure.domain.port.HandbookRetriever;
import com.myhealthinsure.service.CoverageInquiryService;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.GraphRepresentation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes the coverage flow's topology as Mermaid text, or as a PNG. The PNG is rendered by the
 * mermaid.ink web service, so it needs network access.
 */
final class DiagramWriter {

    private static final Logger log = LoggerFactory.getLogger(DiagramWriter.class);
    private static final Duration RENDER_TIMEOUT = Duration.ofSeconds(30);

    private DiagramWriter() {}

    static String mermaid() {
        Unused unused = new Unused();
        return CoverageInquiryService.build(unused, unused, unused)
                .flow()
                .getGraph(GraphRepresentation.Type.MERMAID, "myHealthInsure coverage flow", false)
                .content();
    }

    static int write(boolean png, Path output) throws IOException {
        String diagram = mermaid();
        Path target;
        if (png) {
            target = output != null ? output : Path.of("myhealthinsure_langgraph_map.png");
            byte[] image = renderPng(diagram);
            if (image == null) {
                return 1;
            }
            Files.write(target, image);
        } else {
            target = output != null ? output : Path.of("myhealthinsure_architecture.txt");
            Files.writeString(target, diagram);
        }
        log.atInfo().addKeyValue("path", target.toAbsolutePath()).log("Saved pipeline diagram");
        return 0;
    }

    private static byte[] renderPng(String diagram) throws IOException {
        String encoded = Base64.getUrlEncoder()
                .encodeToString(diagram.getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://mermaid.ink/img/" + encoded + "?type=png"))
                .timeout(RENDER_TIMEOUT)
                .build();
        HttpClient client = HttpClient.newBuilder().connectTimeout(RENDER_TIMEOUT).build();
        try {
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                log.atError().addKeyValue("status", response.statusCode()).log("mermaid.ink render failed");
                return null;
            }
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while rendering the diagram", e);
        }
    }

    /** Stands in for every port: drawing the graph never calls them. */
    private static final class Unused implements CoverageLanguageModel, GraphStore, HandbookRetriever {

        @Override
        public ClinicalTerms extractTerms(String question) {
            return ClinicalTerms.none();
        }

        @Override
        public java.util.Optional<String> answerFromGraph(
                String question, List<Map<String, Object>> records) {
            return java.util.Optional.empty();
        }

        @Override
        public String answerFromHandbook(String question, String handbookContext) {
            return "";
        }

        @Override
        public List<Map<String, Object>> findCoverage(String planId, List<String> terms, List<Integer> planYears) {
            return List.of();
        }

        @Override
        public String coverageQuery() {
            return "";
        }

        @Override
        public List<String> retrieve(String planId, String query) {
            return List.of();
        }
    }
}
