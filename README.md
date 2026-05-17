# Release Notes Generator

> A production-grade AI backend that turns a GitHub repo + version range into polished, categorised release notes — with an eval suite, full observability, a 5-node agent pipeline, RAG-based style consistency, and documented cost optimisations.

Built as a portfolio project targeting **Senior AI Product Engineer / Backend AI Engineer** roles at AI-forward companies.

---

## What it does

```
POST /api/v1/generate
{
  "repo": "pallets/flask",
  "fromRef": "2.3.0",
  "toRef": "2.3.2"
}
```

Returns structured Markdown release notes:

```markdown
## What's New

### Bug Fixes
- Fix cookie header parsing to handle quoted values correctly
- Resolve session handling regression introduced in 2.3.0

### Documentation
- Update CHANGES.rst with migration notes for the 2.3.x series
```

Plus metadata: model used, token counts, cost in USD, latency ms.

---

## Architecture

```
Request
  │
  ▼
Controller  (trace_id injected into MDC → every log line tagged → Langfuse)
  │
  ├─── ?mode=naive ──► NaiveReleaseNotesService
  │                       │  ModelRouter  (haiku ≤25 commits, sonnet otherwise)
  │                       │  RAG retrieval → top-3 style examples
  │                       └► Anthropic API → release notes
  │
  └─── ?mode=agent ──► AgentReleaseNotesService
                          │
                          ▼
                    LangGraph4j pipeline
                    ┌──────────────────────────────────────────────┐
                    │  Fetch → Classify → Filter → Draft → Review  │
                    │ (GitHub) (Haiku)   (regex)  (Sonnet) (Haiku) │
                    └──────────────────────────────────────────────┘
                          │  DraftNode retrieves top-3 RAG examples
                          ▼
                    pgvector  (Voyage AI embeddings, cosine similarity)
```

Every LLM call is traced to **Langfuse** with prompt, response, tokens, cost, and latency.

---

## Tech stack

| Layer | Choice | Why |
|---|---|---|
| Language | Kotlin | Concise, null-safe, Spring-native |
| Framework | Spring Boot 4.x | Production HTTP + DI |
| LLM | Anthropic Claude (Sonnet + Haiku) | Best-in-class, structured output |
| Agent orchestration | LangGraph4j 1.5 | Directed graph, composable nodes |
| Embeddings | Voyage AI `voyage-3` | Free tier, 1024-dim, MTEB top performer |
| Vector DB | Postgres 16 + pgvector | Cosine similarity search, IVFFlat index |
| Observability | Langfuse (self-hosted) | Traces every LLM call: tokens, cost, latency |
| Caching | Caffeine | In-process response + embedding cache |
| DB migrations | Flyway 10 | Schema versioning |
| Testing | JUnit 5 + Testcontainers | Real Postgres in CI |

---

## Seven-phase build

Built phase-by-phase — no agent until the naive baseline was measured, no optimisation until costs were tracked.

| Phase | Goal | Key outcome |
|---|---|---|
| **0** | Project setup | Tech stack locked, docker-compose wired |
| **1** | Naive baseline | `POST /generate` working for 5 real repos |
| **2** | Eval suite | `./gradlew evalRun` → deterministic + LLM-judge scores |
| **3** | Observability | Every LLM call traced in Langfuse with cost |
| **4** | Agent layer | 5-node LangGraph4j pipeline: classify → filter → draft → review |
| **5** | RAG | pgvector + Voyage AI: inject past style examples into the draft prompt |
| **6** | Optimisation | Model routing, embedding cache, response cache — benchmarked |
| **7** | Polish | This README |

---

## Eval suite

```bash
./gradlew evalRun                    # naive pipeline, 3 prompt variants
EVAL_MODE=agent ./gradlew evalRun    # agent pipeline
EVAL_MODE=both  ./gradlew evalRun    # side-by-side comparison
```

Three evaluation layers:

