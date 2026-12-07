# myHealthInsure GraphRAG Engine (Java / Spring)

Java port of `../HealthInsurenceGraphRagEngine`: answers members' health-insurance coverage
questions from a Neo4j coverage ontology, falling back to a Chroma vector index of the benefit
summary PDF.

| Concern | Python engine | This project |
|---|---|---|
| HTTP API | FastAPI | Spring Boot 4.2 REST (Spring MVC) |
| Agent flow | LangGraph | LangGraph4j 1.9 |
| LLM + embeddings | LangChain + OpenAI | Spring AI 2.1 (`ChatClient`, OpenAI) |
| Handbook index | Chroma (embedded) | Chroma server via Spring AI `ChromaVectorStore` |
| Coverage graph | neo4j Python driver | Neo4j Java driver 6 |
| Auth | PyJWT + JWKS | Spring Security OAuth2 resource server (RS256 + JWKS) |

Requires Java 17+. No local Gradle needed: use `./gradlew`.

## Flow

```
extract → execute_neo4j ─┬─ graph_path    → synthesize_graph ─┬─ answered ───────────────────────────────────→ END
                         │                                      └─ not_applicable ─┐
                         └─ fallback_path ─────────────────────────────────────────┴→ vector_fallback → synthesize_vector → END
```

`execute_neo4j` searches the graph with one fixed, parameterized query (`COVERAGE_QUERY` in
`adapter/neo4j/Ontology.java`): a coverage path matches when its condition or procedure name
contains any extracted term, or a term contains one of the node's `aliases` as whole words
(e.g. "Diagnostic imaging (MRI)" → `mri` → "Knee MRI Scan"). The LLM never writes Cypher.
Aliases are seeded with the graph, so re-run `seed-graph` after changing them.

Only a non-empty graph result is answered from the graph. No clinical terms, zero records, a
Neo4j failure (unreachable, timeout, rejected query), or records that don't apply to what was
asked (the graph-answer step replies `NO_APPLICABLE_RULE`, e.g. a knee-MRI rule for a shoulder-MRI
question) all fall back to the handbook.

## REST API

| Method | Path | Auth | Notes |
|---|---|---|---|
| `POST` | `/api/v1/chat` | `Authorization: Bearer <RS256 JWT with member_id, plan_id>` | Body `{"user_query": "..."}` |
| `GET` | `/health` | none | Liveness |

```json
{"member_id": "M-1001", "plan_id": "PPO-GOLD", "user_query": "...",
 "extracted_entities": ["meniscus tear", "Imaging"], "executed_cypher": "MATCH ...",
 "routing_path_taken": "Graph Ontology Path (Neo4j)", "final_response": "..."}
```

- Empty or missing `user_query`: `200 {"final_response": "⚠️ Error: The request payload was empty."}`
- Missing or invalid token: `401 {"detail": "Missing bearer token." | "Invalid bearer token."}`
- Unknown field or malformed JSON: `422 {"detail": ...}`
- Unexpected failure: `500 {"detail": "Internal Cognitive Engine Crash: <Type> - <message>"}`

## Run

```bash
cp .env.example .env                    # set OPENAI_API_KEY and JWT_JWKS_URL
docker compose up -d --build            # Neo4j :7474/:7687, Chroma :8001, API :8000, UI :3000
docker compose run --rm api seed-graph       # wipe Neo4j, seed the FHIR/HL7 ontology
docker compose run --rm api ingest-handbook  # rebuild the handbook index (OpenAI calls)
```

On the host instead: `./gradlew bootRun`, with `NEO4J_URI=bolt://localhost:7687` and
`CHROMA_URL=http://localhost:8001` in the environment.

| Command (`java -jar build/libs/*.jar <command>`) | What it does |
|---|---|
| *(none)* | REST API on `:8000` |
| `seed-graph` | `DETACH DELETE` everything, then seed the ontology |
| `ingest-handbook` | Rebuild the Chroma collection from `HANDBOOK_PDF_PATH` |
| `draw-graph [--png] [--output=FILE]` | Write the flow as Mermaid (PNG via mermaid.ink) |

The default Chroma tenant/database/collection (`default_tenant`/`default_database`/`langchain`)
match what the Python engine writes, so mounting its `database/` directory into the Chroma
container reuses the existing index.

## Configuration

All settings live in `src/main/resources/application.yaml` and use the Python engine's
environment variable names (`NEO4J_URI`, `OPENAI_API_KEY`, `JWT_JWKS_URL`, ...). Every outbound
call has a timeout: Neo4j connect 3 s / query 5 s, OpenAI 60 s, Chroma 10 s, JWKS 5 s.

## Layout (dependencies point inward)

```
src/main/java/com/myhealthinsure/
├── domain/      models, DomainException subclasses, ports (interfaces). No framework imports.
├── service/     CoverageInquiryService + agent/CoverageGraph (LangGraph4j). Depends on ports only.
├── adapter/     neo4j/, vectorstore/ (Chroma), llm/ (Spring AI), auth/ (JWT validation)
├── entrypoint/  rest/ (controllers, DTOs, error mapping), security/, wiring/ (composition root), cli/
└── config/      AppProperties (typed @ConfigurationProperties)
```

## Test

```bash
./gradlew test
```

Unit tests cover the domain and the flow with in-memory port fakes. Adapter tests cover Neo4j
against mocked drivers, Spring AI against a fake chat model, and JWT verification with real RS256
tokens served from a local JWKS endpoint. API tests run the full security chain and controllers
with MockMvc.
