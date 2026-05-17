# How I Built a Production-Grade AI Release Notes Generator in 7 Phases

*Tags: AI, Kotlin, Spring Boot, LLM, RAG, LangGraph, Observability*

---

I spent the last few weeks building a backend service that takes a GitHub repo and a version range and produces polished, categorised release notes — the kind you'd actually publish. Not a demo, not a tutorial clone. Something that shows the full stack of what applied AI engineering looks like in a production backend context.

This post walks through every phase and the decisions I made. If you're aiming for AI Product Engineer or Backend AI Engineer roles at companies like Plain or Cursor, this is roughly the kind of project that signals seniority.

---

## The premise

The problem: writing release notes is boring, repetitive, and often skipped. The raw material — git commits — is right there. An LLM should be able to do this. But "just call the API" is not a portfolio project.

The real challenge is building the infrastructure *around* the LLM call:
- How do you know if it's working well?
- How do you know when it regresses?
- How do you observe costs before they surprise you in production?
- How do you keep the output style consistent across different repos?

That's what I set out to build. And I gave myself a strict rule: **don't start phase N+1 until phase N is committed and working.**

---

## Phase 1 — Naive baseline

Before any agents, any eval infrastructure, any observability: get something working. A single `POST /generate` endpoint. Fetch commits from GitHub's Compare API, format them into a prompt, call Claude, return Markdown.

```kotlin
fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse {
    val commits = githubFetcher.fetchCommits(repo, fromRef, toRef)
    val prompt  = buildPrompt(repo, fromRef, toRef, commits)
    val result  = anthropicClient.generate(SYSTEM_PROMPT, prompt, "claude-sonnet-4-5")
    return GenerateResponse(repo, fromRef, toRef, result.text, ...)
}
```

I ran it against 5 real repos. It worked. The output was decent. I resisted the urge to make it "better" before measuring it.

One gotcha worth noting: `kohsuke/github-api` (the popular Java GitHub client) uses Jackson 2.x, which has a static initialiser clash with Spring Boot 4's Jackson 3.x. It crashed at startup with a cryptic error. I dropped it and used Spring's built-in `RestClient` to call the GitHub Compare API directly. Simpler, no dependency, works perfectly.

---

## Phase 2 — Eval suite

This is the most important phase. Without measurement, you have no way of knowing whether your changes make things better or worse.

I built three evaluation layers:

**Layer 1 — Deterministic checks (run on every output, ~0ms each):**
- Does the output contain valid Markdown?
- Are the expected sections present?
- Does it mention the key changes I pre-labelled in the test case?
- Does it hallucinate any commit SHAs that weren't in the input list?
- Is the word count within acceptable bounds?

**Layer 2 — LLM-as-judge:**
Claude Haiku reads each output and scores it on factual accuracy, completeness, and clarity — 1 to 5 on each dimension. Always with `temperature=0` for reproducibility. The key insight: you're not using the LLM to *generate* the score, you're using it as a *structured evaluator*. The output is always JSON.

```kotlin
val judgePrompt = """
Rate this release note on three dimensions (1-5 each):
- factual_accuracy: only mentions changes present in the commits
- completeness: covers all significant changes
- clarity: clear, concise, appropriate tone for developers

Output JSON: {"factual_accuracy": N, "completeness": N, "clarity": N, "reasoning": "..."}
"""
```

**Layer 3 — Manual review:**
Five examples per run, eyeballed and noted in `manual_notes.md`. Some things a number can't capture.

The eval runner produces a timestamped report in `evals/runs/` so every code change has a baseline to diff against.

I also added **prompt variant comparison** — running three different system prompts (baseline, concise, detailed) against the same test cases and showing the delta. This is how you actually decide which prompt to ship.

---

## Phase 3 — Observability

My rule: every LLM call is observable. Not "when something goes wrong." Always.

I wrapped `AnthropicClientImpl` with a `@Primary` decorator called `TracedAnthropicClient`. It's invisible to the rest of the codebase — they inject `AnthropicClientInterface` and get the tracing version automatically. Every call logs a structured JSON span:

```json
{
  "trace_id": "8671cb86...",
  "model": "claude-sonnet-4-5",
  "input_tokens": 1243,
  "output_tokens": 312,
  "cost_usd": 0.00841,
  "latency_ms": 4823
}
```

And sends the same data to **Langfuse** (self-hosted via Docker) fire-and-forget. The fire-and-forget part matters: a bounded `LinkedBlockingQueue` + daemon thread means Langfuse being down or slow never blocks a request.

The `trace_id` is injected into SLF4J MDC so it appears on every log line in a request — including logs deep inside services that don't know anything about tracing.

Why Langfuse over Splunk/Dynatrace for this? Those tools are for infrastructure metrics. Langfuse is specifically built for LLM observability — it understands prompts, token counts, cost attribution per model, and has a UI that lets you inspect individual traces. It's the right tool for the layer.

---

## Phase 4 — Agent layer with LangGraph4j

The naive baseline uses one LLM call for everything: fetch commits, build a big prompt, ask Claude to do it all. This works but it's brittle. Large repos get noisy (200 commits, many of them CI fixes and version bumps). The model has to both interpret and write at the same time.

I added a 5-node pipeline using **LangGraph4j**:

