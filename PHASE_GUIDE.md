# Phase-by-Phase Guide — Release Notes Generator

This document is your revision reference. For each phase it covers the goal, every class involved, the exact code, what each piece does, which lines matter most, and a sample of what goes in and what comes out.

---

## Phase 1 — Naive Baseline

### Goal
Get the simplest possible working version: accept a GitHub repo and a version range, fetch the commits, build a prompt, call Claude, return Markdown release notes. No agents, no caching, no observability yet. Just make it work.

---

### Components

#### `Models.kt` — the data shapes everything uses

```kotlin
data class GenerateRequest(
    @field:NotBlank(message = "repo must not be blank")
    @field:Pattern(
        regexp = "^[\\w.-]+/[\\w.-]+$",
        message = "repo must be in owner/name format"
    )
    val repo: String = "",
    val fromRef: String = "",
    val toRef: String = ""
)

data class GenerateResponse(
    val repo: String,
    val fromRef: String,
    val toRef: String,
    val releaseNotes: String,
    val metadata: ResponseMetadata
)

data class ResponseMetadata(
    val commitsAnalyzed: Int,
    val model: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val costUsd: Double,
    val latencyMs: Long
)

data class CommitInfo(
    val sha: String,
    val message: String,
    val author: String,
    val date: String,
    val prTitle: String? = null,
    val prNumber: Int? = null
) : java.io.Serializable

data class LlmResponse(
    val text: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val costUsd: Double,
    val latencyMs: Long
)
```

**Role:** These are the data contracts for the entire project. Every class that sends or receives data uses these shapes. `CommitInfo` carries one git commit. `GenerateResponse` is what the controller returns to the caller. `ResponseMetadata` is what makes the project portfolio-worthy — it returns cost and latency on every response, not just the text.

**Notable lines:**
- `@field:NotBlank` and `@field:Pattern` on `GenerateRequest` — these validate the incoming HTTP body before any code runs. If you POST with an empty repo, Spring returns a 400 with a message before the service is touched.
- `val costUsd: Double` in `ResponseMetadata` — cost tracking from day one. Not added later. This is a deliberate design decision: every LLM call knows what it costs.
- `: java.io.Serializable` on `CommitInfo` — added in Phase 4 when LangGraph4j started serialising state between nodes. Documented here because it lives in Phase 1 code.

---

#### `AnthropicClientInterface.kt` — the contract

```kotlin
interface AnthropicClientInterface {
    fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse
}
```

**Role:** A single-method interface. Every class that calls the LLM talks to this interface, not to the real implementation. This is what allows Phase 3 to swap in `TracedAnthropicClient` (a decorator) without changing any service code — they all still inject `AnthropicClientInterface` and get the tracing version automatically.

---

#### `AnthropicClientImpl.kt` — the real LLM call

```kotlin
private val PRICE_PER_INPUT_TOKEN = mapOf(
    "claude-sonnet-4-5" to 3.0 / 1_000_000,
    "claude-haiku-4-5"  to 0.8 / 1_000_000
)
private val PRICE_PER_OUTPUT_TOKEN = mapOf(
    "claude-sonnet-4-5" to 15.0 / 1_000_000,
    "claude-haiku-4-5"  to 4.0  / 1_000_000
)

@Component
class AnthropicClientImpl(
    @Value("\${anthropic.api-key}") apiKey: String
) : AnthropicClientInterface {

    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .build()

    override fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse {
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(4096)
            .system(systemPrompt)
            .addUserMessage(userPrompt)
            .build()

        var message: com.anthropic.models.messages.Message? = null
        val latencyMs = measureTimeMillis {
            message = client.messages().create(params)
        }

        val msg = message!!
        val text = msg.content()
            .filter { it.isText() }
            .joinToString("") { it.asText().text() }

        val inputTokens  = msg.usage().inputTokens()
        val outputTokens = msg.usage().outputTokens()
        val costUsd = inputTokens  * (PRICE_PER_INPUT_TOKEN[model]  ?: 0.0) +
                      outputTokens * (PRICE_PER_OUTPUT_TOKEN[model] ?: 0.0)

        return LlmResponse(text, inputTokens, outputTokens, costUsd, latencyMs)
    }
}
```

**Role:** The only class that physically talks to Anthropic. It builds the API request, times the call, reads the response text, and calculates the cost in USD. Everything else in the project uses `AnthropicClientInterface` — only this file knows about the real SDK.

**Notable lines:**
- `PRICE_PER_INPUT_TOKEN` and `PRICE_PER_OUTPUT_TOKEN` maps — hardcoded price table per model. This is how the project tracks cost without any external billing API. Divide by 1,000,000 because prices are quoted per million tokens.
- `val latencyMs = measureTimeMillis { message = client.messages().create(params) }` — wraps the blocking API call in Kotlin's `measureTimeMillis` so latency is measured accurately. The result goes into `LlmResponse` and appears in every API response.
- `msg.content().filter { it.isText() }.joinToString("") { it.asText().text() }` — the Anthropic SDK can return multiple content blocks (text, tool results). This filters to text-only and concatenates. If you only call `.first()` you can miss partial responses.

---

#### `GitHubCommitFetcher.kt` — pulls the raw commits

```kotlin
private const val MAX_COMMITS = 200

@Component
class GitHubCommitFetcher(
    @Value("\${github.token}") private val githubToken: String
) {
    private val client = RestClient.builder()
        .baseUrl("https://api.github.com")
        .defaultHeader("Authorization", "Bearer $githubToken")
        .defaultHeader("Accept", "application/vnd.github+json")
        .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
        .build()

    fun fetchCommits(repo: String, fromRef: String, toRef: String): List<CommitInfo> {
        val (owner, name) = repo.split("/", limit = 2)
        val response = client.get()
            .uri("/repos/{owner}/{name}/compare/{base}...{head}", owner, name, fromRef, toRef)
            .retrieve()
            .body(CompareResponse::class.java)
            ?: return emptyList()

        if ((response.totalCommits ?: 0) > MAX_COMMITS) {
            log.warn("Repo {} has {} commits in range, capping at {}", repo, response.totalCommits, MAX_COMMITS)
        }

        return (response.commits ?: emptyList()).take(MAX_COMMITS).map { c ->
            CommitInfo(sha = c.sha ?: "", message = c.commit?.message ?: "", ...)
        }
    }
}
```

**Role:** Calls GitHub's Compare API (`/repos/{owner}/{name}/compare/{base}...{head}`) to get all commits between two refs. Returns a list of `CommitInfo` objects. Uses Spring's `RestClient` — no third-party GitHub library.

**Why no third-party library:** `kohsuke/github-api` (the popular Java GitHub client) uses Jackson 2.x internally. Spring Boot 4 uses Jackson 3.x. They clash at class-loading time and crash the app on startup. Using `RestClient` directly avoids this entirely.

**Notable lines:**
- `.take(MAX_COMMITS)` — caps at 200 commits. Spring Boot's range can have 371+ commits. Sending 371 commits to an LLM is expensive and usually produces worse output than a focused 200. This is a deliberate quality-and-cost trade-off.
- The GitHub Compare API uses `{base}...{head}` (three dots). Two dots gives a merge diff; three dots gives all commits reachable from head but not base. Three dots is what you want for release notes.

---

#### `NaiveReleaseNotesService.kt` — the Phase 1 brain

