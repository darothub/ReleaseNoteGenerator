# Kickoff Task: Phase 0 + Phase 1

You are working on the Release Notes Generator project. Read `CLAUDE.md` in the project root before doing anything else — it contains the full project brief, tech stack, phase plan, and working principles.

Your task right now: complete **Phase 0** (setup) and **Phase 1** (naive baseline). Do not touch Phase 2+ work.

## Phase 0 — Setup

Create the following:

1. **Gradle Kotlin Spring Boot project** with these dependencies:
    - `spring-boot-starter-web`
    - `spring-boot-starter-validation`
    - `spring-boot-starter-actuator`
    - `jackson-module-kotlin`
    - `kotlinx-coroutines-core`
    - Anthropic Java SDK (latest stable; check Maven Central)
    - GitHub API client (`org.kohsuke:github-api` is fine)
    - Logback + `logstash-logback-encoder` for structured JSON logs
    - JUnit 5, MockK, Testcontainers (postgres) — even though Postgres isn't used until Phase 5, set up the dependency now

2. **`docker-compose.yml`** with Postgres 16 + pgvector extension (we'll use it later). Don't wire it into the app yet — just have it available.

3. **`.env.example`** documenting required env vars:
    - `ANTHROPIC_API_KEY`
    - `GITHUB_TOKEN`
    - `LANGFUSE_PUBLIC_KEY` (placeholder, used in Phase 3)
    - `LANGFUSE_SECRET_KEY` (placeholder)

4. **`.gitignore`** for Kotlin/Gradle/IntelliJ + `.env`

5. **`README.md`** — short, honest. One paragraph on what this is, link to `CLAUDE.md` for details, "Phase 1 in progress" status.

6. **Initial git commit**: "Phase 0: project scaffold"

## Phase 1 — Naive Baseline

Build the dumbest version that works. Single LLM call, no agents.

### API contract

```
POST /api/v1/generate
Content-Type: application/json

{
  "repo": "spring-projects/spring-boot",
  "fromRef": "v3.1.0",
  "toRef": "v3.1.1"
}
```

Response:
```json
{
  "repo": "spring-projects/spring-boot",
  "fromRef": "v3.1.0",
  "toRef": "v3.1.1",
  "releaseNotes": "## What's New\n\n...markdown here...",
  "metadata": {
    "commitsAnalyzed": 47,
    "model": "claude-sonnet-4-5",
    "inputTokens": 12450,
    "outputTokens": 890,
    "costUsd": 0.0521,
    "latencyMs": 8214
  }
}
```

### Implementation steps

1. **GitHub fetcher** (`GitHubCommitFetcher`):
    - Given `repo`, `fromRef`, `toRef`, return a list of commits with: SHA, message, author, date, associated PR title/number if available.
    - Use the GitHub compare API: `GET /repos/{owner}/{repo}/compare/{from}...{to}`.
    - Cap at 200 commits for now; if more, return the first 200 with a note in the response.

2. **Anthropic client wrapper** (`AnthropicClient`):
    - Single method: `generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse`
    - `LlmResponse` includes: text, inputTokens, outputTokens, costUsd, latencyMs.
    - Compute cost from token counts using a hardcoded price table for now.
    - **Important**: This wrapper is where Phase 3 observability will be added later. Design it so a future `TracedAnthropicClient` can decorate it. Use an interface.

3. **Release notes generator** (`NaiveReleaseNotesService`):
    - Build a single prompt that includes all commit messages + PR titles.
    - Ask Claude to produce categorized Markdown release notes (sections: Features, Bug Fixes, Breaking Changes, Other).
    - Return the response + metadata.

4. **Controller** (`ReleaseNotesController`): wires the request to the service.

5. **Validation**: reject empty repo/refs, malformed repo strings (must be `owner/name`).

6. **Smoke test**: an integration test that mocks the Anthropic and GitHub clients and verifies the controller returns a well-formed response.

### Manual smoke test (do this before declaring Phase 1 done)

After implementing, run the app locally and call it for these 5 repos:
- `spring-projects/spring-boot` v3.1.0 → v3.1.1
- `JetBrains/kotlin` v1.9.0 → v1.9.10
- `facebook/react` v18.2.0 → v18.3.0
- `pallets/flask` 2.3.0 → 2.3.2
- `langchain4j/langchain4j` 0.34.0 → 0.35.0

Save the 5 outputs to `samples/phase1/` as `.md` files. We'll use these as the **baseline** to beat in later phases.

### What "Phase 1 done" looks like

- App runs with `./gradlew bootRun`
- Endpoint returns valid responses for all 5 sample repos
- 5 sample outputs committed under `samples/phase1/`
- All tests pass
- `CLAUDE.md` updated: Phase 1 marked done, any decisions captured
- Committed as: "Phase 1: naive baseline release notes generator"

### What NOT to do in Phase 1

- No LangGraph4j. No agents. No multi-step prompting.
- No Postgres usage (just have docker-compose ready).
- No retrieval. No examples in the prompt.
- No optimization. Use Sonnet for everything. We'll route to Haiku in Phase 6.
- No Langfuse integration yet. Just structured logs to stdout.
- No CLI tool, no UI. Just the HTTP endpoint.

## When you're done

Show me:
1. The output of `./gradlew test`
2. One of the generated sample release notes (so I can sanity check quality)
3. Your suggested updates to `CLAUDE.md`
4. Anything you got stuck on or had to make a judgment call about.

Then stop and wait for me to review before starting Phase 2.