package com.myhealthinsure;

import com.myhealthinsure.entrypoint.cli.CliCommand;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Starts the REST API, or runs one maintenance command and exits:
 *
 * <pre>
 * java -jar app.jar                                  # REST API on :8000
 * java -jar app.jar seed-graph                       # wipe Neo4j and seed the ontology
 * java -jar app.jar ingest-handbook                  # rebuild the handbook index (OpenAI calls)
 * java -jar app.jar draw-graph [--png] [--output=F]  # write the flow diagram
 * </pre>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MyHealthInsureApplication {

    public static void main(String[] args) {
        Optional<CliCommand> command = args.length > 0 ? CliCommand.parse(args[0]) : Optional.empty();
        if (command.isEmpty()) {
            SpringApplication.run(MyHealthInsureApplication.class, args);
            return;
        }
        SpringApplication app = new SpringApplication(MyHealthInsureApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        List<String> cliArgs = new ArrayList<>(Arrays.asList(args).subList(1, args.length));
        cliArgs.add("--app.cli.command=" + command.get().name());
        // Commands only start the AI clients they use, so e.g. seeding needs no OpenAI key.
        cliArgs.add("--spring.ai.model.chat=none");
        if (!command.get().needsEmbeddings()) {
            cliArgs.add("--spring.ai.model.embedding=none");
        }
        ConfigurableApplicationContext context = app.run(cliArgs.toArray(String[]::new));
        System.exit(SpringApplication.exit(context));
    }
}
