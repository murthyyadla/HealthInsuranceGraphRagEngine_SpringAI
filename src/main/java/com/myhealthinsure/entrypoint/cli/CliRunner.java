package com.myhealthinsure.entrypoint.cli;

import com.myhealthinsure.adapter.neo4j.Neo4jDrivers;
import com.myhealthinsure.adapter.neo4j.OntologySeeder;
import com.myhealthinsure.adapter.vectorstore.ChromaStores;
import com.myhealthinsure.adapter.vectorstore.HandbookIndexer;
import com.myhealthinsure.config.AppProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Year;
import java.util.List;
import org.neo4j.driver.Driver;
import org.neo4j.driver.exceptions.Neo4jException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

/** Runs the command named by {@code app.cli.command}; see {@code MyHealthInsureApplication}. */
@Component
@ConditionalOnProperty("app.cli.command")
public class CliRunner implements ApplicationRunner, ExitCodeGenerator {

    private static final Logger log = LoggerFactory.getLogger(CliRunner.class);

    private final AppProperties properties;
    private final ObjectProvider<EmbeddingModel> embeddings;
    private final CliCommand command;
    private int exitCode;

    public CliRunner(
            AppProperties properties,
            ObjectProvider<EmbeddingModel> embeddings,
            org.springframework.core.env.Environment environment) {
        this.properties = properties;
        this.embeddings = embeddings;
        this.command = CliCommand.valueOf(environment.getRequiredProperty("app.cli.command"));
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        exitCode = switch (command) {
            case SEED_GRAPH -> seedGraph();
            case INGEST_HANDBOOK -> ingestHandbook();
            case DRAW_GRAPH -> DiagramWriter.write(
                    args.containsOption("png"), outputPath(args.getOptionValues("output")));
        };
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    private int seedGraph() {
        AppProperties.Neo4j neo4j = properties.neo4j();
        log.atInfo().addKeyValue("uri", neo4j.uri()).log("Connecting to Neo4j");
        try (Driver driver = Neo4jDrivers.connect(
                neo4j.uri(), neo4j.user(), neo4j.password(), neo4j.connectionTimeout())) {
            OntologySeeder.seed(driver, neo4j.queryTimeout(), Year.now());
        } catch (Neo4jException e) {
            log.atError().setCause(e).addKeyValue("uri", neo4j.uri()).log("Failed to seed the graph");
            return 1;
        }
        log.info("Graph ontology seeded");
        return 0;
    }

    private int ingestHandbook() {
        AppProperties.Handbook handbook = properties.handbook();
        Path pdf = Path.of(handbook.pdfPath());
        if (!Files.isRegularFile(pdf)) {
            log.atError()
                    .addKeyValue("pdf_path", pdf.toAbsolutePath())
                    .log("Handbook PDF not found: download a Summary of Benefits and Coverage (SBC) "
                            + "PDF and save it at this path, or set HANDBOOK_PDF_PATH");
            return 1;
        }
        try {
            int chunks = HandbookIndexer.rebuild(
                    pdf,
                    handbook.planId(),
                    ChromaStores.api(handbook.chromaUrl(), handbook.timeout()),
                    handbook.tenant(),
                    handbook.database(),
                    handbook.collection(),
                    embeddings.getObject(),
                    handbook.chunkSizeTokens());
            log.atInfo().addKeyValue("chunks", chunks).log("Handbook index rebuilt");
            return 0;
        } catch (RestClientException e) {
            log.atError().setCause(e).addKeyValue("chroma_url", handbook.chromaUrl())
                    .log("Failed to rebuild the handbook index");
            return 1;
        } catch (IllegalArgumentException e) {
            log.atError()
                    .addKeyValue("plan_id", handbook.planId())
                    .addKeyValue("reason", e.getMessage())
                    .log("Handbook plan is not seeded: set HANDBOOK_PLAN_ID to the plan this PDF describes");
            return 1;
        }
    }

    private static Path outputPath(List<String> values) {
        return values == null || values.isEmpty() ? null : Path.of(values.get(0));
    }
}