```kotlin
val SYSTEM_PROMPT = """
You are a technical writer generating release notes for software projects.
...
Rules:
- Only include sections that have entries. Omit empty sections.
- Be concise but specific. Each bullet should say what changed and why it matters to users.
- Do not hallucinate or invent changes not present in the commit list.
- Use present tense ("Add X", "Fix Y", not "Added X", "Fixed Y").
""".trimIndent()

@Service
class NaiveReleaseNotesService(
    private val githubFetcher: GitHubCommitFetcher,
    private val anthropicClient: AnthropicClientInterface,
    @Value("\${app.model:claude-sonnet-4-5}") private val model: String,
    private val ragService: RagService? = null,
    private val modelRouter: ModelRouter? = null
) {
    @Cacheable("releaseNotes", key = "#repo + ':' + #fromRef + ':' + #toRef")
    fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse {
        val commits = githubFetcher.fetchCommits(repo, fromRef, toRef)
        return generateFromCommits(repo, fromRef, toRef, commits)
    }

    internal fun generateFromCommits(
        repo: String, fromRef: String, toRef: String,
        commits: List<CommitInfo>, systemPrompt: String = SYSTEM_PROMPT
    ): GenerateResponse {
        val selectedModel = modelRouter?.selectModel(commits.size) ?: model
        val commitText = buildCommitText(commits)
        val examples   = ragService?.retrieveSimilar(commitText) ?: emptyList()
        val userPrompt = buildPrompt(repo, fromRef, toRef, commits, examples)
        val llmResponse = anthropicClient.generate(systemPrompt, userPrompt, selectedModel)

        ragService?.store(repo, fromRef, toRef, llmResponse.text)

        return GenerateResponse(
            repo, fromRef, toRef, llmResponse.text,
            ResponseMetadata(commits.size, selectedModel, llmResponse.inputTokens,
                             llmResponse.outputTokens, llmResponse.costUsd, llmResponse.latencyMs)
        )
    }
}
```

**Role:** The single-prompt service. Fetch commits, build a prompt, call Claude once, return the result. This is the Phase 1 baseline against which all later phases are measured. The `ragService` and `modelRouter` parameters are nullable — they default to `null` when the service is created without Spring (e.g. in the eval runner), meaning Phases 5 and 6 improvements are automatic in the full app but don't break the standalone eval.

**Notable lines:**
- `SYSTEM_PROMPT` is a package-level `val`, not private. The eval runner imports it to use as a fallback when no prompt files are found. Making it accessible without creating a public class was a deliberate choice.
- `internal fun generateFromCommits(...)` — this second entry point lets the eval runner pre-fetch commits once and run multiple prompt variants without hitting GitHub repeatedly. Same commits, different system prompts.
- `ragService?.store(repo, fromRef, toRef, llmResponse.text)` — after every generation, the output is stored in pgvector so future similar requests benefit from it as an example. The `?.` means this is skipped silently when RAG isn't wired (eval runner, benchmark runner).

---

#### `ReleaseNotesController.kt` — the HTTP entry point

```kotlin
@RestController
@RequestMapping("/api/v1")
class ReleaseNotesController(
    private val naiveService: NaiveReleaseNotesService,
    private val agentService: AgentReleaseNotesService,
    private val langfuse: LangfuseClient
) {
    @PostMapping("/generate")
    fun generate(
        @Valid @RequestBody request: GenerateRequest,
        @RequestParam(defaultValue = "naive") mode: String
    ): ResponseEntity<GenerateResponse> {
        val traceId = TraceContext.newTraceId()
        TraceContext.set(traceId, request.repo)

        langfuse.sendTrace(traceId, "generate-release-notes", mapOf("repo" to request.repo, ...))

        try {
            val response = when (mode) {
                "agent" -> agentService.generate(request.repo, request.fromRef, request.toRef)
                else    -> naiveService.generate(request.repo, request.fromRef, request.toRef)
            }
            return ResponseEntity.ok(response)
        } finally {
            TraceContext.clear()
        }
    }
}
```

**Role:** The HTTP layer. Takes the request, generates a trace ID, routes to either the naive or agent service based on the `?mode=` query param, and returns the response. In Phase 1 only `naiveService` exists, but the controller is already written to support both so Phase 4 needs no changes here.

**Notable lines:**
- `@Valid @RequestBody` — triggers Bean Validation on `GenerateRequest`. Invalid inputs are rejected with a 400 before the service is called.
- `try { ... } finally { TraceContext.clear() }` — the `finally` block guarantees the MDC trace ID is cleared even if the service throws an exception. Without this, the trace ID from one request could leak into the next request handled by the same thread.

---

### Dependencies (Phase 1)

```kotlin
// build.gradle.kts
implementation("org.springframework.boot:spring-boot-starter-web")
implementation("org.springframework.boot:spring-boot-starter-validation")
implementation("org.springframework.boot:spring-boot-starter-actuator")
implementation("org.jetbrains.kotlin:kotlin-reflect")
implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
implementation("com.anthropic:anthropic-java:2.26.0")
```

- `spring-boot-starter-web` — REST controller, JSON serialisation
- `spring-boot-starter-validation` — `@Valid`, `@NotBlank`, `@Pattern` annotations
- `anthropic-java` — the Anthropic Java SDK, OkHttp transport bundled

### Properties (Phase 1)

```properties
anthropic.api-key=${ANTHROPIC_API_KEY}
github.token=${GITHUB_TOKEN}
app.model=claude-sonnet-4-5
```

---

### Sample input / output

**Request:**
```bash
curl -X POST http://localhost:8080/api/v1/generate \
  -H "Content-Type: application/json" \
  -d '{"repo":"pallets/flask","fromRef":"2.3.0","toRef":"2.3.2"}'
```

**Response:**
```json
{
  "repo": "pallets/flask",
  "fromRef": "2.3.0",
  "toRef": "2.3.2",
  "releaseNotes": "## What's New\n\n### Bug Fixes\n- Fix cookie header parsing...",
  "metadata": {
    "commitsAnalyzed": 15,
    "model": "claude-sonnet-4-5",
    "inputTokens": 505,
    "outputTokens": 89,
    "costUsd": 0.0029,
    "latencyMs": 3300
  }
}
```

---

---

## Phase 2 — Eval Suite

### Goal
Build a way to measure the quality of the output. Before you can say a change "makes things better", you need numbers. The eval suite runs every test case through the service and scores the result on two layers: cheap deterministic checks, and an LLM-as-judge call. It writes a timestamped report you can compare across changes.

---

### Components

#### `EvalModels.kt` — all the data shapes for evaluation

```kotlin
data class PromptVariant(val name: String, val systemPrompt: String)

data class TestCase(
    val id: String,
    val repo: String,
    val fromRef: String,
    val toRef: String,
    val expectedKeyChanges: List<String> = emptyList(),
    val notes: String = ""
)

data class DeterministicResult(
    val isValidMarkdown: Boolean,
    val hasSections: Boolean,
    val keyChangesCovered: Int,
    val keyChangesTotal: Int,
    val hallucinatedShas: List<String>,
    val wordCount: Int,
    val withinWordBounds: Boolean
) {
    val score: Int get() {
        var s = 0
        if (isValidMarkdown) s++
        if (hasSections) s++
        if (keyChangesTotal == 0 || keyChangesCovered == keyChangesTotal) s++
        if (hallucinatedShas.isEmpty()) s++
        if (withinWordBounds) s++
        return s
    }
}

data class JudgeScore(
    val factualAccuracy: Int,
    val completeness: Int,
    val clarity: Int,
    val reasoning: String
) {
    val average: Double get() = (factualAccuracy + completeness + clarity) / 3.0
}

data class EvalResult(
    val testCase: TestCase,
    val promptVariant: String = "baseline",
    val commits: List<CommitInfo> = emptyList(),
    val releaseNotes: String = "",
    val metadata: ResponseMetadata? = null,
    val deterministic: DeterministicResult? = null,
    val judgeScore: JudgeScore? = null,
    val error: String? = null
)

data class VariantStats(val name: String, val results: List<EvalResult>) {
    val avgDetScore: Double   get() = ...
    val avgJudgeAccuracy: Double get() = ...
    // ... etc
}
```

