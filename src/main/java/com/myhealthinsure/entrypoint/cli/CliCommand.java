package com.myhealthinsure.entrypoint.cli;

import java.util.Arrays;
import java.util.Optional;

public enum CliCommand {
    SEED_GRAPH("seed-graph", false),
    INGEST_HANDBOOK("ingest-handbook", true),
    DRAW_GRAPH("draw-graph", false);

    private final String argument;
    private final boolean needsEmbeddings;

    CliCommand(String argument, boolean needsEmbeddings) {
        this.argument = argument;
        this.needsEmbeddings = needsEmbeddings;
    }

    public boolean needsEmbeddings() {
        return needsEmbeddings;
    }

    public static Optional<CliCommand> parse(String argument) {
        return Arrays.stream(values()).filter(c -> c.argument.equals(argument)).findFirst();
    }
}
