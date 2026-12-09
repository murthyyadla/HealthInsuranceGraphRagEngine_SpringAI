package com.myhealthinsure.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Typed runtime configuration, bound once at startup from application.yaml and the environment. */
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Neo4j neo4j,
        Handbook handbook,
        Jwt jwt,
        Http http,
        Llm llm,
        Fhir fhir,
        Conversations conversations,
        Langfuse langfuse,
        Langsmith langsmith) {

    /** Defaults match docker-compose; for host runs set NEO4J_URI=bolt://localhost:7687. */
    public record Neo4j(
            String uri,
            String user,
            String password,
            Duration connectionTimeout,
            Duration queryTimeout) {}

    /**
     * The handbook index must be built with the same embedding model it is queried with.
     * {@code planId} is the seeded health plan the handbook PDF describes; its chunks are tagged
     * with it, and members of other plans are not shown them.
     */
    public record Handbook(
            String chromaUrl,
            String tenant,
            String database,
            String collection,
            Duration timeout,
            int topK,
            String pdfPath,
            int chunkSizeTokens,
            String planId) {}

    /** RS256 JWTs carrying member_id and plan_id, verified against the issuer's JWKS. */
    public record Jwt(
            String jwksUrl,
            String issuer,
            String audience,
            List<String> algorithms,
            Duration clockSkew,
            Duration jwksTimeout) {}

    public record Http(List<String> allowedOrigins) {}

    /**
     * Where flows paused for a member's reply are kept. A blank {@code jdbcUrl} keeps them in
     * memory, lost on restart; otherwise in that Postgres database, which outlives restarts and is
     * shared by every API instance. {@code timeout} bounds connecting and each statement.
     */
    public record Conversations(String jdbcUrl, String user, String password, Duration timeout) {

        public boolean inPostgres() {
            return jdbcUrl != null && !jdbcUrl.isBlank();
        }
    }

    /**
     * Langfuse, for LLM observability: traces are sent to {@code otlpEndpoint} too, signed with
     * the project's keys. A blank endpoint turns it off. {@code captureContent} also sends the
     * member id, their messages, the prompts and the model's replies, which are protected health
     * information, apart from what {@link Langsmith} captures. {@code timeout} bounds each export.
     */
    public record Langfuse(
            String otlpEndpoint, String publicKey, String secretKey, boolean captureContent, Duration timeout) {

        public boolean enabled() {
            return otlpEndpoint != null && !otlpEndpoint.isBlank();
        }

        public boolean receivesContent() {
            return enabled() && captureContent;
        }
    }

    /**
     * LangSmith, for LLM observability: traces are sent to {@code otlpEndpoint} too. A blank endpoint
     * turns it off; a blank {@code project} is the workspace's default one. {@code captureContent}
     * also sends the member id, their messages, the prompts and the model's replies, which are
     * protected health information, to a hosted service. {@code timeout} bounds each export.
     */
    public record Langsmith(
            String otlpEndpoint, String apiKey, String project, boolean captureContent, Duration timeout) {

        public boolean enabled() {
            return otlpEndpoint != null && !otlpEndpoint.isBlank();
        }

        public boolean receivesContent() {
            return enabled() && captureContent;
        }
    }

    /**
     * The FHIR R4 server holding members' health records. A blank {@code baseUrl} turns the lookup
     * off. A member is the {@code Patient} whose identifier, in {@code memberIdentifierSystem}, is
     * their member_id.
     */
    public record Fhir(String baseUrl, String memberIdentifierSystem, Duration timeout) {

        public boolean enabled() {
            return baseUrl != null && !baseUrl.isBlank();
        }
    }

    /**
     * Options per LLM step: reasoning effort (minimal, low, medium, high) and, for answers,
     * verbosity (low, medium, high). Blank keeps the model's default. {@code streamTimeout} is how
     * long a streamed answer may go without new text before it fails.
     */
    public record Llm(
            String answerReasoningEffort,
            String answerVerbosity,
            String extractReasoningEffort,
            Duration streamTimeout) {}
}
