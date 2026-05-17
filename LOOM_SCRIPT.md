# Loom Demo Script — Release Notes Generator

**Target length:** 5 minutes  
**Audience:** Hiring managers and senior engineers at AI-forward companies  
**Goal:** Show the project working, demonstrate depth, leave them wanting to read the code

---

## Setup before recording

1. `docker-compose up -d` — ensure Postgres + Langfuse are running
2. `./gradlew bootRun` in a terminal — app started, seeder logged "5 examples stored"
3. Langfuse open at http://localhost:3001 (logged in, traces visible)
4. Terminal with `.env` sourced ready for curl commands
5. README open in a browser tab

---

## Script

### 0:00 — 0:30 — Hook

> "This is a backend service that takes a GitHub repo and a version range, and produces polished release notes using Claude. But the interesting part isn't the API call — it's everything around it: the eval suite, the observability, the agent pipeline, and the cost tracking. Let me show you."

*Open the README. Scroll past the architecture diagram.*

---

### 0:30 — 1:30 — It works

> "Let me make a request first."

```bash
curl -s -X POST "http://localhost:8080/api/v1/generate?mode=agent" \
  -H "Content-Type: application/json" \
  -d '{"repo":"pallets/flask","fromRef":"2.3.0","toRef":"2.3.2"}' | jq .
```

*Wait for response. Point at the output.*

> "There's the release notes — categorised, clean Markdown. And in the metadata: model used, token counts, cost in USD, latency in milliseconds. Every request returns its own cost."

*Point at the `metadata` block in the JSON.*

---

### 1:30 — 2:30 — Observability

*Switch to the Langfuse browser tab.*

> "Every LLM call in that request just appeared here. This is Langfuse — self-hosted, running in Docker. I can see each node of the agent pipeline as a separate span: classify with Haiku, draft with Sonnet, review with Haiku. Token counts, cost, latency for each."

*Click on the most recent trace. Open the draft span. Show the prompt.*

> "I can see the exact prompt that was sent, including the RAG examples that were retrieved from pgvector — those three past release notes that were injected to guide the style. That's the RAG layer working."

---

### 2:30 — 3:15 — The eval suite

*Switch to terminal.*

```bash
./gradlew evalRun 2>&1 | tail -5
```

*While it's running (or show a pre-run report in evals/runs/).*

> "The eval suite runs three prompt variants against 15 test cases. Two evaluation layers: deterministic checks — does it mention the key changes, does it hallucinate SHAs — and LLM-as-judge, where Claude Haiku scores each output on accuracy, completeness, and clarity. This is how I compare changes before shipping them."

*Open one of the report files in evals/runs/.*

> "Every run gets a timestamped report. If I change the prompt or the pipeline, I can diff the scores."

---

### 3:15 — 4:00 — Cost optimisation

*Switch to terminal.*

```bash
./gradlew benchmarkRun 2>&1 | grep -A 20 "OPTIMIZATION 1"
```

> "Let me show you the benchmark. For Flask — 15 commits — the model router switches to Haiku instead of Sonnet automatically. Cost goes from $0.0029 to $0.0008, a 74% reduction. For larger repos like spring-boot with 200 commits, it stays on Sonnet."

*Let the embedding cache section print.*

> "The embedding cache shows the second call to Voyage AI returning in 1ms instead of 448ms. And the response cache — same repo and version range requested twice — second request is zero milliseconds and zero dollars. The diff between two fixed Git tags never changes, so a 4-hour TTL is safe."

---

### 4:00 — 4:45 — Agent pipeline

*Back to the README architecture diagram.*

> "The agent pipeline has five nodes. Fetch pulls commits from GitHub. Classify — running on Haiku — labels every commit as feature, bugfix, breaking, performance, docs, or chore. Filter drops the noise: merge commits, version bumps, CI changes. Draft — Sonnet — writes the release notes from the pre-sorted, clean list, with the RAG examples in context. Review does a light self-check for hallucinations and formatting."

> "The separation matters for quality — Draft gets a cleaner input — and for cost — only Draft uses the expensive model."

---

### 4:45 — 5:00 — Close

> "Seven phases, each gated on the previous one working. The rule was: no agents before the baseline was measured, no optimisation before costs were tracked. The code is on GitHub — link in the description. Thanks for watching."

---

## Tips for recording

- **Don't narrate while waiting** — let the response print, then comment on it
- **Zoom in** on the JSON output and Langfuse trace so it's readable on video
- **Keep cursor still** when talking — random mouse movement is distracting
- **Use `jq .`** on every curl command so the output is readable
- The `benchmarkRun` takes ~30s — have a pre-run output ready to show if needed
- Langfuse traces appear ~1-2s after the request completes — switch tabs after the curl finishes