1. **Deterministic** — valid Markdown, correct sections, no hallucinated SHAs, word count within bounds
2. **LLM-as-judge** — Claude Haiku scores each output on factual accuracy, completeness, and clarity (1–5 scale, `temperature=0`)
3. **Manual review** — sample of 5, noted in `evals/runs/manual_notes.md`

Reports land in `evals/runs/` with a timestamp so you can diff across code changes.

---

## Observability

Every Anthropic API call passes through `TracedAnthropicClient` (a `@Primary` decorator):

```json
{
  "trace_id": "8671cb86-41e3-4380-8eed-8280e7e8868d",
  "span_id": "draft-node",
  "model": "claude-sonnet-4-5",
  "input_tokens": 1243,
  "output_tokens": 312,
  "cost_usd": 0.00841,
  "latency_ms": 4823
}
```

Traces are sent to **Langfuse** fire-and-forget via a bounded `LinkedBlockingQueue` — tracing failures never block the request path.

The `trace_id` is also injected into SLF4J MDC so every log line in a request is automatically tagged, even across async boundaries.

---

## RAG — style consistency

When generating release notes, the system retrieves the 3 most similar past releases from pgvector and injects them as style examples into the prompt.

```
[DraftNode] RAG injecting 3 style examples (similarities: 0.772, 0.349, 0.316)
```

**How it works:**
1. The commit list is embedded with Voyage AI `voyage-3` (1024 dimensions)
2. pgvector finds the top-3 by cosine similarity: `1 - (embedding <=> query_vec)`
3. Those release notes are injected into the prompt: *"match this format and tone"*

This is **not fine-tuning** — the model's weights never change. It is in-context learning: providing relevant examples at inference time so output style stays consistent across different repos and engineers.

The corpus grows automatically — every successful generation is embedded and saved back to the store.

---

## Phase 6 benchmark results

```bash
./gradlew benchmarkRun
```

| Optimisation | Before | After | Improvement |
|---|---|---|---|
| Model routing — small repo (flask, 15 commits) | $0.0029 | $0.0008 | **74% cheaper** |
| Model routing — 5-repo total cost | $0.0659 | $0.0583 | 12% cheaper |
| Embedding cache (same text, 2nd call) | 448 ms | 1 ms | **448× faster** |
| Response cache (same range, 2nd request) | 2091 ms | 0 ms | **∞× faster, $0** |

**Model routing rule:**
- ≤ 25 commits → `claude-haiku-4-5` ($0.80 / $4.00 per M tokens)
- \> 25 commits → `claude-sonnet-4-5` ($3.00 / $15.00 per M tokens)

**Response cache rationale:** the diff between two fixed Git tags is immutable.
A 4-hour Caffeine TTL means CI pipelines pay zero LLM cost after the first hit.

Full report: [`benchmarks/phase6_20260517_164003.md`](benchmarks/phase6_20260517_164003.md)

---

## Running locally

### Prerequisites

- Java 17+
- Docker
- API keys: `ANTHROPIC_API_KEY`, `GITHUB_TOKEN`, `VOYAGE_API_KEY`

### 1. Start infrastructure

```bash
docker-compose up -d
# Postgres 16 + pgvector on :5432
# Langfuse on :3001
```

### 2. Configure environment

```bash
cp .env.example .env
# Edit .env — fill in ANTHROPIC_API_KEY, GITHUB_TOKEN, VOYAGE_API_KEY
```

### 3. Run

```bash
set -a && source .env && set +a
./gradlew bootRun
```

Flyway migrations run automatically on startup. The RAG seeder embeds 5 sample release notes on first boot.

### 4. Generate release notes

```bash
# Naive (single prompt, model-routed)
curl -s -X POST http://localhost:8080/api/v1/generate \
  -H "Content-Type: application/json" \
  -d '{"repo":"pallets/flask","fromRef":"2.3.0","toRef":"2.3.2"}' | jq .

# Agent pipeline (classify → filter → draft → review + RAG)
curl -s -X POST "http://localhost:8080/api/v1/generate?mode=agent" \
  -H "Content-Type: application/json" \
  -d '{"repo":"pallets/flask","fromRef":"2.3.0","toRef":"2.3.2"}' | jq .
```