**Role:** The data shapes for the eval pipeline. `TestCase` is loaded from JSON files in `evals/testcases/`. `DeterministicResult` holds the 5-check pass/fail results. `JudgeScore` holds the 1–5 scores from the LLM judge. `VariantStats` aggregates results across test cases for a given prompt variant.

**Notable lines:**
- `val score: Int get() { ... }` on `DeterministicResult` — a computed property that totals the 5 check results into a 0–5 score. This is calculated fresh each time it's accessed, not stored. That means you can change the scoring rules without breaking serialisation.
- `val average: Double get() = (factualAccuracy + completeness + clarity) / 3.0` on `JudgeScore` — a single number summarising the three judge dimensions, used in report comparisons.

---

#### `DeterministicChecker.kt` — five fast, free checks

```kotlin
class DeterministicChecker {
    companion object {
        private val KNOWN_SECTIONS = listOf(
            "Features", "Bug Fixes", "Breaking Changes", "Other Changes",
            "Deprecations", "What's New", "Improvements", "Performance", "Security", "Fixes"
        )
        private val SHA_PATTERN = Regex("""\b[0-9a-f]{7,40}\b""")
        private const val MIN_WORDS = 50
        private const val MAX_WORDS = 3000
    }

    fun check(releaseNotes: String, expectedKeyChanges: List<String>, commits: List<CommitInfo>): DeterministicResult {

        // 1. Valid Markdown
        val isValidMarkdown = releaseNotes.contains("##")

        // 2. Known sections
        val hasSections = KNOWN_SECTIONS.any { releaseNotes.contains(it, ignoreCase = true) }

        // 3. Key changes covered
        val keyChangesCovered = expectedKeyChanges.count { releaseNotes.contains(it, ignoreCase = true) }

        // 4. Hallucination check
        val realShas = commits.map { it.sha.lowercase() }.toSet()
        val hallucinatedShas = SHA_PATTERN
            .findAll(releaseNotes.lowercase())
            .map { it.value }
            .filter { candidate ->
                realShas.none { real ->
                    real.startsWith(candidate) || candidate.startsWith(real.take(7))
                }
            }
            .distinct().toList()

        // 5. Word count
        val wordCount = releaseNotes.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.size
        val withinWordBounds = wordCount in MIN_WORDS..MAX_WORDS

        return DeterministicResult(...)
    }
}
```

**Role:** Runs five instant checks on the generated release notes. No LLM calls, no cost. These catch obvious failures immediately — blank output, missing headers, hallucinated SHAs. They run on every test case as a first layer before the more expensive LLM judge.

**Notable lines:**
- `SHA_PATTERN = Regex("""\b[0-9a-f]{7,40}\b""")` — matches any 7–40 character lowercase hex string surrounded by word boundaries. This is the hallucination detector. If the model invents a commit SHA that wasn't in the input list, this catches it.
- The hallucination filter uses `real.startsWith(candidate) || candidate.startsWith(real.take(7))` — this allows partial SHA matches. Models often abbreviate SHAs to 7 or 8 characters. A model writing `abc1234` is fine if the real SHA is `abc1234def567`. This avoids false positives.
- `wordCount in MIN_WORDS..MAX_WORDS` — 50 to 3000 words. Catches both "the model returned nothing" and "the model wrote an essay for a 3-commit release".

---

#### `LlmJudge.kt` — Claude scoring Claude

```kotlin
class LlmJudge(private val client: AnthropicClientInterface) {
    companion object {
        private const val JUDGE_MODEL = "claude-haiku-4-5"

        private val SYSTEM_PROMPT = """
You are an expert technical writer evaluating AI-generated software release notes.
Score the release notes on three dimensions. Be strict and consistent.

Rubric:
- factualAccuracy (1-5): Does every claim correspond to an actual commit?
- completeness (1-5): Are all significant commits represented?
- clarity (1-5): Is the writing clear, well-categorised, and useful to a developer?

Respond with ONLY valid JSON — no prose, no markdown fences:
{"factualAccuracy": <integer 1-5>, "completeness": <integer 1-5>, "clarity": <integer 1-5>, "reasoning": "<one concise sentence>"}
""".trimIndent()
    }

    fun judge(commits: List<CommitInfo>, releaseNotes: String): JudgeScore? {
        val commitLines = commits.take(MAX_JUDGE_COMMITS).joinToString("\n") { "- ${it.sha.take(8)} ${it.message.lines().first()}" }
        val userPrompt = "## Commit list (ground truth)\n$commitLines\n\n## Generated release notes\n$releaseNotes\n\nScore the release notes."

        return try {
            val response = client.generate(SYSTEM_PROMPT, userPrompt, JUDGE_MODEL)
            parseScore(response.text)
        } catch (e: Exception) {
            log.warn("LLM judge call failed: {}", e.message)
            null
        }
    }

    private fun parseScore(raw: String): JudgeScore? {
        val start = raw.trim().indexOf('{')
        val end   = raw.trim().lastIndexOf('}')
        if (start == -1 || end == -1) return null
        val json = raw.substring(start, end + 1)
        val node = mapper.readTree(json)
        return JudgeScore(
            factualAccuracy = node["factualAccuracy"].asInt().coerceIn(1, 5),
            completeness    = node["completeness"].asInt().coerceIn(1, 5),
            clarity         = node["clarity"].asInt().coerceIn(1, 5),
            reasoning       = node["reasoning"]?.asText() ?: ""
        )
    }
}
```

**Role:** Uses Claude Haiku to evaluate the release notes against the original commit list. The judge sees both the ground truth (commits) and the output, and returns a structured JSON score. Using Haiku here keeps the eval cost low — the scoring task doesn't need Sonnet's full power.

**Key concept — LLM-as-judge:** Rather than having a human score every output, you use another LLM call to do the scoring. The critical discipline is `temperature=0` (via the prompt instruction "Be strict and consistent") and structured JSON output. This makes scores reproducible — the same input always produces the same score.

**Notable lines:**
- `"Respond with ONLY valid JSON — no prose, no markdown fences"` — explicit instruction to get clean JSON. Without this, the model often wraps its output in prose or code fences, breaking the parser.
- `parseScore` extracts the JSON using `indexOf('{')` and `lastIndexOf('}')` — defensive parsing. Even if Claude adds a sentence before or after the JSON, this finds and extracts just the JSON object.
- `.coerceIn(1, 5)` — clamps the score to the valid range. Prevents a model rounding error (e.g., returning 6) from breaking the aggregation.

---

### Dependencies (Phase 2)

No new dependencies. The eval suite is pure Kotlin, using only what Phase 1 already provides. Test cases are loaded from `evals/testcases/*.json` files at runtime.

### Properties (Phase 2)

No new properties. The eval runner reads `ANTHROPIC_API_KEY`, `GITHUB_TOKEN` from environment variables directly (it runs without a Spring context).

### How to run

```bash
./gradlew evalRun
# or with mode:
EVAL_MODE=agent ./gradlew evalRun
EVAL_MODE=both  ./gradlew evalRun
```

Report appears in `evals/runs/eval_YYYYMMDD_HHmmss.md`.

---

### Sample input / output

**Test case file** (`evals/testcases/flask.json`):
```json
{
  "id": "flask-patch",
  "repo": "pallets/flask",
  "fromRef": "2.3.0",
  "toRef": "2.3.2",
  "expectedKeyChanges": ["cookie", "session"],
  "notes": "Patch release"
}
```