```
Fetch → Classify → Filter → Draft → Review
```

- **Fetch** (no LLM): pull commits from GitHub
- **Classify** (Haiku): label every commit — FEATURE, BUGFIX, BREAKING, PERF, DOCS, or CHORE
- **Filter** (no LLM): regex-drop merges, version bumps, CI patterns; also drop anything Classify tagged CHORE
- **Draft** (Sonnet): write the release notes from the pre-sorted, pre-filtered list
- **Review** (Haiku): light self-check — hallucinations, formatting, tone

This separation matters for two reasons: **quality** (Draft gets a cleaner, pre-categorised input) and **cost** (Classify and Review use Haiku at ~4x lower price).

The tricky part of LangGraph4j 1.5.x: the `addNode()` API only accepts `AsyncNodeAction`, not the synchronous interface. There's a static helper `node_async()` that wraps a sync `NodeAction` — not obvious from the docs, required reading the JAR with `javap`. Also, state objects must implement `java.io.Serializable` because LangGraph4j serialises between nodes.

---

## Phase 5 — RAG for style consistency

Here's the problem: if you generate release notes for Flask, then for Kotlin, then for React — the three outputs might look completely different. Different heading styles, different bullet formats, different tone. Not because the model is bad, but because nothing is anchoring the style.

**RAG solves this.** Retrieval-Augmented Generation: before writing, retrieve relevant past examples and include them in the prompt.

The flow:
1. Embed the current commit list using **Voyage AI** `voyage-3` (1024-dimensional vectors)
2. Search **pgvector** for the 3 most similar past releases by cosine similarity
3. Inject those release notes into the Draft prompt: *"match this format and tone"*

The embed step uses the *commit list*, not the desired output. This finds releases that had *similar kinds of changes*, not just similar-sounding release notes. You want style examples that are topically relevant.

Every successful generation is stored back into the vector DB — the corpus grows over time.

A common misconception: this is **not fine-tuning**. The model's weights never change. It's in-context learning — you're giving the model relevant examples at inference time. Fine-tuning would require GPU time, thousands of labelled examples, and offline training runs. RAG works in production on the first request.

I initially tried OpenAI for embeddings but hit `429 insufficient_quota` (they require a paid account even for tiny usage). Switched to **Voyage AI** — free tier, 200M tokens/month, Anthropic-recommended, same 1536-ish quality. The `EmbeddingClient` interface made this a three-line swap.

---

## Phase 6 — Optimisation

By this point the system works. Phase 6 is about making it cheaper and faster — and proving it with numbers.

**Optimization 1: Model routing**

Small repos (≤ 25 commits) route to `claude-haiku-4-5` instead of `claude-sonnet-4-5`. Haiku is 4× cheaper. For a patch release like Flask 2.3.0→2.3.2 (15 commits), the cost drops from $0.0029 to $0.0008 — a **74% reduction**. Sonnet is still used for large, complex repos where reasoning quality matters more than cost.

**Optimization 2: Embedding cache**

Voyage AI returns the same vector for the same text every time. An in-memory LRU cache (SHA-256 key, 500 entries) means the second call for the same commit list costs nothing. Benchmark: **448ms → 1ms** (448× speedup). Practically free.

**Optimization 3: Response cache**

The diff between two fixed Git tags is immutable — `v1.0.0→v1.1.0` never changes. Spring Cache with Caffeine caches the full `GenerateResponse` by `(repo, fromRef, toRef)` with a 4-hour TTL. Second request: **0ms, $0**. CI pipelines that hit the same release multiple times pay exactly once.

All three are benchmarked with real numbers via `./gradlew benchmarkRun`.

---

## What I'd do differently

**Recall@3 eval for RAG.** I built the retrieval infrastructure but didn't close the Phase 5 definition-of-done: a labelled recall eval showing that for a given commit list, the system retrieves the right examples. This would be: label 20 (commit list → expected example) pairs, run retrieval, measure how often the correct one appears in the top 3.

**Parallel classify batching.** ClassifyNode sends all commits in one batch call. For very large repos (200 commits), you could split into batches of 50 and run them in parallel coroutines, then merge. The current implementation is sequential within the node.

**FilterNode calibration.** For small repos (5 commits), FilterNode sometimes drops too aggressively — leaving 2 commits, which produces thin release notes. The CHORE threshold needs a minimum commit floor.

---

## The engineering mindset

The thing I want to demonstrate with this project isn't that I can call an API. It's the *surrounding infrastructure*:

- You can't improve what you don't measure → eval suite first
- You can't debug what you can't see → observability from day one
- You can't trust costs you don't track → every call logs cost_usd
- You can't optimise what you haven't baselined → benchmark before and after
- You can't call something "better" without a number → LLM-as-judge scoring

These are production habits. They apply whether the system is generating release notes or doing anything else with an LLM.

---

## Stack summary

Kotlin + Spring Boot 4 + Anthropic Java SDK + LangGraph4j + pgvector + Voyage AI + Langfuse + Caffeine + Flyway + Testcontainers.

[Source on GitHub](https://github.com/darothub/ReleaseNoteGenerator)

---

*Darot — Senior Software Engineer learning applied AI infra*
*[durosomo.abdulrasaq@gmail.com](mailto:durosomo.abdulrasaq@gmail.com)*
