# Release Notes Generator — Project Brief

## What this is

A backend service that generates human-readable release notes for software projects. Given a GitHub repo and a version range (e.g., `v1.2.0` to `v1.3.0`), it produces a polished, categorized changelog suitable for publishing.

This is a **portfolio project** designed to demonstrate production-grade applied AI engineering: agentic orchestration, evaluation infrastructure, observability, RAG, and cost/latency optimization. The target role is Senior AI Product Engineer / Backend AI Engineer at AI-forward B2B companies (e.g., Plain, Cursor-tier startups).

## Tech stack (locked decisions)

- **Language**: Kotlin
- **Framework**: Spring Boot 4.x
- **Build**: Gradle (Kotlin DSL)
- **JVM**: Java 17
- **Database**: Postgres 16 with pgvector extension (for Phase 5 RAG)
- **LLM**: Anthropic Claude API (claude-sonnet-4-5 default, claude-haiku-4-5 for cheap steps)
- **HTTP client to Anthropic**: Anthropic Java SDK (or Ktor Client as fallback)
- **GitHub client**: Spring `RestClient` calling GitHub REST API directly (kohsuke/github-api dropped — Jackson 2.x/3.x classpath conflict with Spring Boot 4)
- **Agent orchestration**: LangGraph4j (added in Phase 4, NOT before)
- **Observability**: Langfuse (self-hosted via Docker) + structured JSON logging
- **Testing**: JUnit 5, Testcontainers for Postgres
- **Local dev**: docker-compose for Postgres + Langfuse

## Architecture principles

1. **Build the dumbest version first.** No agents until Phase 4. Get a working baseline before adding complexity.
2. **Measure before optimizing.** Every quality claim must be backed by an eval run.
3. **Every LLM call is observable.** Wrap the Anthropic client once; every call gets traced with input, output, tokens, cost, latency.
4. **Costs are first-class.** Track $ per request from day one.
5. **Failures are loud.** Hallucinated commit SHAs, malformed JSON, model errors — log them, surface them, count them.

## Phase plan

| Phase | Goal | Status |
|-------|------|--------|
| 0 | Project setup + scope | ✅ Done |
| 1 | Naive baseline (single prompt, no agents) | ✅ Done |
| 2 | Eval suite (test set + deterministic + LLM-judge + runner) | ✅ Done |
| 3 | Observability (Langfuse + structured logging) | ✅ Done |
| 4 | Agent layer with LangGraph4j (5 nodes) | ✅ Done |
| 5 | RAG (pgvector, past release notes as style examples) | ✅ Done |
| 6 | Cost/latency optimization (model routing, caching, parallel) | Not started |
| 7 | Polish: README, blog post, Loom demo | Not started |

**Rule: do not start phase N+1 until phase N is committed and working.**

## Definition of "working" for each phase

- **Phase 1**: Can `POST /generate` for 5 real repos and get coherent Markdown back.
- **Phase 2**: Running `./gradlew evalRun` produces a report file with deterministic + judge scores for 15+ test cases.
- **Phase 3**: Every LLM call appears as a trace in Langfuse with prompt, response, tokens, cost.
- **Phase 4**: Eval suite shows the multi-agent version vs Phase 1 baseline, with delta on each metric.
- **Phase 5**: Retrieval has its own eval (recall@3 on a labeled set), separate from generation eval.
- **Phase 6**: Documented before/after numbers for at least 3 optimizations.
- **Phase 7**: Public README, public blog post link, recorded demo.

## Eval philosophy (read this before Phase 2)

We evaluate on three layers:

1. **Deterministic checks** (cheap, run on every output):
    - Valid Markdown? Sections present?
    - Does output mention all known key changes (substring match against `expectedKeyChanges`)?
    - Does output reference any commit SHA NOT in the actual commit list? (hallucination check)
    - Length within bounds (e.g., 100–3000 words)?

2. **LLM-as-judge** (Claude scoring outputs against ground truth):
    - Factual accuracy (1–5)
    - Completeness (1–5)
    - Clarity / tone (1–5)
    - Always run with `temperature=0` and structured JSON output.

3. **Manual review** (sample of 5 per eval run, eyeballed by you and noted in a `manual_notes.md`).

Each eval run produces a timestamped report in `evals/runs/` so we can compare over time.

## Observability philosophy (read this before Phase 3)

Every Anthropic API call goes through a single wrapper class `TracedAnthropicClient`. The wrapper:
- Generates a `trace_id` per top-level request (the `/generate` call)
- Generates a `span_id` per LLM call (each agent node call)
- Logs structured JSON: `{trace_id, span_id, parent_span_id, model, input_tokens, output_tokens, cost_usd, latency_ms, prompt, response, error?}`
- Sends the same data to Langfuse via its REST API
- Never blocks the main flow on tracing failures (fire-and-forget with bounded queue)

## Anti-goals (things we explicitly are NOT doing)

- Fine-tuning models (Plain JD says no academic ML).
- Building a UI (this is backend-first).
- Supporting non-GitHub providers in v1.
- Multi-tenancy / auth (would distract from the AI work).
- Premature LangChain integration in early phases (LangGraph4j only, and only at Phase 4).

## How to work with me (Claude Code)