**Report excerpt:**
```
| Variant   | Det (0-5) | Accuracy | Completeness | Clarity | Cost    |
|-----------|-----------|----------|--------------|---------|---------|
| baseline  | 4.8       | 4.2      | 4.1          | 4.5     | $0.041  |
| concise   | 4.6       | 4.0      | 3.8          | 4.7     | $0.038  |
| detailed  | 4.9       | 4.4      | 4.6          | 4.3     | $0.049  |
```

---

---

## Phase 3 — Observability

### Goal
Make every LLM call visible: what prompt was sent, what came back, how many tokens, what it cost, how long it took. This data goes to two places — the structured application log (JSON) and Langfuse (a self-hosted UI for browsing LLM traces). Tracing failures must never slow down or break a request.

---

### Components

#### `TraceContext.kt` — carries the trace ID across the request

```kotlin
object TraceContext {
    const val TRACE_ID = "trace_id"
    const val REPO_KEY = "repo"

    fun newTraceId(): String = UUID.randomUUID().toString()

    fun set(traceId: String, repo: String? = null) {
        MDC.put(TRACE_ID, traceId)
        if (repo != null) MDC.put(REPO_KEY, repo)
    }

    fun get(): String? = MDC.get(TRACE_ID)

    fun clear() {
        MDC.remove(TRACE_ID)
        MDC.remove(REPO_KEY)
    }
}
```

**Role:** A thread-local store for the current request's trace ID. Uses SLF4J's MDC (Mapped Diagnostic Context), which is a standard logging mechanism. Any value you put into MDC automatically appears in every log line on the same thread — without you passing it through every method call. The controller calls `TraceContext.set(...)` at the start of the request and `TraceContext.clear()` in the `finally` block at the end.

**Notable lines:**
- `object TraceContext` — Kotlin singleton (`object`). There's one instance for the whole application, but the data inside (MDC) is thread-local, so different request threads don't interfere with each other.
- `MDC.put(TRACE_ID, traceId)` — once set, this trace ID appears in every log line written on this thread: service logs, repository logs, even Spring framework internals. Zero instrumentation needed downstream.

---

#### `LangfuseClient.kt` — fire-and-forget trace sender

```kotlin
@Component
class LangfuseClient(...) {

    private val queue = LinkedBlockingQueue<List<Map<String, Any?>>>(500)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "langfuse-sender").apply { isDaemon = true }
    }

    @PostConstruct
    fun start() {
        executor.submit(::drain)
    }

    @PreDestroy
    fun stop() {
        executor.shutdownNow()
        executor.awaitTermination(3, TimeUnit.SECONDS)
    }

    fun sendGeneration(traceId: String, spanId: String, name: String, model: String,
                       systemPrompt: String, userPrompt: String, output: String,
                       inputTokens: Long, outputTokens: Long, costUsd: Double,
                       startTime: Instant, endTime: Instant, ...) {
        enqueue(listOf(generationEvent(...)))
    }

    private fun enqueue(events: List<Map<String, Any?>>) {
        if (!enabled) return
        if (!queue.offer(events)) {
            log.warn("Langfuse queue full — dropping {} event(s)", events.size)
        }
    }

    private fun drain() {
        while (!Thread.currentThread().isInterrupted) {
            val batch = queue.poll(5, TimeUnit.SECONDS) ?: continue
            send(batch)
        }
    }

    private fun send(events: List<Map<String, Any?>>) {
        restClient.post()
            .uri("/api/public/ingestion")
            .body(mapOf("batch" to events))
            .retrieve()
            .toBodilessEntity()
    }
}
```

**Role:** Sends LLM trace data to Langfuse's REST ingestion API. Uses a producer-consumer pattern: the request thread is the producer (calls `enqueue`), a background daemon thread is the consumer (calls `drain` → `send`). The request thread never waits for the HTTP call to Langfuse to complete.

**Notable lines:**
- `LinkedBlockingQueue<...>(500)` — bounded queue. If Langfuse is down and events pile up, the queue fills to 500 and then `queue.offer(events)` returns `false` (non-blocking). New events are dropped with a warning. The queue being *bounded* is the key — an unbounded queue would grow forever if Langfuse went down, eventually causing an out-of-memory error.
- `.apply { isDaemon = true }` — marks the background thread as a daemon thread. This means the JVM can shut down normally even if this thread is still running. Without `isDaemon = true`, a blocked background thread could prevent the application from shutting down.
- `@PostConstruct fun start()` / `@PreDestroy fun stop()` — Spring lifecycle hooks. The drain thread starts when the bean is created and shuts down cleanly when the application stops.

---

#### `TracedAnthropicClient.kt` — the decorator

```kotlin
@Primary
@Component
class TracedAnthropicClient(
    private val delegate: AnthropicClientImpl,
    private val langfuse: LangfuseClient
) : AnthropicClientInterface {

    override fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse {
        val traceId = TraceContext.get() ?: UUID.randomUUID().toString()
        val spanId  = UUID.randomUUID().toString()
        val startTime = Instant.now()

        return try {
            val response = delegate.generate(systemPrompt, userPrompt, model)

            log.info("llm-call",
                kv("trace_id",     traceId),
                kv("span_id",      spanId),
                kv("model",        model),
                kv("input_tokens", response.inputTokens),
                kv("output_tokens",response.outputTokens),
                kv("cost_usd",     response.costUsd),
                kv("latency_ms",   response.latencyMs),
                kv("status",       "ok")
            )

            langfuse.sendGeneration(traceId, spanId, "llm-generate", model,
                systemPrompt, userPrompt, response.text,
                response.inputTokens, response.outputTokens, response.costUsd,
                startTime, Instant.now())

            response
        } catch (e: Exception) {
            log.error("llm-call-error", kv("trace_id", traceId), kv("status", "error"), ...)
            throw e
        }
    }
}
```

**Role:** A wrapper around `AnthropicClientImpl` that adds logging and Langfuse tracing. The key pattern is `@Primary` — Spring sees two beans that implement `AnthropicClientInterface` (this one and `AnthropicClientImpl`). `@Primary` tells Spring to always inject `TracedAnthropicClient`. All the service code that injects `AnthropicClientInterface` automatically gets the tracing version. Nothing else in the codebase needed to change.

**Notable lines:**
- `private val delegate: AnthropicClientImpl` — note the *concrete* type, not the interface. If this took `AnthropicClientInterface`, Spring would inject `TracedAnthropicClient` into itself (circular dependency). Taking the concrete type bypasses the `@Primary` selection and gets the real implementation directly.
- `kv("trace_id", traceId)` — `kv` is from `logstash-logback-encoder`. It adds structured key-value pairs to the JSON log line. Without this, the trace_id would just be embedded in a string and you couldn't filter by it in a log aggregator.
- `TraceContext.get() ?: UUID.randomUUID().toString()` — if there's no trace ID in MDC (for example when the eval runner calls the service directly without going through the controller), generate a throwaway ID. This means tracing works even outside the HTTP request flow.

---

### Dependencies (Phase 3)

```kotlin
implementation("net.logstash.logback:logstash-logback-encoder:8.1")
```

Logstash encoder — converts log output to JSON format and allows `kv()` structured key-value pairs.

### Properties (Phase 3)

```properties
langfuse.base-url=${LANGFUSE_BASE_URL:http://localhost:3001}
langfuse.public-key=${LANGFUSE_PUBLIC_KEY:pk-lf-placeholder}
langfuse.secret-key=${LANGFUSE_SECRET_KEY:sk-lf-placeholder}
langfuse.enabled=${LANGFUSE_ENABLED:true}
```

The `:placeholder` default values mean the app starts and runs normally even without Langfuse configured — important for local dev and CI.

