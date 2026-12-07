package com.myhealthinsure.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Typed runtime configuration, bound once at startup from application.yaml and the environment. */
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(Neo4j neo4j, Handbook handbook, Jwt jwt, Http http, Llm llm) {

    /** Defaults match docker-compose; for host runs set NEO4J_URI=bolt://localhost:7687. */
    public record Neo4j(
            String uri,
            String user,
            String password,
            Duration connectionTimeout,
            Duration queryTimeout) {}

    /** The handbook index must be built with the same embedding model it is queried with. */
    public record Handbook(
            String chromaUrl,
            String tenant,
            String database,
            String collection,
            Duration timeout,
            int topK,
            String pdfPath,
            int chunkSizeTokens) {}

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
     * Options for answer writing only: reasoning effort (minimal, low, medium, high) and verbosity
     * (low, medium, high). Blank keeps the model's default. Term extraction always uses the model's
     * defaults.
     */
    public record Llm(String answerReasoningEffort, String answerVerbosity) {}
}