- I am the user (Darot). I am a Senior Software Engineer with backend Spring Boot experience, learning applied AI infra. Explain new AI concepts (eval, RAG, traces, etc.) the first time they appear.
- Make small commits. One concept per commit.
- After each phase, propose updates to this CLAUDE.md (mark phase done, capture decisions made).
- When in doubt about scope, do less. The phase plan is the law.
- Run tests and the eval suite before declaring a phase done.

## Phase decisions log

### Phase 0 + 1 (2026-05-07)

**GitHub client**: Dropped `kohsuke/github-api` — it uses `com.fasterxml.jackson` (2.x) which has a static initializer clash with Spring Boot 4's `tools.jackson` (Jackson 3.x). Replaced with Spring's built-in `RestClient` calling the GitHub Compare API directly. Simpler, no extra dependency.

**Spring Boot 4 testing**: `@WebMvcTest` was removed entirely in Spring Boot 4. Controller tests now use `MockMvcBuilders.standaloneSetup()` with a `LocalValidatorFactoryBean`, which is actually faster and doesn't require a full Spring context.

**Anthropic SDK**: Using `com.anthropic:anthropic-java:2.26.0` (the bundled artifact that includes the OkHttp transport). API confirmed: `ContentBlock.isText()` / `asText().text()`, `Usage.inputTokens()` / `outputTokens()`, `MessageCreateParams.Builder.model(String)` / `system(String)` / `addUserMessage(String)`.

**PR lookup skipped in Phase 1**: The naive baseline does not resolve PR titles for commits (would require N+1 GitHub API calls). This can be added in a later phase if the eval suite shows it improves quality.

**Cost table**: Hardcoded at claude-sonnet-4-5 = $3/$15 per M input/output tokens. Update in Phase 6 when we add model routing.

### Phase 3 (2026-05-17)

**TracedAnthropicClient**: `@Primary` decorator over `AnthropicClientImpl`. Every LLM call logs structured JSON (trace_id, span_id, model, tokens, cost_usd, latency_ms) and sends to Langfuse fire-and-forget via a bounded `LinkedBlockingQueue<>(500)` + daemon drain thread.

**TraceContext**: SLF4J MDC wrapper — sets `trace_id` and `repo` on the thread so every log line in a request automatically carries the trace ID.

**Langfuse**: Self-hosted via Docker on port 3001 (port 3000 was in use). Receives traces and generation spans. Configured via `LANGFUSE_PUBLIC_KEY`, `LANGFUSE_SECRET_KEY`, `LANGFUSE_BASE_URL` env vars with placeholder defaults so the app starts without Langfuse running.

### Phase 4 (2026-05-17)

**LangGraph4j 1.5.14**: 5-node linear graph — fetch → classify → filter → draft → review. All nodes wrap sync `NodeAction` with `node_async()` helper (the library only accepts `AsyncNodeAction` in `addNode`).

**Model routing**: ClassifyNode + ReviewNode use `claude-haiku-4-5` (cheap). DraftNode uses `claude-sonnet-4-5` (quality). This reduces cost per agent request vs naive baseline.

**Serializable state**: LangGraph4j serializes state between nodes — `CommitInfo` and `ClassifiedCommit` both implement `java.io.Serializable`.

**FilterNode**: Deterministic regex — no LLM cost. Drops merge commits, version bumps, CI patterns, and anything ClassifyNode tagged CHORE.

**Eval runner EVAL_MODE**: Set `EVAL_MODE=agent` or `EVAL_MODE=both` to compare naive vs agent pipeline in eval reports.

### Phase 5 (2026-05-17)

**Embedding provider**: Switched from OpenAI (`text-embedding-3-small`, 1536 dims, requires paid account) to Voyage AI (`voyage-3`, 1024 dims, 200M tokens/month free). `VoyageAiEmbeddingClient` is `@Primary`; `OpenAiEmbeddingClient` gated behind `openai.embeddings.enabled=true`.

**V2 migration**: Dropped and recreated `release_notes_examples` table with `vector(1024)` to match Voyage AI dimensions. Safe because the table was empty (OpenAI seeder never completed).

**RAG wired into DraftNode**: Before drafting, embeds the filtered commit list, retrieves top-3 similar past releases from pgvector, injects them as style examples in the prompt. `RagService` is nullable so the eval runner (no Spring context) still works.

**Store grows over time**: Both naive and agent services call `ragService.store()` after successful generation, so every new release adds to the corpus automatically.

**Phase 1 baseline numbers** (5 sample repos, 2026-05-07):

| Repo | Commits | Input tok | Output tok | Cost | Latency |
|------|---------|-----------|------------|------|---------|
| spring-projects/spring-boot v3.1.0→v3.1.1 | 200 (capped) | 4504 | 746 | $0.0247 | 14.6s |
| JetBrains/kotlin v1.9.0→v1.9.10 | 35 | 1095 | 598 | $0.0123 | 11.0s |
| facebook/react v18.2.0→v18.3.0 | 10 | 427 | 405 | $0.0074 | 9.5s |
| pallets/flask 2.3.0→2.3.2 | 15 | 505 | 89 | $0.0029 | 3.3s |
| langchain4j/langchain4j 0.34.0→0.35.0 | 113 | 2627 | 716 | $0.0186 | 16.6s |