---

### Sample log output (JSON, one line per LLM call)

```json
{
  "@timestamp": "2026-05-17T11:10:54.80+01:00",
  "message": "llm-call",
  "trace_id": "8671cb86-41e3-4380-8eed-8280e7e8868d",
  "span_id": "f4a3b901-...",
  "model": "claude-sonnet-4-5",
  "input_tokens": 1243,
  "output_tokens": 312,
  "cost_usd": 0.00841,
  "latency_ms": 4823,
  "status": "ok",
  "repo": "pallets/flask"
}
```

---

---

## Phase 4 — Agent Layer

### Goal
Replace the single "do everything in one prompt" approach with a pipeline of five focused steps. Each step does one job: fetch commits, classify them, filter noise, draft the notes, review the draft. This gives better output quality (each step gets a cleaner input) and lower cost (cheap Haiku model for simple steps, expensive Sonnet only for drafting).

---

### Components

#### `ReleaseNotesState.kt` — the shared data container

```kotlin
class ReleaseNotesState(data: Map<String, Any>) : AgentState(data) {

    val repo: String
        get() = value<String>("repo").orElseThrow { IllegalStateException("repo missing") }

    val commits: List<CommitInfo>
        get() = value<List<CommitInfo>>("commits").orElse(emptyList())

    val classifiedCommits: List<ClassifiedCommit>
        get() = value<List<ClassifiedCommit>>("classifiedCommits").orElse(emptyList())

    val filteredCommits: List<ClassifiedCommit>
        get() = value<List<ClassifiedCommit>>("filteredCommits").orElse(emptyList())

    val releaseNotes: String
        get() = value<String>("releaseNotes").orElse("")

    val totalCostUsd: Double
        get() = value<Double>("totalCostUsd").orElse(0.0)

    // ... totalInputTokens, totalOutputTokens, totalLatencyMs
}
```

**Role:** The state object that flows through all five nodes. LangGraph4j stores state internally as `Map<String, Any>`. This class wraps that map with typed properties so node code can write `state.commits` instead of `state.value<List<CommitInfo>>("commits")`. Each node only *adds* to the state (returns a delta map), never touches existing fields — like a Redux store.

**Notable lines:**
- `AgentState(data)` — the LangGraph4j base class. It handles all the map merging between nodes. Your class just inherits from it and adds the typed accessors.
- Every property uses `.orElse(emptyList())` or `.orElse(0.0)` — safe defaults. If a node hasn't run yet, reading its output returns a sensible empty value rather than throwing.

---

#### `FetchNode.kt` — pull commits from GitHub

```kotlin
class FetchNode(private val fetcher: GitHubCommitFetcher) : NodeAction<ReleaseNotesState> {
    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        if (state.commits.isNotEmpty()) {
            log.info("[FetchNode] {} commits already in state — skipping GitHub fetch", state.commits.size)
            return emptyMap()
        }
        val commits = fetcher.fetchCommits(state.repo, state.fromRef, state.toRef)
        return mapOf("commits" to commits)
    }
}
```

**Role:** Node 1. Fetches commits from GitHub and adds them to state. Nothing clever — pure I/O.

**Notable line:** `if (state.commits.isNotEmpty()) return emptyMap()` — the eval runner pre-loads commits into state to avoid re-fetching the same repo 3 times (once per prompt variant). This check makes FetchNode skip the GitHub call when commits are already there. The node returns `emptyMap()` meaning "I changed nothing".

---

#### `ClassifyNode.kt` — label every commit

```kotlin
private const val CLASSIFY_MODEL = "claude-haiku-4-5"

class ClassifyNode(private val llm: AnthropicClientInterface) : NodeAction<ReleaseNotesState> {
    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val commitList = state.commits.joinToString("\n") { "- ${it.sha.take(8)} ${it.message.lines().first()}" }
        val userPrompt = "Classify these commits:\n$commitList"
        val response = llm.generate(SYSTEM_PROMPT, userPrompt, CLASSIFY_MODEL)

        val classified = parseClassifications(response.text, state.commits)
        return mapOf("classifiedCommits" to classified, "totalCostUsd" to state.totalCostUsd + response.costUsd, ...)
    }

    private fun parseClassifications(json: String, commits: List<CommitInfo>): List<ClassifiedCommit> {
        val bySha = commits.associateBy { it.sha.take(8) }
        // parse JSON array, match by sha8
        // fallback: any commit the model didn't return → CHORE
        commits.filter { it.sha.take(8) !in covered }.forEach { result += ClassifiedCommit(it, CommitCategory.CHORE) }
        return result
    }
}
```

**Role:** Node 2. Sends the full commit list to Claude Haiku in one batch call and gets back a JSON array labelling each commit as FEATURE, BUGFIX, BREAKING, PERF, DOCS, or CHORE. Uses Haiku because classification is pattern matching — Sonnet adds cost but not quality here.

**Notable lines:**
- One batch call for all commits — not one call per commit. For 100 commits, one call vs 100 calls is the difference between 1 second and 100 seconds.
- The fallback: any commit the model didn't classify defaults to CHORE. This means partial JSON responses or model errors don't cause crashes — they just label the missed commits conservatively.

---

#### `FilterNode.kt` — drop the noise

```kotlin
class FilterNode : NodeAction<ReleaseNotesState> {
    private val noisePatterns = listOf(
        Regex("^Merge (pull request|branch|remote)", RegexOption.IGNORE_CASE),
        Regex("^bump version", RegexOption.IGNORE_CASE),
        Regex("^chore(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        Regex("^ci(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        // ...
    )

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val filtered = state.classifiedCommits.filter { cc ->
            if (cc.category == CommitCategory.CHORE) return@filter false
            val firstLine = cc.commit.message.lines().first()
            noisePatterns.none { it.containsMatchIn(firstLine) }
        }
        return mapOf("filteredCommits" to filtered)
    }
}
```

**Role:** Node 3. Removes commits that add noise to the release notes — merge commits, version bumps, CI changes. No LLM call — pure regex matching. This is intentional: LLMs are expensive and slow; deterministic rules are free and instant.

**Notable lines:**
- Two-layer filter: first drop anything ClassifyNode labelled CHORE, then double-check with regex patterns. The LLM might miss an obvious merge commit or CI fix. The regex catches those cases.
- The regex patterns match Conventional Commit format (`chore:`, `ci:`, `build:`) as well as plain-English patterns (`Merge pull request`, `bump version`).

---

#### `DraftNode.kt` — write the actual release notes

```kotlin
private const val DRAFT_MODEL = "claude-sonnet-4-5"

class DraftNode(
    private val llm: AnthropicClientInterface,
    private val rag: RagService? = null,
    private val modelRouter: ModelRouter? = null
) : NodeAction<ReleaseNotesState> {

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val draftModel = modelRouter?.selectModel(state.filteredCommits.size) ?: DRAFT_MODEL

        val commitListText = state.filteredCommits.joinToString("\n") { ... }
        val examples = rag?.retrieveSimilar(commitListText, k = 3) ?: emptyList()

        val userPrompt = buildPrompt(state.repo, state.fromRef, state.toRef,
                                     state.filteredCommits, examples.map { it.releaseNotes })
        val response = llm.generate(SYSTEM_PROMPT, userPrompt, draftModel)

        return mapOf("releaseNotes" to response.text, "totalCostUsd" to state.totalCostUsd + response.costUsd, ...)
    }

    private fun buildPrompt(..., styleExamples: List<String>): String {
        // Group commits by category (FEATURE, BUGFIX, etc.)
        val sections = byCategory.entries.joinToString("\n\n") { (cat, items) ->
            "[${cat.name}]\n${items.joinToString("\n") { "- ${it.commit.sha.take(8)} ..." }}"
        }

        val examplesBlock = if (styleExamples.isNotEmpty()) {
            styleExamples.mapIndexed { i, ex ->
                "--- Example ${i + 1} ---\n${ex.take(600)}"
            }.joinToString("\n\n")
        } else ""

        return "Repo: $repo\nRange: $fromRef → $toRef\n...\n$sections\n$examplesBlock\nGenerate release notes."
    }
}
```

