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

Coverage is organised by health plan and plan year:

```
(:HealthPlan {planId})
  -[:HAS_VERSION {planYear}]-> (:PlanVersion {validFrom, validTo})
  -[:HAS_RULE]-> (:CoverageRule {service, copay | coinsurance, priorAuth})
  -[:APPLIES_TO]-> (:FHIR_Procedure) <-[:INDICATES_PROCEDURE]- (:FHIR_Condition)
```

A lookup only searches the member's plan (the token's `plan_id`, ignoring case) and the plan
version in effect today (`validFrom <= $as_of <= validTo`, Neo4j dates). Each plan's rules are kept
by plan year in `Ontology.java` (`PLANS`); a uniqueness constraint keeps one `HealthPlan` per
`planId`. For a new plan year, add its rules and re-run `seed-graph`; earlier years are never
changed. Until then the plan has no version that year, lookups fall back to the handbook, and
`seed-graph` logs a warning.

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
| `ingest-handbook` | Rebuild the Chroma collection from `HANDBOOK_PDF_PATH`, tagging chunks with the graph's metadata |
| `draw-graph [--png] [--output=FILE]` | Write the flow as Mermaid (PNG via mermaid.ink) |

The default Chroma tenant/database/collection (`default_tenant`/`default_database`/`langchain`)
match what the Python engine writes.

Each handbook chunk carries the coverage graph's metadata, read from `Ontology.java`: `plan_id`
(the seeded plan the PDF describes, `HANDBOOK_PLAN_ID`, default `PPO-Gold`) and, for the
conditions and procedures the chunk names (by display name or alias), `condition_ids`,
`icd10_codes`, `procedure_ids` and `cpt_codes`. Retrieval returns only chunks of the member's own
plan. An index built before this tagging (including one written by the Python engine) has no plan
on its chunks, so it returns nothing: re-run `ingest-handbook`.

## Configuration

All settings live in `src/main/resources/application.yaml` and use the Python engine's
environment variable names (`NEO4J_URI`, `OPENAI_API_KEY`, `JWT_JWKS_URL`, ...). Every outbound
call has a timeout: Neo4j connect 3 s / query 5 s, OpenAI 60 s, Chroma 10 s, JWKS 5 s.

## Member health record (FHIR)

When a question names a procedure but no condition ("Do I need prior authorization for an MRI?"),
the `member_record` step reads the member's active conditions from a FHIR R4 server and maps their
ICD-10 codes to the graph's conditions (M23.22 → Lateral Meniscus Tear). The flow then **pauses
for the member** (LangGraph4j interrupt, state kept per conversation in a checkpointer):

- **A condition matches** → paused before `confirm_condition`: *"Your health record shows Lateral
  Meniscus Tear. Is your question about the Knee MRI Scan for this condition?"* The record's
  condition is used only after the member approves ("yes"); naming another condition uses that one;
  "no" asks which condition instead.
- **None matches** (or the member has no record) → paused before `ask_condition`: *"Which condition
  is the Knee MRI Scan for?"* Naming one searches with it; "I don't know" searches without.
- **The server is unreachable or slow** (`FHIR_TIMEOUT`, default 5s): no pause; the search goes
  ahead with the question's own terms.

A pause is returned with HTTP 200 as `{"final_response", "conversation_id", "awaiting"}` (on
`/chat/stream`, a `prompt` event). The member's next message, sent with that `conversation_id`,
resumes the flow where it stopped. A paused flow belongs to the member who started it and waits 15
minutes; a message that is a new question (it names a procedure or a plan year) starts over instead.

Paused flows are kept in **Postgres** (`postgres` service in docker-compose), so they survive API
restarts and are shared by every API instance:

| Table | Holds |
|---|---|
| `lg4jthread`, `lg4jcheckpoint` | LangGraph4j's checkpoints (`PostgresSaver`): the flow's state, by conversation id |
| `paused_conversation` | who each paused flow waits for, what they were asked, and until when |