### 5. View traces in Langfuse

Open [http://localhost:3001](http://localhost:3001). Every LLM call appears as a trace with cost, latency, and the full prompt/response.

---

## Key engineering decisions

**Why not LangChain4j for orchestration?**
LangChain4j brings in `com.fasterxml.jackson` (Jackson 2.x) which has a static initialiser clash with Spring Boot 4's `tools.jackson` (Jackson 3.x) — a runtime crash with no clean workaround. LangGraph4j (`langgraph4j-core`) has no transitive Jackson dependency and gives a cleaner directed-graph model.

**Why Voyage AI instead of OpenAI for embeddings?**
OpenAI requires a paid account (minimum $5 credit). Voyage AI offers 200M tokens/month free, is Anthropic-recommended, and `voyage-3` matches `text-embedding-3-small` on MTEB benchmarks.

**Why `JdbcTemplate` instead of Spring Data JPA for pgvector?**
JPA doesn't handle pgvector's `vector` type or the `<=>` cosine distance operator without custom type converters. `JdbcTemplate` with raw SQL and `?::vector` casting is three lines and works first time.

**Why `@DependsOn("flyway")` on `ExampleStore`?**
Spring Boot 4 dropped `FlywayAutoConfiguration`. With an explicit `@Bean fun flyway()`, Spring doesn't know `release_notes_examples` depends on the migration having run. `@DependsOn` enforces ordering without XML or extra config.

**Why Haiku for classify and review, Sonnet only for draft?**
Classification is pattern matching — Haiku handles it at ~4x lower cost. The review node is a light self-check (formatting, hallucination scan). Sonnet is reserved for DraftNode where reasoning quality directly affects the user-visible output.

---

## Project structure

```
src/main/kotlin/com/darothub/releasenotegenerator/
├── agent/
│   ├── nodes/          FetchNode, ClassifyNode, FilterNode, DraftNode, ReviewNode
│   ├── ReleaseNotesGraph.kt
│   └── ReleaseNotesState.kt
├── anthropic/          AnthropicClientInterface, AnthropicClientImpl
├── config/             FlywayConfig, CacheConfig
├── controller/         ReleaseNotesController, GlobalExceptionHandler
├── eval/               EvalRunner, LlmJudge, DeterministicChecker, EvalReportWriter
├── github/             GitHubCommitFetcher
├── model/              GenerateRequest, GenerateResponse, CommitInfo, ...
├── observability/      TracedAnthropicClient, LangfuseClient, TraceContext
├── optimization/       ModelRouter, Phase6BenchmarkRunner
├── rag/                EmbeddingClient, VoyageAiEmbeddingClient,
│                       CachingEmbeddingClient, RagService, ExampleStore, RagSeeder
└── service/            NaiveReleaseNotesService, AgentReleaseNotesService
```

---

## What this demonstrates

| Capability | Where to look |
|---|---|
| LLM API integration | `TracedAnthropicClient`, `AnthropicClientImpl` |
| Agentic orchestration | `ReleaseNotesGraph`, `agent/nodes/` |
| Evaluation mindset | `eval/EvalRunner`, `evals/runs/` |
| Observability | `LangfuseClient`, `TraceContext`, structured JSON logs |
| RAG / vector search | `RagService`, `ExampleStore`, `CachingEmbeddingClient` |
| Cost-consciousness | `ModelRouter`, `CacheConfig`, `benchmarks/` |
| Production habits | Flyway migrations, Testcontainers, fire-and-forget tracing queue |

---

*Built by Darot — [durosomo.abdulrasaq@gmail.com](mailto:durosomo.abdulrasaq@gmail.com)*