**Role:** Node 4. The most important node. Writes the release notes from the pre-sorted, pre-filtered commit list. Sonnet is used here because this is the step that directly affects what the user sees. Receives the filtered commits already grouped by category, so the prompt is structured and easier for the model to work with.

**Notable lines:**
- Commits are grouped by category before being put in the prompt. The model sees `[FEATURE]\n- abc1234 add dark mode` rather than a flat list. Pre-sorting the input improves output organisation.
- `rag?.retrieveSimilar(...)` — if the RAG service is available, retrieve the 3 most similar past releases and inject them as style examples. Added in Phase 5. The `?.` means this is silently skipped in the eval runner where RAG isn't available.
- `ex.take(600)` — truncate each example to 600 characters. Three full release notes could be thousands of tokens. Truncating keeps the prompt size manageable while still conveying the style.

---

#### `ReviewNode.kt` — self-check pass

```kotlin
private const val REVIEW_MODEL = "claude-haiku-4-5"

class ReviewNode(private val llm: AnthropicClientInterface) : NodeAction<ReleaseNotesState> {
    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val commitSummary = state.filteredCommits.take(80)
            .joinToString("\n") { "- [${it.category}] ${it.commit.sha.take(8)} ${it.commit.message.lines().first()}" }

        val userPrompt = "Original commits:\n$commitSummary\n\nCurrent draft:\n${state.releaseNotes}\n\nReview and return final notes."
        val response = llm.generate(SYSTEM_PROMPT, userPrompt, REVIEW_MODEL)

        return mapOf("releaseNotes" to response.text, "totalCostUsd" to state.totalCostUsd + response.costUsd, ...)
    }
}
```

**Role:** Node 5. A cheap pass using Haiku to check that the draft covers all meaningful commits. If something was missed, ReviewNode adds it. If the draft is complete, it returns it unchanged.

**Notable line:** `.take(80)` — caps context at 80 commits. If DraftNode covered 80 commits it covered them well enough. Sending all 200 classified commits to ReviewNode would be expensive and exceed the judge's useful attention span.

---

#### `ReleaseNotesGraph.kt` — wires the nodes together

```kotlin
@Component
class ReleaseNotesGraph(
    private val fetcher: GitHubCommitFetcher,
    private val llm: AnthropicClientInterface,
    private val ragService: RagService? = null,
    private val modelRouter: ModelRouter? = null
) {
    fun build(): StateGraph<ReleaseNotesState> {
        return StateGraph(::ReleaseNotesState)
            .addNode("fetch",    node_async(FetchNode(fetcher)))
            .addNode("classify", node_async(ClassifyNode(llm)))
            .addNode("filter",   node_async(FilterNode()))
            .addNode("draft",    node_async(DraftNode(llm, ragService, modelRouter)))
            .addNode("review",   node_async(ReviewNode(llm)))
            .addEdge(START, "fetch")
            .addEdge("fetch",    "classify")
            .addEdge("classify", "filter")
            .addEdge("filter",   "draft")
            .addEdge("draft",    "review")
            .addEdge("review",   END)
    }
}
```

**Role:** The graph definition. Creates each node, connects them in order with edges, returns a compiled graph. This is the only file that knows about the pipeline structure. If you wanted to add a node or change the order, this is the only file you'd change.

**Notable lines:**
- `node_async(syncNode)` — LangGraph4j 1.5.x requires `AsyncNodeAction` for `addNode`. `node_async()` is a static helper that wraps a synchronous `NodeAction` in a `CompletableFuture.completedFuture`. Not obvious from the docs — discovered by reading the JAR bytecode with `javap`.
- `ragService: RagService? = null` — nullable with a default of `null`. This means the eval runner can construct `ReleaseNotesGraph(fetcher, llm)` without a Spring context or database and the graph still works. The RAG features are simply skipped.

---

### Dependencies (Phase 4)

```kotlin
implementation("org.bsc.langgraph4j:langgraph4j-core:1.5.14")
```

### Properties (Phase 4)

No new properties. Uses `app.model` from Phase 1.

---

### Sample input / output (agent mode)

**Request:**
```bash
curl -X POST "http://localhost:8080/api/v1/generate?mode=agent" \
  -d '{"repo":"pallets/flask","fromRef":"2.3.0","toRef":"2.3.2"}'
```

**Log output (showing each node):**
```
[FetchNode]    Fetched 15 commits
[ClassifyNode] Classified: 0 feature, 3 bugfix, 0 breaking, 0 perf, 1 docs, 11 chore
[FilterNode]   15 → 4 commits after filtering (11 dropped as noise)
[DraftNode]    RAG injecting 3 style examples (similarities: 0.772, 0.349, 0.316)
[ReviewNode]   Review complete. Total cost so far: $0.0012
```

---

---

## Phase 5 — RAG (Retrieval-Augmented Generation)

### Goal
Make the output style consistent across different repos. Without RAG, every generation is independent — the model picks its own format each time. With RAG, the system finds the 3 most similar past releases, injects them into the prompt as examples, and the model follows the established pattern. The store grows automatically — every new generation adds to it.

---

### Components

#### `EmbeddingClient.kt` — the interface

```kotlin
interface EmbeddingClient {
    // Returns a dense float vector for the given text.
    // Dimension depends on the active implementation (1024 for Voyage AI voyage-3).
    fun embed(text: String): FloatArray
}
```

**Role:** A single-method interface: give me text, get back a vector. All RAG components depend on this interface, not on a specific provider. This is what made switching from OpenAI to Voyage AI a three-line change.

---

#### `VoyageAiEmbeddingClient.kt` — the real embedding call

```kotlin
@Component
class VoyageAiEmbeddingClient(
    @Value("\${voyage.api-key}") private val apiKey: String
) : EmbeddingClient {

    private val client: RestClient = RestClient.builder()
        .baseUrl("https://api.voyageai.com")
        .defaultHeader("Authorization", "Bearer $apiKey")
        .build()

    override fun embed(text: String): FloatArray {
        val truncated = text.take(8000)
        val response = client.post()
            .uri("/v1/embeddings")
            .body(mapOf("model" to "voyage-3", "input" to listOf(truncated)))
            .retrieve()
            .body(EmbeddingResponse::class.java)
            ?: error("Voyage AI returned null response")

        return response.data.first().embedding.toFloatArray()
    }

    data class EmbeddingResponse(val data: List<EmbeddingData>)
    data class EmbeddingData(val embedding: List<Float>)
}
```

**Role:** Calls Voyage AI's embedding API and returns a 1024-dimensional float array. Uses `voyage-3` model — Anthropic-recommended, free tier (200M tokens/month), competitive with OpenAI's `text-embedding-3-small` on benchmarks.

**Notable lines:**
- `text.take(8000)` — truncate input. Voyage AI's context window is 32K tokens, but release note prompts rarely exceed 8000 characters. Truncating prevents accidental large requests.
- `listOf(truncated)` — the API takes a list of strings (batch embedding). We send a list with one item. This matches the API shape while keeping the code simple.
- The response DTOs are private `data class` inside the same file — they're implementation details of this client and nothing outside needs to see them.

---

#### `ExampleStore.kt` — pgvector queries