Finished flows' checkpoints are deleted within a minute (they hold the approved condition). Without
`CONVERSATIONS_JDBC_URL` they are kept in memory and a restart loses them. `POSTGRES_TIMEOUT`
(default 5s) bounds connecting and each statement. The real-database test runs with
`TEST_POSTGRES_URL=jdbc:postgresql://localhost:5432/myhealthinsure ./gradlew test`.

A member is the `Patient` whose identifier is `urn:myhealthinsure:member|<member_id>`. Only ICD-10
codes are read, and they are never logged (only counts). The record is off unless `FHIR_BASE_URL`
is set. For development, use the public HAPI test server, which holds **synthetic data only**: it
is world-readable and wiped from time to time.

```bash
scripts/fhir-seed-test-patient.sh        # test member M-1001 with an active M23.22 condition; safe to re-run
FHIR_BASE_URL=https://hapi.fhir.org/baseR4 docker compose up -d --build api
```

## Tracing and answer audit

Every request is one OpenTelemetry trace: the HTTP request, each flow step (`flow extract`,
`flow member_record`, `flow execute_neo4j`, ...), and under them the FHIR calls, embeddings and
OpenAI calls. Docker Compose runs Jaeger: open http://localhost:16686 and pick the
`myhealthinsure-graphrag-engine` service. Prompt and answer text are not put on spans.

- Each response has an `X-Trace-Id` header (readable from the UI through CORS); log lines show the
  same id in `[...]` after the level.
- Every answer is kept in the `answer_audit` table, in the conversation database: question,
  routing path, plan years, terms, the graph records or handbook passages the answer was written
  from, whether the health record was read and which condition the member approved, the model,
  the prompt version (`CoveragePrompts.VERSION`) and the trace id. Pauses and rejected plan years
  are not answers and aren't kept. The table holds protected health information.

```bash
docker compose exec postgres psql -U myhealthinsure -d myhealthinsure \
  -c "SELECT answered_at, member_id, routing_path, condition_source, trace_id FROM answer_audit ORDER BY answered_at DESC LIMIT 10"
```

| Setting | Default |
| --- | --- |
| `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT` | unset: spans are recorded but not sent (Compose: `http://jaeger:4318/v1/traces`) |
| `TRACING_SAMPLING_PROBABILITY` | `1.0` (every request); lower it under real traffic |

## LLM observability (Langfuse)

Docker Compose runs Langfuse at http://localhost:3001: log in as `admin@myhealthinsure.local` /
`langfuse-local-admin` and open the **Coverage engine** project. The API sends every trace there
as well as to Jaeger:

- Each flow run is a `coverage inquiry` agent observation; each OpenAI call is a generation with
  its model, tokens and cost.
- A run's session is its conversation id, so a question that paused for the member and the reply
  that resumed it are grouped under **Sessions**.
- With `LANGFUSE_CAPTURE_CONTENT=true` (Compose's default, for local testing with synthetic
  members), runs also carry the member id, the member's message and the reply, and generations
  carry their prompt and answer. That is health information: only Langfuse receives it, and it is
  removed from what goes to Jaeger. The setting is off by default outside Compose.

| Setting | Default |
| --- | --- |
| `LANGFUSE_OTLP_ENDPOINT` | unset: off (Compose: `http://langfuse-web:3000/api/public/otel/v1/traces`) |
| `LANGFUSE_PUBLIC_KEY` / `LANGFUSE_SECRET_KEY` | the project's keys (Compose creates `pk-lf-myhealthinsure-local` / `sk-lf-myhealthinsure-local`) |
| `LANGFUSE_CAPTURE_CONTENT` | `false` (Compose: `true`) |
| `LANGFUSE_TIMEOUT` | `5s` per export |

The keys, passwords and secrets in Compose are local development defaults; override them (for
example in `.env`) anywhere else.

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
