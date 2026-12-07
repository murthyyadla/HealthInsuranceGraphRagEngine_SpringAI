# Architecture & Engineering Standards (Java port)

## Tech stack
- Java 17, Spring Boot 4.2, Spring AI 2.1, LangGraph4j 1.9, Neo4j Java driver 6, Gradle wrapper with Kotlin DSL (`./gradlew`; never a system `gradle`).
- Jackson 3 (`tools.jackson.*`) for mapping; annotations stay in `com.fasterxml.jackson.annotation`.

## Verification (run after every change)
- `./gradlew test`, which must pass with no failures.
- `./gradlew -q bootJar && java -jar build/libs/*.jar draw-graph`: the CLI boots without OpenAI/Neo4j.

## Layering: `entrypoint -> service -> domain <- adapter`
1. `domain/` has no Spring, Neo4j, Spring AI or LangGraph4j imports. Ports are interfaces in `domain/port`.
2. `service/` depends only on domain ports (plus LangGraph4j for the flow and SLF4J). No Spring annotations; beans are declared in `entrypoint/wiring`.
3. Validate external input at the boundary: request DTOs in `entrypoint/rest/dto`, LLM structured output in `adapter/llm`, JWT claims in `adapter/auth`. Pass domain records inward, never raw maps or JSON.
4. Raise `DomainException` subclasses in domain/service; choose HTTP status codes only in `entrypoint/rest/RestExceptionHandler` and `entrypoint/security`.
5. Every outbound call (Neo4j, OpenAI, Chroma, JWKS, mermaid.ink) has an explicit timeout. Log with SLF4J's fluent API and key-values (`log.atInfo().addKeyValue(...)`), never `System.out`.
6. Web-only beans carry `@ConditionalOnWebApplication`, so CLI commands start without them.

## Invariants
- The coverage query (`COVERAGE_QUERY`) and the seed statements both come from `adapter/neo4j/Ontology.java`. Change the ontology only there.
- `RoutingPath` labels and the JSON field names in `entrypoint/rest/dto` are the UI's contract.
- The graph is searched with that fixed query, never LLM-written Cypher; terms reach it only as the `$terms` parameter. It runs only in `executeRead` with `AccessMode.READ`, a transaction timeout, and zero retries.
- Prompts go to the model as messages, never as templates, so braces in records can't break rendering.

## Testing
- Unit (`domain`, `service`): in-memory fakes in `src/test/java/.../support`. No network.
- Adapters and API: mocked drivers, `FakeChatModel`, a local JWKS server, MockMvc.
- Every bug fix gets a regression test that fails before the fix.