```kotlin
@Repository
@DependsOn("flyway")
class ExampleStore(private val jdbc: JdbcTemplate) {

    fun save(example: ReleaseNotesExample, embedding: FloatArray) {
        val vectorLiteral = embedding.joinToString(",", "[", "]")
        jdbc.update("""
            INSERT INTO release_notes_examples (repo, from_ref, to_ref, release_notes, embedding)
            VALUES (?, ?, ?, ?, ?::vector)
            ON CONFLICT DO NOTHING
        """.trimIndent(),
            example.repo, example.fromRef, example.toRef, example.releaseNotes, vectorLiteral)
    }

    fun findSimilar(queryEmbedding: FloatArray, k: Int = 3): List<ReleaseNotesExample> {
        val vectorLiteral = queryEmbedding.joinToString(",", "[", "]")
        return jdbc.query("""
            SELECT repo, from_ref, to_ref, release_notes,
                   1 - (embedding <=> ?::vector) AS similarity
            FROM release_notes_examples
            ORDER BY embedding <=> ?::vector
            LIMIT ?
        """.trimIndent(),
            { rs, _ -> ReleaseNotesExample(
                repo = rs.getString("repo"),
                fromRef = rs.getString("from_ref"),
                toRef = rs.getString("to_ref"),
                releaseNotes = rs.getString("release_notes"),
                similarity = rs.getDouble("similarity")
            )},
            vectorLiteral, vectorLiteral, k)
    }
}
```

**Role:** All SQL interactions with the `release_notes_examples` table. Saves new examples and finds the top-k most similar ones by cosine distance.

**Notable lines:**
- `@DependsOn("flyway")` — Spring Boot 4 dropped Flyway auto-configuration. The explicit `@Bean fun flyway()` in `FlywayConfig` means Spring doesn't automatically know this bean needs the migration to have run first. `@DependsOn` enforces that ordering.
- `?::vector` — pgvector requires the cast `::vector` to tell Postgres to treat the string literal as a vector type. JPA can't do this without custom type converters. `JdbcTemplate` with raw SQL handles it in one line.
- `1 - (embedding <=> ?::vector) AS similarity` — the `<=>` operator is pgvector's *cosine distance* (0 = identical, 1 = opposite). Subtracting from 1 converts it to *cosine similarity* (1 = identical, 0 = unrelated). The ORDER BY keeps the distance form (lower is better) for sorting, but we return the similarity form for human readability.

---

#### `RagService.kt` — orchestrates store and retrieve

```kotlin
@Service
class RagService(
    private val embeddingClient: EmbeddingClient,
    private val store: ExampleStore
) {
    fun store(repo: String, fromRef: String, toRef: String, releaseNotes: String) {
        if (store.existsFor(repo, fromRef, toRef)) return
        val embedding = embeddingClient.embed(releaseNotes)
        store.save(ReleaseNotesExample(repo, fromRef, toRef, releaseNotes), embedding)
    }

    fun retrieveSimilar(queryText: String, k: Int = 3): List<ReleaseNotesExample> {
        if (store.count() == 0) return emptyList()
        val embedding = embeddingClient.embed(queryText)
        return store.findSimilar(embedding, k)
    }
}
```

**Role:** The public API for the RAG system. Two methods: `store` (embed and save a new example) and `retrieveSimilar` (embed the query and find the top-k matches). The service doesn't know about pgvector SQL or Voyage AI HTTP — it delegates to `ExampleStore` and `EmbeddingClient`.

**Notable lines:**
- `if (store.existsFor(repo, fromRef, toRef)) return` — idempotent storage. Running the seeder multiple times or storing the same release twice produces exactly one row. This makes the seeder safe to run on every app restart.
- The query text for retrieval is the *commit list*, not the desired release notes. This finds past releases with *similar changes*, not just similar-sounding output. You want examples that are topically relevant to what you're about to write.

---

#### `RagSeeder.kt` — loads the initial 5 examples

```kotlin
@Component
class RagSeeder(
    private val ragService: RagService,
    @Value("\${rag.seeder.enabled:true}") private val enabled: Boolean
) {
    private val samples = listOf(
        SeedEntry("pallets/flask",               "2.3.0",  "2.3.2",  "flask-2.3.0-to-2.3.2.md"),
        SeedEntry("JetBrains/kotlin",            "v1.9.0", "v1.9.10","kotlin-v1.9.0-to-v1.9.10.md"),
        // ... 5 total
    )

    @PostConstruct
    fun seed() {
        if (!enabled) return
        samples.forEach { entry ->
            val resource = resolver.getResource("classpath:samples/phase1/${entry.filename}")
            ragService.store(entry.repo, entry.fromRef, entry.toRef, resource.readText())
        }
    }
}
```

**Role:** Seeds the vector store on startup with the 5 sample release notes generated in Phase 1. Runs once, is idempotent (if the 5 examples are already there, nothing happens), and can be disabled with `rag.seeder.enabled=false`.

**Notable line:** `@PostConstruct fun seed()` — runs after Spring has finished injecting all dependencies but before the app starts accepting HTTP traffic. This means the RAG store is populated before the first request arrives.

---

#### Flyway migrations

**`V1__create_release_notes_examples.sql`:**
```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS release_notes_examples (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repo        VARCHAR(255) NOT NULL,
    from_ref    VARCHAR(100) NOT NULL,
    to_ref      VARCHAR(100) NOT NULL,
    release_notes TEXT NOT NULL,
    embedding   vector(1536) NOT NULL,   -- updated to 1024 in V2
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_examples_embedding
    ON release_notes_examples
    USING ivfflat (embedding vector_cosine_ops) WITH (lists = 100);
```

**`V2__update_embedding_to_voyage.sql`:**
```sql
-- Switch from OpenAI (1536 dims) to Voyage AI (1024 dims)
DROP TABLE IF EXISTS release_notes_examples;

CREATE TABLE release_notes_examples (
    ...
    embedding vector(1024) NOT NULL,   -- Voyage AI voyage-3
    ...
);
```

**Notable lines:**
- `USING ivfflat (embedding vector_cosine_ops) WITH (lists = 100)` — an IVFFlat index for fast approximate nearest-neighbour search. Without this index, every similarity search scans the entire table. `lists = 100` is the recommended default for tables under ~1 million rows.
- The V2 migration drops and recreates the table. This is safe because V1 never successfully seeded any data (OpenAI was returning quota errors). Dropping is simpler and less error-prone than trying to ALTER the column type.

---

### Dependencies (Phase 5)

```kotlin
implementation("org.springframework.boot:spring-boot-starter-data-jpa")
implementation("org.postgresql:postgresql")
implementation("org.flywaydb:flyway-core")
implementation("org.flywaydb:flyway-database-postgresql")
```

- `flyway-database-postgresql` — Flyway 10+ split PostgreSQL support into a separate module. Without this, Flyway starts but can't connect to Postgres.

### Properties (Phase 5)

```properties
spring.datasource.url=jdbc:postgresql://localhost:5432/release_notes
spring.datasource.username=release_notes
spring.datasource.password=release_notes
spring.datasource.driver-class-name=org.postgresql.Driver
spring.jpa.hibernate.ddl-auto=none

voyage.api-key=${VOYAGE_API_KEY:voy-placeholder}
rag.seeder.enabled=true
```

---

### Sample log output (showing RAG working)

```
RAG store has 0 examples — seeding Phase 1 samples
Stored RAG example for pallets/flask 2.3.0→2.3.2 (total: 1)
...
RAG seeder complete: 5 examples stored (5 total)

[DraftNode] RAG injecting 3 style examples (similarities: 0.772, 0.349, 0.316)
```

The similarity scores mean: the first retrieved example is very similar to the current commit list (0.772), the next two are less similar. As the corpus grows, all three scores will improve.

---

---

## Phase 6 — Cost and Latency Optimisations

### Goal
Make the system cheaper and faster, and prove it with numbers. Three optimisations: use a cheaper model for small repos (cost), cache embedding results (latency), cache full responses for repeated requests (both). Every optimisation has a before and after measurement.

---

### Components

#### `ModelRouter.kt` — pick the cheapest appropriate model

```kotlin
@Component
class ModelRouter(
    @Value("\${app.model.routing.enabled:true}")          val enabled: Boolean,
    @Value("\${app.model.routing.small-repo-threshold:25}") val threshold: Int,
    @Value("\${app.model:claude-sonnet-4-5}")              val defaultModel: String
) {
    companion object {
        const val CHEAP_MODEL = "claude-haiku-4-5"
    }

    fun selectModel(commitCount: Int): String {
        if (!enabled) return defaultModel
        val model = if (commitCount <= threshold) CHEAP_MODEL else defaultModel
        log.debug("ModelRouter: {} commits → {}", commitCount, model)
        return model
    }

    fun isCheapModel(model: String) = model == CHEAP_MODEL
}
```

**Role:** Decides which model to use based on commit count. Small repos (≤ 25 commits) get Haiku ($0.80/$4 per million tokens). Larger repos get Sonnet ($3/$15 per million tokens). Haiku is roughly 4x cheaper and fast enough for simple patch releases. The threshold and enabled flag are in `application.properties` so they can be tuned without code changes.

**Notable lines:**
- `val threshold: Int` is a `val` (immutable). Once the bean is created at startup the threshold doesn't change. This means no locking or thread-safety concerns when `selectModel` is called from concurrent requests.
- `isCheapModel(model: String)` is used by the benchmark runner to label results correctly in reports.

---

#### `CachingEmbeddingClient.kt` — remember embeddings

```kotlin
@Primary
@Component
class CachingEmbeddingClient(
    private val delegate: VoyageAiEmbeddingClient
) : EmbeddingClient {

    private val cache: MutableMap<String, FloatArray> = Collections.synchronizedMap(
        object : LinkedHashMap<String, FloatArray>(512, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, FloatArray>): Boolean = size > 500
        }
    )

    override fun embed(text: String): FloatArray {
        val key = sha256(text)
        val cached = cache[key]
        if (cached != null) {
            log.debug("Embedding cache HIT  (size={})", cache.size)
            return cached
        }
        log.info("Embedding cache MISS — calling Voyage AI ({} chars)", text.length)
        val start  = System.currentTimeMillis()
        val result = delegate.embed(text)
        log.info("Embedding fetched in {}ms — caching (size={})", System.currentTimeMillis() - start, cache.size + 1)
        cache[key] = result
        return result
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
```

**Role:** Wraps `VoyageAiEmbeddingClient` with an in-memory LRU cache. The same commit list text always produces the same embedding, so the second call to embed the same text is instant. This `@Primary` annotation replaces the `@Primary` that was previously on `VoyageAiEmbeddingClient` — Spring injects this wrapper wherever `EmbeddingClient` is needed.

**Notable lines:**
- `object : LinkedHashMap<String, FloatArray>(512, 0.75f, true)` — the `true` third parameter makes `LinkedHashMap` track access order (LRU) rather than insertion order. `removeEldestEntry` evicts the least-recently-used entry once the size exceeds 500.
- `Collections.synchronizedMap(...)` — wraps the LinkedHashMap in a thread-safe wrapper. Multiple request threads call `embed` concurrently; without synchronisation, two threads could both get a cache miss and both call Voyage AI for the same text.
- `sha256(text)` — using a SHA-256 hash as the cache key. Using `text.hashCode()` (Java's 32-bit hash) has a non-trivial collision probability for large inputs. SHA-256 is collision-resistant.

---

#### `CacheConfig.kt` — configure the Caffeine response cache

```kotlin
@Configuration
class CacheConfig {

    @Bean
    fun cacheManager(): SimpleCacheManager {
        val releaseNotesCache = CaffeineCache(
            "releaseNotes",
            Caffeine.newBuilder()
                .maximumSize(500)
                .expireAfterWrite(4, TimeUnit.HOURS)
                .recordStats()
                .build()
        )
        return SimpleCacheManager().also { it.setCaches(listOf(releaseNotesCache)) }
    }
}
```

**Role:** Defines the Caffeine cache named `"releaseNotes"`. Any method annotated `@Cacheable("releaseNotes")` stores and retrieves its results here. Maximum 500 entries, TTL 4 hours.

**Notable lines:**
- `.expireAfterWrite(4, TimeUnit.HOURS)` — the TTL. The diff between two fixed Git tags (like `v1.0.0` and `v1.1.0`) never changes. A 4-hour TTL means CI pipelines that hit the same release repeatedly pay zero LLM cost after the first call.
- `.recordStats()` — Caffeine records hit rate, miss rate, load time. These stats are exposed via Spring Actuator at `/actuator/caches` so you can monitor cache effectiveness in production.

---

### Where `@Cacheable` is used

In `NaiveReleaseNotesService`:
```kotlin
@Cacheable("releaseNotes", key = "#repo + ':' + #fromRef + ':' + #toRef")
fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse { ... }
```

In `AgentReleaseNotesService`:
```kotlin
@Cacheable("releaseNotes", key = "'agent:' + #repo + ':' + #fromRef + ':' + #toRef")
fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse { ... }
```

The `'agent:'` prefix prevents naive and agent results from sharing a cache slot — their outputs are different even for the same repo/range.

---

### `Phase6BenchmarkRunner.kt` — measures everything

The benchmark runner is a standalone main function (no Spring context). It:
1. Pre-fetches commits for the 5 Phase 1 repos from GitHub
2. Calculates routed vs unrouted cost using Phase 1 token counts and the correct price per model
3. Embeds the same text twice through `CachingEmbeddingClient` to show cache miss vs hit timing
4. Runs one real LLM call (flask, cheapest repo) and demonstrates a cache hit replay at 0ms

Run with: `./gradlew benchmarkRun`

---

### Dependencies (Phase 6)

```kotlin
implementation("org.springframework.boot:spring-boot-starter-cache")
implementation("com.github.ben-manes.caffeine:caffeine")
```

### Properties (Phase 6)

```properties
app.model.routing.enabled=true
app.model.routing.small-repo-threshold=25
```

---

### Benchmark results

| Optimisation | Before | After | Improvement |
|---|---|---|---|
| Model routing — flask (15 commits) | $0.0029 (sonnet) | $0.0008 (haiku) | **74% cheaper** |
| Embedding cache — 2nd call same text | 448 ms | 1 ms | **448× faster** |
| Response cache — 2nd request same range | 2091 ms | 0 ms | **∞× faster, $0** |

---

---

## Phase 7 — Polish

### Goal
Make the project presentable to anyone who isn't you. An interviewer opening the repo should understand what was built, why it matters, and how to run it — without reading the code.

### Deliverables

| File | Purpose |
|---|---|
| `README.md` | Public face of the repo. Architecture diagram, 7-phase table, benchmark numbers, running instructions, engineering decision log. |
| `BLOG_POST.md` | Full write-up of the project — what was built and why. Ready to publish on dev.to or a personal blog. Covers all 7 phases and the key decisions. |
| `LOOM_SCRIPT.md` | Step-by-step script for a 5-minute Loom recording. Setup checklist, exact curl commands, what to say in each section, tips for a clean recording. |

No code in Phase 7. The entire phase is communication — explaining work that already exists.

---

*End of guide.*
