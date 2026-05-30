# Build a Production-Grade AI Release Notes Generator from Scratch

### A step-by-step tutorial for developers learning Applied AI Engineering

---

Have you ever shipped code and then had to sit down and write "what changed" for your team or users? It's boring. The information is already there in your git history. An AI should be able to do this for you.

In this tutorial, we will build exactly that — a backend service that reads your GitHub commits and writes polished release notes using Claude AI. But more importantly, we will build it the way a production engineer builds it: with tests, cost tracking, observability, and measurable quality.

By the end of this tutorial you will have built:
- A working API that generates release notes for any GitHub repo
- An evaluation system that scores the quality of every output
- Full observability — you can see every AI call, what it cost, and how long it took
- A 5-step AI agent pipeline
- A RAG system that keeps the style consistent over time
- Three performance optimisations with real numbers proving they work

We will build it in 7 phases. Each phase adds one layer. Nothing is added before it is needed.

---

## The one idea to hold onto

If you remember nothing else, remember this: **an AI feature is mostly normal software with one unusual part in the middle.**

That unusual part is a call to a model — you send it text, it sends text back. Everything around it (fetching data, validating input, measuring quality, tracking cost, logging, caching) is ordinary engineering you already know how to do.

People new to AI get nervous because they think the whole thing is mysterious. It isn't. The model is a single function call. The skill of an *applied AI engineer* is not the model — it's everything you build around that one call to make it reliable, measurable, cheap, and fast. That is exactly what these 7 phases teach.

Here is the whole system on one page. Don't worry about the words you don't recognise yet — we define every one of them as we go.

```
                 ┌─────────────────────────────────────────────┐
   HTTP request  │  Your service                                │
  ───────────────▶                                              │
  "flask 2.3.0    │   1. Fetch commits from GitHub              │
   → 2.3.2"       │   2. Send them to Claude (the model)  ◀──── the one unusual part
                  │   3. Get release notes back                 │
                  │                                              │
                  │   Wrapped around that call:                 │
                  │   • cost + token tracking   (Phase 1)       │
                  │   • quality scoring         (Phase 2)       │
                  │   • tracing / logging       (Phase 3)       │
                  │   • multi-step agent        (Phase 4)       │
                  │   • style memory (RAG)      (Phase 5)       │
                  │   • caching + routing       (Phase 6)       │
   Markdown       │                                              │
  ◀───────────────                                              │
   release notes  └─────────────────────────────────────────────┘
```

## How to read this tutorial

- **Type the code yourself.** Don't copy-paste blindly. Typing forces you to read each line, and reading is where the learning happens.
- **Run each phase before moving on.** Every phase ends with a command to run and an expected output. If it doesn't work, fix it before continuing — Phase 4 builds on Phase 3, and so on.
- **The grey "Why?" notes are the important part.** Anyone can write code. Understanding *why* a line exists is what makes you good. Read those notes twice.
- **You do not need to understand a concept before you use it.** We introduce each idea the moment you first need it, with a plain-English analogy, then you see it in working code.

## What this will cost you (time and money)

- **Time:** A focused weekend. Each phase is 1–2 hours. You can stop after any phase and have something that works.
- **Money:** Under **$1** of Anthropic credits for the whole tutorial, including re-runs. The embedding and GitHub APIs we use have free tiers. We track the cost of every single call so you always know where you stand — that habit is part of the lesson.

---

## Before you start — what you need to know

This tutorial is written for developers who:
- Can write basic code in any language (we use Kotlin, but the concepts apply everywhere)
- Have heard of APIs and REST endpoints
- Are curious about AI but haven't built anything with it yet

You do NOT need to know:
- Kotlin deeply (the code is explained line by line)
- Anything about AI, embeddings, agents, or RAG (we explain each concept the first time it appears)
- Spring Boot (we explain what we need as we go)

---

## What you need installed

Before writing any code, get these set up:

**Java 17**
```bash
java -version
# You want: java version "17.x.x"
```
If you don't have it, download it from https://adoptium.net

**Docker**
We use Docker to run a database (Postgres) and an observability tool (Langfuse) locally. Download from https://docker.com.

**API Keys — three of them**

| Key | Where to get it | Cost |
|---|---|---|
| `ANTHROPIC_API_KEY` | console.anthropic.com | Pay-as-you-go. This whole tutorial costs less than $1 |
| `GITHUB_TOKEN` | github.com → Settings → Developer settings → Personal access tokens | Free |
| `VOYAGE_API_KEY` | voyageai.com → Sign up → API Keys | Free (200M tokens/month) |

Create a file called `.env` in your project folder and add your keys:
```
ANTHROPIC_API_KEY=sk-ant-your-key-here
GITHUB_TOKEN=ghp_your-token-here
VOYAGE_API_KEY=pa-your-key-here
```

---

## Project setup

Create the project. Go to https://start.spring.io and configure:
- Project: Gradle - Kotlin
- Language: Kotlin
- Spring Boot: 4.0.x
- Java: 17
- Dependencies: Spring Web, Validation, Actuator

Download and unzip it. Open it in your editor (IntelliJ works best for Kotlin).

Your `build.gradle.kts` should look like this. These are all the dependencies we'll need across all 7 phases — add them all now so you don't have to keep coming back:

```kotlin
plugins {
    kotlin("jvm") version "2.2.21"
    kotlin("plugin.spring") version "2.2.21"
    id("org.springframework.boot") version "4.0.6"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.yourname"
version = "0.0.1-SNAPSHOT"

java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }

repositories { mavenCentral() }

dependencies {
    // Spring Boot
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-cache")

    // Kotlin
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")

    // Anthropic SDK — talks to Claude
    implementation("com.anthropic:anthropic-java:2.26.0")

    // LangGraph4j — agent orchestration (Phase 4)
    implementation("org.bsc.langgraph4j:langgraph4j-core:1.5.14")

    // Database — Postgres + pgvector (Phase 5)
    implementation("org.postgresql:postgresql")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")

    // Caching (Phase 6)
    implementation("com.github.ben-manes.caffeine:caffeine")

    // Structured logging
    implementation("net.logstash.logback:logstash-logback-encoder:8.1")

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
    }
}

tasks.withType<Test> { useJUnitPlatform() }

// Tell Spring Boot which class has the main() function
// (needed when you later add a second main() for the eval runner)
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    mainClass.set("com.yourname.releasenotegenerator.ReleaseNoteGeneratorApplicationKt")
}
tasks.named<JavaExec>("bootRun") {
    mainClass.set("com.yourname.releasenotegenerator.ReleaseNoteGeneratorApplicationKt")
}
```

Create your `application.properties` file at `src/main/resources/application.properties`:

```properties
spring.application.name=ReleaseNoteGenerator

# API Keys — read from environment variables
anthropic.api-key=${ANTHROPIC_API_KEY}
github.token=${GITHUB_TOKEN}
voyage.api-key=${VOYAGE_API_KEY:voy-placeholder}

# Which model to use by default
app.model=claude-sonnet-4-5

# Database (Phase 5 — add these now, they won't cause errors until Phase 5)
spring.datasource.url=jdbc:postgresql://localhost:5432/release_notes
spring.datasource.username=release_notes
spring.datasource.password=release_notes
spring.datasource.driver-class-name=org.postgresql.Driver
spring.jpa.hibernate.ddl-auto=none

# Phase 5 RAG seeder
rag.seeder.enabled=true

# Phase 6 Model routing
app.model.routing.enabled=true
app.model.routing.small-repo-threshold=25

# Langfuse observability (Phase 3)
langfuse.base-url=${LANGFUSE_BASE_URL:http://localhost:3001}
langfuse.public-key=${LANGFUSE_PUBLIC_KEY:pk-lf-placeholder}
langfuse.secret-key=${LANGFUSE_SECRET_KEY:sk-lf-placeholder}
langfuse.enabled=${LANGFUSE_ENABLED:true}

# Actuator endpoints
management.endpoints.web.exposure.include=health,info
```

Create a `docker-compose.yml` in the root of your project. This starts Postgres and Langfuse:

```yaml
version: '3.8'
services:
  postgres:
    image: pgvector/pgvector:pg16
    environment:
      POSTGRES_DB: release_notes
      POSTGRES_USER: release_notes
      POSTGRES_PASSWORD: release_notes
    ports:
      - "5432:5432"

  langfuse:
    image: langfuse/langfuse:2
    depends_on: [postgres]
    ports:
      - "3001:3000"
    environment:
      DATABASE_URL: postgresql://release_notes:release_notes@postgres:5432/release_notes
      NEXTAUTH_SECRET: mysecret
      SALT: mysalt
      NEXTAUTH_URL: http://localhost:3001
      TELEMETRY_ENABLED: "false"
```

Start the infrastructure:
```bash
docker-compose up -d
```

---

## The words you'll meet — in plain English

Keep this short list nearby. Every term here is explained again in context when it first appears, but it helps to see them all together once before you start. None of them are as scary as they sound.

| Word | What it really means |
|---|---|
| **Model** | The AI. You send it text, it sends text back. In our case, Claude. That's the whole interface. |
| **Prompt** | The text you send the model. Split into two parts (below). |
| **System prompt** | The standing instructions — "you are a technical writer, here's the format." Set once, applies to the whole conversation. Think: the job description you give an employee. |
| **User prompt** | The actual request for this one call — "here are the commits, write the notes." Think: today's specific task. |
| **Token** | How the model counts text. Roughly ¾ of a word. "Hello world" is about 3 tokens. You pay per token, so token count = cost. |
| **Embedding** | A list of numbers that captures the *meaning* of a piece of text. Two texts with similar meaning get similar numbers. Used in Phase 5. |
| **Vector** | Just another word for that list of numbers. "A 1024-dimensional vector" means "a list of 1024 numbers." |
| **RAG** | Retrieval-Augmented Generation. A fancy name for: "before asking the model to write, find relevant examples and show them to it." Phase 5. |
| **Agent** | Splitting one big AI task into several small focused steps, each its own model call. Phase 4. |
| **Trace** | The full record of one request — every model call inside it, what it cost, how long it took. Phase 3. |
| **Eval** | Short for evaluation. Automated scoring of whether the AI output is actually good. Phase 2. |
| **Hallucination** | When the model confidently makes something up — e.g. references a commit that never existed. We actively detect this in Phase 2. |

Now we build.

---

# Phase 1 — The Naive Baseline

## What we are building

The simplest possible version: one HTTP endpoint that accepts a repo name and two version numbers, fetches the commits from GitHub, sends them to Claude, and returns Markdown release notes.

No agents. No evaluation. No caching. Just: **does it work?**

This is an important principle. Before you add complexity, prove the basic idea works. Many developers skip this and build complex systems that don't work for basic reasons.

## Step 1 — Define the data shapes

Create `src/main/kotlin/com/yourname/releasenotegenerator/model/Models.kt`.

This file defines what data goes in and comes out of your system. Think of it as the vocabulary that all your classes speak.

```kotlin
package com.yourname.releasenotegenerator.model

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern

// What the caller sends to your API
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

// What your API sends back
data class GenerateResponse(
    val repo: String,
    val fromRef: String,
    val toRef: String,
    val releaseNotes: String,
    val metadata: ResponseMetadata
)

// The "receipt" — cost, tokens, speed — returned alongside the notes
data class ResponseMetadata(
    val commitsAnalyzed: Int,
    val model: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val costUsd: Double,
    val latencyMs: Long
)

// Represents one git commit
data class CommitInfo(
    val sha: String,
    val message: String,
    val author: String,
    val date: String,
    val prTitle: String? = null,
    val prNumber: Int? = null
) : java.io.Serializable   // needed in Phase 4 when the agent serialises state

// The raw response from Claude
data class LlmResponse(
    val text: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val costUsd: Double,
    val latencyMs: Long
)

// Phase 4 models — add now, use later
enum class CommitCategory { FEATURE, BUGFIX, BREAKING, PERF, DOCS, CHORE }

data class ClassifiedCommit(
    val commit: CommitInfo,
    val category: CommitCategory
) : java.io.Serializable
```

**Why does `ResponseMetadata` include cost?** Because in production, surprise AI bills are real. Tracking cost on every response from day one means you always know what you're spending. This is a habit, not a feature.

**Why `java.io.Serializable` on `CommitInfo`?** We don't need it yet, but in Phase 4 our agent library (LangGraph4j) will serialise state objects between pipeline steps. If `CommitInfo` isn't serialisable, it will crash with an obscure error. Add it now and avoid that problem entirely.

---

## Step 2 — Connect to the Anthropic API

Create `src/main/kotlin/com/yourname/releasenotegenerator/anthropic/AnthropicClientInterface.kt`:

```kotlin
package com.yourname.releasenotegenerator.anthropic

import com.yourname.releasenotegenerator.model.LlmResponse

interface AnthropicClientInterface {
    fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse
}
```

This is just a contract — one method that takes a prompt and returns a response. Every class that needs to call Claude will depend on this interface, not on the real implementation. This becomes critical in Phase 3 when we swap in a tracing version without changing any other code.

Now create the real implementation at `src/main/kotlin/com/yourname/releasenotegenerator/anthropic/AnthropicClientImpl.kt`:

```kotlin
package com.yourname.releasenotegenerator.anthropic

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.messages.MessageCreateParams
import com.yourname.releasenotegenerator.model.LlmResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import kotlin.system.measureTimeMillis

// Price per token in USD. Divide by 1,000,000 because prices are quoted per million tokens.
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

    private val log = LoggerFactory.getLogger(javaClass)
    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .build()

    override fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse {
        log.info("Calling Anthropic model={}", model)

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

        log.info("Response: {} in tokens, {} out tokens, \${} cost, {}ms",
            inputTokens, outputTokens, String.format("%.4f", costUsd), latencyMs)

        return LlmResponse(text, inputTokens, outputTokens, costUsd, latencyMs)
    }
}
```

**What `measureTimeMillis` does:** It runs the code block inside the curly braces and measures how many milliseconds it took. The `latencyMs` variable gets that number. Simple, accurate, no extra library needed.

**Why calculate cost yourself?** The Anthropic API doesn't return a dollar amount — it returns token counts. You multiply by the price per token from Anthropic's published pricing page. The price table at the top of the file is what you update when prices change.

> **What's a token, really?** The model doesn't read letters or words — it reads *tokens*, which are chunks of text roughly ¾ of a word long. "release notes" is about 3 tokens. The pricing has two halves: **input tokens** (everything you send — your prompts plus the commit list) and **output tokens** (what the model writes back). Output is usually 4–5× more expensive than input, which is why a model that rambles costs you more than one that's concise. This is also why we'll later filter out noise commits (Phase 4) — fewer input tokens, lower cost. Now you see why we track tokens on *every* call: tokens are the unit your money is spent in.

---

## Step 3 — Fetch commits from GitHub

Create `src/main/kotlin/com/yourname/releasenotegenerator/github/GitHubCommitFetcher.kt`:

```kotlin
package com.yourname.releasenotegenerator.github

import com.yourname.releasenotegenerator.model.CommitInfo
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

private const val MAX_COMMITS = 200

@Component
class GitHubCommitFetcher(
    @Value("\${github.token}") private val githubToken: String
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client = RestClient.builder()
        .baseUrl("https://api.github.com")
        .defaultHeader("Authorization", "Bearer $githubToken")
        .defaultHeader("Accept", "application/vnd.github+json")
        .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
        .build()

    fun fetchCommits(repo: String, fromRef: String, toRef: String): List<CommitInfo> {
        log.info("Fetching commits for {} {} → {}", repo, fromRef, toRef)

        val (owner, name) = repo.split("/", limit = 2)
        val response = client.get()
            .uri("/repos/{owner}/{name}/compare/{base}...{head}", owner, name, fromRef, toRef)
            .retrieve()
            .body(CompareResponse::class.java)
            ?: return emptyList()

        val total = response.totalCommits ?: 0
        if (total > MAX_COMMITS) {
            log.warn("Repo {} has {} commits in range, capping at {}", repo, total, MAX_COMMITS)
        }

        return (response.commits ?: emptyList()).take(MAX_COMMITS).map { c ->
            CommitInfo(
                sha     = c.sha ?: "",
                message = c.commit?.message ?: "",
                author  = c.commit?.author?.name ?: "unknown",
                date    = c.commit?.author?.date ?: ""
            )
        }.also { log.info("Fetched {} commits for {}", it.size, repo) }
    }
}

// Private DTOs — only used inside this file to parse GitHub's JSON response
@JsonIgnoreProperties(ignoreUnknown = true)
private data class CompareResponse(
    val commits: List<GHCommit>? = null,
    @JsonProperty("total_commits") val totalCommits: Int? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GHCommit(val sha: String? = null, val commit: GHCommitDetail? = null)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GHCommitDetail(val message: String? = null, val author: GHAuthor? = null)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GHAuthor(val name: String? = null, val date: String? = null)
```

**The URL `/repos/{owner}/{name}/compare/{base}...{head}`** is GitHub's Compare API. Three dots (`...`) means "all commits reachable from `head` that are not reachable from `base`" — exactly the commits that are new in this release. Two dots would give you a merge diff, which isn't what you want.

**Why cap at 200?** Spring Boot's main branch might have 371 commits between two releases. Sending 371 commit messages to Claude is expensive and the output is usually worse — the model tries to mention everything and produces a wall of text. 200 is a good balance.

**Why not use the popular `kohsuke/github-api` Java library?** It uses Jackson 2.x internally. Spring Boot 4 uses Jackson 3.x. They clash at startup and the app crashes with a confusing error. Using Spring's built-in `RestClient` directly avoids the whole problem and adds zero extra dependencies.

---

## Step 4 — The main service

Create `src/main/kotlin/com/yourname/releasenotegenerator/service/NaiveReleaseNotesService.kt`:

```kotlin
package com.yourname.releasenotegenerator.service

import com.yourname.releasenotegenerator.anthropic.AnthropicClientInterface
import com.yourname.releasenotegenerator.github.GitHubCommitFetcher
import com.yourname.releasenotegenerator.model.CommitInfo
import com.yourname.releasenotegenerator.model.GenerateResponse
import com.yourname.releasenotegenerator.model.ResponseMetadata
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service

// The system prompt — instructions that Claude always follows for this task
val SYSTEM_PROMPT = """
You are a technical writer generating release notes for software projects.
Given a list of commits, produce clear, categorized Markdown release notes.

Output format:
## What's New

### Features
- ...

### Bug Fixes
- ...

### Breaking Changes
- ...

### Other Changes
- ...

Rules:
- Only include sections that have entries. Omit empty sections.
- Be concise but specific. Each bullet: what changed and why it matters to users.
- Do not hallucinate or invent changes not present in the commit list.
- Use present tense ("Add X", "Fix Y", not "Added X").
""".trimIndent()

@Service
class NaiveReleaseNotesService(
    private val githubFetcher: GitHubCommitFetcher,
    private val anthropicClient: AnthropicClientInterface,
    @Value("\${app.model:claude-sonnet-4-5}") private val model: String
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse {
        val commits = githubFetcher.fetchCommits(repo, fromRef, toRef)
        return generateFromCommits(repo, fromRef, toRef, commits)
    }

    // Separate method so the eval runner can pass pre-fetched commits
    // and test different system prompts without re-hitting GitHub
    internal fun generateFromCommits(
        repo: String, fromRef: String, toRef: String,
        commits: List<CommitInfo>,
        systemPrompt: String = SYSTEM_PROMPT
    ): GenerateResponse {
        log.info("Building prompt with {} commits for {}", commits.size, repo)

        val commitLines = commits.joinToString("\n") { "- ${it.sha.take(8)} ${it.message.lines().first()}" }
        val userPrompt = "Repo: $repo\nRange: $fromRef → $toRef\n\nCommits:\n$commitLines\n\nGenerate release notes."

        val llmResponse = anthropicClient.generate(systemPrompt, userPrompt, model)

        return GenerateResponse(
            repo         = repo,
            fromRef      = fromRef,
            toRef        = toRef,
            releaseNotes = llmResponse.text,
            metadata     = ResponseMetadata(
                commitsAnalyzed = commits.size,
                model           = model,
                inputTokens     = llmResponse.inputTokens,
                outputTokens    = llmResponse.outputTokens,
                costUsd         = llmResponse.costUsd,
                latencyMs       = llmResponse.latencyMs
            )
        )
    }
}
```

---

## Step 5 — The HTTP controller

Create `src/main/kotlin/com/yourname/releasenotegenerator/controller/ReleaseNotesController.kt`:

```kotlin
package com.yourname.releasenotegenerator.controller

import com.yourname.releasenotegenerator.model.GenerateRequest
import com.yourname.releasenotegenerator.model.GenerateResponse
import com.yourname.releasenotegenerator.service.NaiveReleaseNotesService
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/v1")
class ReleaseNotesController(
    private val naiveService: NaiveReleaseNotesService
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostMapping("/generate")
    fun generate(
        @Valid @RequestBody request: GenerateRequest,
        @RequestParam(defaultValue = "naive") mode: String
    ): ResponseEntity<GenerateResponse> {
        log.info("POST /generate repo={} from={} to={} mode={}", request.repo, request.fromRef, request.toRef, mode)
        val response = naiveService.generate(request.repo, request.fromRef, request.toRef)
        return ResponseEntity.ok(response)
    }
}
```

Also add an exception handler so validation errors return clean JSON:

Create `src/main/kotlin/com/yourname/releasenotegenerator/controller/GlobalExceptionHandler.kt`:

```kotlin
package com.yourname.releasenotegenerator.controller

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

@RestControllerAdvice
class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidation(ex: MethodArgumentNotValidException): ResponseEntity<Map<String, Any>> {
        val errors = ex.bindingResult.fieldErrors.map { it.defaultMessage ?: "invalid" }
        return ResponseEntity.badRequest().body(mapOf("errors" to errors))
    }
}
```

---

## Run it

```bash
set -a && source .env && set +a
./gradlew bootRun
```

Test it:
```bash
curl -s -X POST http://localhost:8080/api/v1/generate \
  -H "Content-Type: application/json" \
  -d '{"repo":"pallets/flask","fromRef":"2.3.0","toRef":"2.3.2"}' | jq .
```

**Expected output:**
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

If you see release notes in the response — Phase 1 is done. The `metadata` block tells you exactly what it cost and how long it took. That number will become your baseline for Phase 6.

> **If it doesn't work — check these first.** This is the phase where most setup problems show up, so don't be discouraged.
> - **`401 Unauthorized` from Anthropic or GitHub** → your API key isn't loaded. Did you run `set -a && source .env && set +a` in the *same terminal* before `./gradlew bootRun`? Environment variables don't carry across terminal windows.
> - **`Could not resolve placeholder 'anthropic.api-key'`** → same cause: the key isn't in the environment. Print it with `echo $ANTHROPIC_API_KEY` to confirm.
> - **Empty `commits` / `404` from GitHub** → the `fromRef`/`toRef` tags don't exist in that repo. Check the exact tag names on the repo's GitHub Releases page (note `v18.2.0` vs `18.2.0` — the `v` matters).
> - **`Port 8080 already in use`** → a previous run is still going. Stop it with `lsof -ti:8080 | xargs kill -9`, then start again.

**What you just learned:** the shape of every AI feature — take input, build a prompt, call the model, return the result *with its cost attached*. Everything from here is making this one pattern more reliable, measurable, and cheaper.

But here's the uncomfortable question: **is the output any good?** Right now you're judging it by eye. That doesn't scale, and "looks fine to me" is not something you can put in a pull request. Phase 2 fixes that.

---

# Phase 2 — The Eval Suite

## What we are building

A way to *measure* the quality of what Claude produces. Without this, you can't tell if your changes make things better or worse. You're just guessing.

Think of it like unit tests for your AI output. But instead of checking "did the function return 42", you check "did the release notes actually mention the bug that was fixed" and "did the model make up a commit that never existed".

We use two types of scoring:

**Deterministic checks** — instant, free, no AI needed:
- Does the output contain Markdown headers?
- Does it mention the key changes we expected?
- Did the model hallucinate any commit SHAs that weren't real?
- Is the word count sensible (not too short, not an essay)?

**LLM-as-judge** — Claude Haiku reads both the commits and the output and gives a score 1-5 on accuracy, completeness, and clarity. The key insight: you use a *cheap, fast* model (Haiku) to evaluate the output of your *quality* model (Sonnet). Haiku costs about 4x less and the evaluation task doesn't need Sonnet's reasoning depth.

## Step 1 — The data shapes for evaluation

Create `src/main/kotlin/com/yourname/releasenotegenerator/eval/EvalModels.kt`:

```kotlin
package com.yourname.releasenotegenerator.eval

import com.yourname.releasenotegenerator.model.CommitInfo
import com.yourname.releasenotegenerator.model.ResponseMetadata

data class PromptVariant(val name: String, val systemPrompt: String)

// A single test case — loaded from a JSON file
data class TestCase(
    val id: String,
    val repo: String,
    val fromRef: String,
    val toRef: String,
    val expectedKeyChanges: List<String> = emptyList(),  // substrings that MUST appear
    val notes: String = ""
)

// The five deterministic check results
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

// The LLM judge's scores
data class JudgeScore(
    val factualAccuracy: Int,   // 1–5
    val completeness: Int,      // 1–5
    val clarity: Int,           // 1–5
    val reasoning: String
) {
    val average: Double get() = (factualAccuracy + completeness + clarity) / 3.0
}

// One complete eval result for one test case
data class EvalResult(
    val testCase: TestCase,
    val promptVariant: String = "baseline",
    val commits: List<CommitInfo> = emptyList(),
    val releaseNotes: String = "",
    val metadata: ResponseMetadata? = null,
    val deterministic: DeterministicResult? = null,
    val judgeScore: JudgeScore? = null,
    val error: String? = null
) {
    val passed: Boolean get() = error == null
}

// Aggregate stats per prompt variant
data class VariantStats(val name: String, val results: List<EvalResult>) {
    val totalCostUsd: Double get() = results.mapNotNull { it.metadata?.costUsd }.sum()
    val avgDetScore: Double  get() = results.mapNotNull { it.deterministic?.score?.toDouble() }
        .let { if (it.isEmpty()) Double.NaN else it.average() }
    val avgJudgeAccuracy: Double get() = results.mapNotNull { it.judgeScore?.factualAccuracy?.toDouble() }
        .let { if (it.isEmpty()) Double.NaN else it.average() }
    val avgJudgeCompleteness: Double get() = results.mapNotNull { it.judgeScore?.completeness?.toDouble() }
        .let { if (it.isEmpty()) Double.NaN else it.average() }
    val avgJudgeClarity: Double get() = results.mapNotNull { it.judgeScore?.clarity?.toDouble() }
        .let { if (it.isEmpty()) Double.NaN else it.average() }
}
```

## Step 2 — The deterministic checker

Create `src/main/kotlin/com/yourname/releasenotegenerator/eval/DeterministicChecker.kt`:

```kotlin
package com.yourname.releasenotegenerator.eval

import com.yourname.releasenotegenerator.model.CommitInfo

class DeterministicChecker {
    companion object {
        private val KNOWN_SECTIONS = listOf(
            "Features", "Bug Fixes", "Breaking Changes", "Other Changes",
            "What's New", "Improvements", "Performance", "Security", "Fixes"
        )
        // Matches any 7-40 character hex string — what a git SHA looks like
        private val SHA_PATTERN = Regex("""\b[0-9a-f]{7,40}\b""")
        private const val MIN_WORDS = 50
        private const val MAX_WORDS = 3000
    }

    fun check(releaseNotes: String, expectedKeyChanges: List<String>, commits: List<CommitInfo>): DeterministicResult {

        // Check 1: does the output have Markdown headers?
        val isValidMarkdown = releaseNotes.contains("##")

        // Check 2: does it contain at least one section we recognise?
        val hasSections = KNOWN_SECTIONS.any { releaseNotes.contains(it, ignoreCase = true) }

        // Check 3: do the expected key changes appear in the output?
        val keyChangesCovered = expectedKeyChanges.count { releaseNotes.contains(it, ignoreCase = true) }

        // Check 4: did the model invent any commit SHAs that weren't real?
        val realShas = commits.map { it.sha.lowercase() }.toSet()
        val hallucinatedShas = SHA_PATTERN
            .findAll(releaseNotes.lowercase())
            .map { it.value }
            .filter { candidate ->
                // Allow if any real SHA starts with the candidate (models often abbreviate)
                realShas.none { real ->
                    real.startsWith(candidate) || candidate.startsWith(real.take(7))
                }
            }
            .distinct().toList()

        // Check 5: is the word count in a reasonable range?
        val wordCount = releaseNotes.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.size
        val withinWordBounds = wordCount in MIN_WORDS..MAX_WORDS

        return DeterministicResult(
            isValidMarkdown  = isValidMarkdown,
            hasSections      = hasSections,
            keyChangesCovered = keyChangesCovered,
            keyChangesTotal  = expectedKeyChanges.size,
            hallucinatedShas = hallucinatedShas,
            wordCount        = wordCount,
            withinWordBounds = withinWordBounds
        )
    }
}
```

**The hallucination check explained:** Claude sometimes writes things like "Fix issue reported in commit `abc1234`" — but if `abc1234` wasn't in the commit list you gave it, that SHA is made up. The checker uses a regex to find all hex strings in the output, then filters out any that match real SHAs from the input. Whatever is left are hallucinations.

## Step 3 — The LLM judge

Create `src/main/kotlin/com/yourname/releasenotegenerator/eval/LlmJudge.kt`:

```kotlin
package com.yourname.releasenotegenerator.eval

import com.yourname.releasenotegenerator.anthropic.AnthropicClientInterface
import com.yourname.releasenotegenerator.model.CommitInfo
import com.fasterxml.jackson.databind.ObjectMapper

class LlmJudge(private val client: AnthropicClientInterface) {
    private val mapper = ObjectMapper()

    companion object {
        private const val JUDGE_MODEL = "claude-haiku-4-5"  // cheap — scoring doesn't need Sonnet

        private val SYSTEM_PROMPT = """
You are an expert technical writer evaluating AI-generated software release notes.
Score the release notes on three dimensions. Be strict and consistent.

- factualAccuracy (1-5): Does every claim correspond to an actual commit?
  5 = all claims grounded in commits, no fabrications.
  1 = multiple claims that are not in the commit list.

- completeness (1-5): Are all significant commits represented?
  5 = nothing important is missing.
  1 = most significant changes are absent.

- clarity (1-5): Is the writing clear, well-categorised, useful to a developer?
  5 = excellent categories, easy to scan.
  1 = confusing, overly technical, poorly organised.

Respond with ONLY valid JSON — no prose, no markdown fences:
{"factualAccuracy": <1-5>, "completeness": <1-5>, "clarity": <1-5>, "reasoning": "<one sentence>"}
""".trimIndent()
    }

    fun judge(commits: List<CommitInfo>, releaseNotes: String): JudgeScore? {
        val commitLines = commits.take(60)
            .joinToString("\n") { "- ${it.sha.take(8)} ${it.message.lines().first()}" }

        val userPrompt = "## Commit list (ground truth)\n$commitLines\n\n## Generated release notes\n$releaseNotes\n\nScore the release notes."

        return try {
            val response = client.generate(SYSTEM_PROMPT, userPrompt, JUDGE_MODEL)
            parseScore(response.text)
        } catch (e: Exception) {
            null  // if the judge call fails, skip it — don't crash the whole eval
        }
    }

    private fun parseScore(raw: String): JudgeScore? {
        return try {
            val start = raw.trim().indexOf('{')
            val end   = raw.trim().lastIndexOf('}')
            if (start == -1 || end == -1) return null
            val json = raw.substring(start, end + 1)
            val node = mapper.readTree(json)
            JudgeScore(
                factualAccuracy = node["factualAccuracy"].asInt().coerceIn(1, 5),
                completeness    = node["completeness"].asInt().coerceIn(1, 5),
                clarity         = node["clarity"].asInt().coerceIn(1, 5),
                reasoning       = node["reasoning"]?.asText() ?: ""
            )
        } catch (e: Exception) { null }
    }
}
```

**Why `.coerceIn(1, 5)`?** Even with clear instructions, a model might occasionally return `0` or `6`. `coerceIn` clamps the value to the valid range so it doesn't break your statistics.

## Step 4 — Create test cases

Create the directory `evals/testcases/` and add JSON files, one per test case.

`evals/testcases/flask.json`:
```json
{
  "id": "flask-patch",
  "repo": "pallets/flask",
  "fromRef": "2.3.0",
  "toRef": "2.3.2",
  "expectedKeyChanges": ["cookie", "session"],
  "notes": "Small patch release, 15 commits"
}
```

`evals/testcases/react.json`:
```json
{
  "id": "react-minor",
  "repo": "facebook/react",
  "fromRef": "v18.2.0",
  "toRef": "v18.3.0",
  "expectedKeyChanges": ["deprecat"],
  "notes": "Minor release with deprecations"
}
```

Add a few more for repos you care about. The `expectedKeyChanges` are substrings you know *must* appear in a correct output — for example, if a release fixed a cookie bug, the word "cookie" should appear somewhere in the notes.

## Step 5 — The eval runner

Create `src/main/kotlin/com/yourname/releasenotegenerator/eval/EvalRunner.kt`:

```kotlin
package com.yourname.releasenotegenerator.eval

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.yourname.releasenotegenerator.anthropic.AnthropicClientImpl
import com.yourname.releasenotegenerator.github.GitHubCommitFetcher
import com.yourname.releasenotegenerator.service.NaiveReleaseNotesService
import com.yourname.releasenotegenerator.service.SYSTEM_PROMPT
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

fun main() {
    val anthropicKey = System.getenv("ANTHROPIC_API_KEY") ?: error("ANTHROPIC_API_KEY not set")
    val githubToken  = System.getenv("GITHUB_TOKEN")      ?: error("GITHUB_TOKEN not set")

    // Wire up services directly — no Spring context needed
    val fetcher  = GitHubCommitFetcher(githubToken)
    val llm      = AnthropicClientImpl(anthropicKey)
    val service  = NaiveReleaseNotesService(fetcher, llm, "claude-sonnet-4-5")
    val checker  = DeterministicChecker()
    val judge    = LlmJudge(llm)

    val testCases = loadTestCases()
    println("Running eval on ${testCases.size} test cases...")

    val results = mutableListOf<EvalResult>()

    testCases.forEach { tc ->
        print("  ${tc.id}... ")
        try {
            // Fetch commits once, run the service
            val commits = fetcher.fetchCommits(tc.repo, tc.fromRef, tc.toRef)
            val response = service.generateFromCommits(tc.repo, tc.fromRef, tc.toRef, commits)

            // Score it
            val det   = checker.check(response.releaseNotes, tc.expectedKeyChanges, commits)
            val judge = judge.judge(commits, response.releaseNotes)

            results += EvalResult(
                testCase = tc, commits = commits, releaseNotes = response.releaseNotes,
                metadata = response.metadata, deterministic = det, judgeScore = judge
            )
            println("det=${det.score}/5 acc=${judge?.factualAccuracy ?: "?"}/5")
        } catch (e: Exception) {
            results += EvalResult(testCase = tc, error = e.message)
            println("ERROR: ${e.message}")
        }
    }

    // Write the report
    val dir = File("evals/runs")
    dir.mkdirs()
    val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
    val report = File(dir, "eval_$timestamp.md")
    report.writeText(buildReport(results))
    println("\nReport written to: ${report.path}")
}

private fun loadTestCases(): List<TestCase> {
    val mapper = ObjectMapper().registerKotlinModule()
    return File("evals/testcases").listFiles { f -> f.extension == "json" }
        ?.map { mapper.readValue(it, TestCase::class.java) }
        ?: emptyList()
}

private fun buildReport(results: List<EvalResult>): String = buildString {
    appendLine("# Eval Report — ${LocalDateTime.now()}")
    appendLine()
    appendLine("| Test Case | Det | Accuracy | Completeness | Clarity | Cost |")
    appendLine("|---|---|---|---|---|---|")
    results.forEach { r ->
        if (r.passed) {
            appendLine("| ${r.testCase.id} | ${r.deterministic?.score}/5 | " +
                "${r.judgeScore?.factualAccuracy}/5 | ${r.judgeScore?.completeness}/5 | " +
                "${r.judgeScore?.clarity}/5 | \$${String.format("%.4f", r.metadata?.costUsd)} |")
        } else {
            appendLine("| ${r.testCase.id} | ERROR | | | | — |")
        }
    }
}
```

Add a Gradle task to run it. In `build.gradle.kts`:
```kotlin
tasks.register<JavaExec>("evalRun") {
    group = "eval"
    dependsOn("classes")
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.yourname.releasenotegenerator.eval.EvalRunnerKt")
}
```

Run it:
```bash
set -a && source .env && set +a
./gradlew evalRun
```

Check `evals/runs/` for your first report. You now have a baseline. Every time you change a prompt or the pipeline, you run this and compare the numbers.

**What you just learned:** the single most important habit in applied AI — **measure before you optimise.** From now on, no change is "better" because you feel it is. It's better because a number went up. This is what separates engineering from vibes.

Next problem: when a real request misbehaves in production — slow, expensive, or just wrong — you currently have no way to see *what actually happened inside it*. Phase 3 gives you X-ray vision into every call.

---

# Phase 3 — Observability

## What we are building

Right now if something goes wrong with a Claude call, you have no idea what prompt was sent, what came back, or whether it was slow or fast. You're flying blind.

We will add two things:
1. **Structured logs** — every LLM call writes a JSON log line with trace ID, tokens, cost, latency
2. **Langfuse** — a web UI where you can browse every AI call your app has ever made

Think of Langfuse like Datadog, but specifically designed for AI calls. You can click on any request and see the exact prompt and response, how many tokens it used, and what it cost.

The critical design constraint: **Langfuse must never slow down or break a request.** We solve this with a fire-and-forget queue — your service finishes in milliseconds and a background thread sends the data to Langfuse separately.

## Step 1 — Trace context

Create `src/main/kotlin/com/yourname/releasenotegenerator/observability/TraceContext.kt`:

```kotlin
package com.yourname.releasenotegenerator.observability

import org.slf4j.MDC
import java.util.UUID

// MDC = Mapped Diagnostic Context — a standard feature of SLF4J logging.
// Any value you put here appears automatically in every log line on the same thread.
// No need to pass traceId through every method — the logging framework carries it for you.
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

## Step 2 — The Langfuse client

Create `src/main/kotlin/com/yourname/releasenotegenerator/observability/LangfuseClient.kt`:

```kotlin
package com.yourname.releasenotegenerator.observability

import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Component
class LangfuseClient(
    @Value("\${langfuse.base-url}")    private val baseUrl: String,
    @Value("\${langfuse.public-key}")  private val publicKey: String,
    @Value("\${langfuse.secret-key}")  private val secretKey: String,
    @Value("\${langfuse.enabled:true}") private val enabled: Boolean
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // The queue holds events waiting to be sent.
    // 500 capacity — if Langfuse is down, we buffer 500 events then start dropping.
    // We NEVER block the main request thread waiting for Langfuse.
    private val queue = LinkedBlockingQueue<List<Map<String, Any?>>>(500)

    // A single background thread. isDaemon = true means it won't prevent JVM shutdown.
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "langfuse-sender").apply { isDaemon = true }
    }

    private val restClient: RestClient by lazy {
        val credentials = Base64.getEncoder()
            .encodeToString("$publicKey:$secretKey".toByteArray())
        RestClient.builder()
            .baseUrl(baseUrl)
            .defaultHeader("Authorization", "Basic $credentials")
            .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
            .build()
    }

    @PostConstruct
    fun start() {
        if (!enabled) return
        log.info("Langfuse tracing enabled → {}", baseUrl)
        executor.submit(::drain)  // starts the background thread
    }

    @PreDestroy
    fun stop() {
        executor.shutdownNow()
        executor.awaitTermination(3, TimeUnit.SECONDS)
    }

    fun sendTrace(traceId: String, name: String, metadata: Map<String, Any?> = emptyMap()) {
        enqueue(listOf(mapOf(
            "id" to UUID.randomUUID().toString(),
            "type" to "trace-create",
            "timestamp" to Instant.now().toString(),
            "body" to mapOf("id" to traceId, "name" to name, "metadata" to metadata)
        )))
    }

    fun sendGeneration(
        traceId: String, spanId: String = UUID.randomUUID().toString(),
        name: String, model: String,
        systemPrompt: String, userPrompt: String, output: String,
        inputTokens: Long, outputTokens: Long, costUsd: Double,
        startTime: Instant, endTime: Instant
    ) {
        enqueue(listOf(mapOf(
            "id" to UUID.randomUUID().toString(),
            "type" to "generation-create",
            "timestamp" to Instant.now().toString(),
            "body" to mapOf(
                "id" to spanId, "traceId" to traceId, "name" to name, "model" to model,
                "startTime" to startTime.toString(), "endTime" to endTime.toString(),
                "input"  to mapOf("system" to systemPrompt.take(10_000), "user" to userPrompt.take(10_000)),
                "output" to output.take(10_000),
                "usage"  to mapOf("input" to inputTokens, "output" to outputTokens),
                "metadata" to mapOf("cost_usd" to costUsd)
            )
        )))
    }

    // Adds to the queue without blocking. Drops if full.
    private fun enqueue(events: List<Map<String, Any?>>) {
        if (!enabled) return
        if (!queue.offer(events)) {
            log.warn("Langfuse queue full — dropping {} event(s)", events.size)
        }
    }

    // The background thread loop — runs forever, sends one batch at a time
    private fun drain() {
        while (!Thread.currentThread().isInterrupted) {
            try {
                val batch = queue.poll(5, TimeUnit.SECONDS) ?: continue
                restClient.post()
                    .uri("/api/public/ingestion")
                    .body(mapOf("batch" to batch))
                    .retrieve()
                    .toBodilessEntity()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (e: Exception) {
                log.warn("Langfuse send failed: {}", e.message)
            }
        }
    }
}
```

## Step 3 — The traced client (decorator pattern)

Create `src/main/kotlin/com/yourname/releasenotegenerator/observability/TracedAnthropicClient.kt`:

```kotlin
package com.yourname.releasenotegenerator.observability

import com.yourname.releasenotegenerator.anthropic.AnthropicClientImpl
import com.yourname.releasenotegenerator.anthropic.AnthropicClientInterface
import com.yourname.releasenotegenerator.model.LlmResponse
import net.logstash.logback.argument.StructuredArguments.kv
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

// @Primary means Spring will inject THIS bean whenever AnthropicClientInterface is needed.
// The NaiveReleaseNotesService asks for AnthropicClientInterface — it gets this.
// This is the decorator pattern: same interface, extra behaviour added around it.
@Primary
@Component
class TracedAnthropicClient(
    private val delegate: AnthropicClientImpl,  // Note: concrete type, not the interface
    private val langfuse: LangfuseClient
) : AnthropicClientInterface {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse {
        val traceId = TraceContext.get() ?: UUID.randomUUID().toString()
        val spanId  = UUID.randomUUID().toString()
        val startTime = Instant.now()

        return try {
            val response = delegate.generate(systemPrompt, userPrompt, model)

            // Structured log — these key-value pairs become JSON fields in the log file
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

            // Fire-and-forget to Langfuse
            langfuse.sendGeneration(
                traceId, spanId, "llm-generate", model,
                systemPrompt, userPrompt, response.text,
                response.inputTokens, response.outputTokens, response.costUsd,
                startTime, Instant.now()
            )

            response
        } catch (e: Exception) {
            log.error("llm-call-error",
                kv("trace_id", traceId), kv("model", model),
                kv("status", "error"), kv("error", e.message ?: "unknown"))
            throw e
        }
    }
}
```

**Why does `delegate` take `AnthropicClientImpl` (the concrete class) instead of the interface?** If it took `AnthropicClientInterface`, Spring would inject `TracedAnthropicClient` into itself — a circular dependency. Taking the concrete type bypasses the `@Primary` selection and gets the real implementation directly.

## Step 4 — Update the controller to set the trace ID

Update your controller to generate a trace ID per request:

```kotlin
@PostMapping("/generate")
fun generate(@Valid @RequestBody request: GenerateRequest, @RequestParam(defaultValue = "naive") mode: String): ResponseEntity<GenerateResponse> {
    val traceId = TraceContext.newTraceId()
    TraceContext.set(traceId, request.repo)

    langfuse.sendTrace(traceId, "generate-release-notes",
        mapOf("repo" to request.repo, "fromRef" to request.fromRef, "toRef" to request.toRef))

    try {
        val response = naiveService.generate(request.repo, request.fromRef, request.toRef)
        return ResponseEntity.ok(response)
    } finally {
        TraceContext.clear()  // always clear, even if an exception was thrown
    }
}
```

Also inject `LangfuseClient` into the controller constructor. Add `private val langfuse: LangfuseClient` to the constructor parameters.

## Set up Langfuse

Start your infrastructure if it isn't running: `docker-compose up -d`

Open http://localhost:3001, create an account, then create a project. Copy the public and secret keys into your `.env`:
```
LANGFUSE_PUBLIC_KEY=pk-lf-your-key
LANGFUSE_SECRET_KEY=sk-lf-your-key
```

Restart the app and make a request. Open Langfuse — you should see a trace appear with the full prompt, response, token counts, and cost.

> **If no trace appears:** the app never blocks on Langfuse (that's by design — see the queue in `LangfuseClient`), so a wrong key fails silently. Double-check the keys in `.env`, restart, and make a fresh request. Also confirm Langfuse is up at http://localhost:3001.

**What you just learned:** the **decorator pattern** for instrumentation. You added cost, tokens, latency, and tracing to every model call *without touching a single line of business logic* — because everything depends on the `AnthropicClientInterface`, and Spring quietly swapped in the traced version via `@Primary`. This trick — wrap, don't rewrite — is how production systems add observability everywhere at once.

So far our service uses one big prompt that has to do everything: figure out what matters, throw away noise, *and* write well. That's a lot to ask of one call. Phase 4 splits the job into a team of specialists.

---

# Phase 4 — The Agent Pipeline

## What we are building

Instead of one big prompt that does everything, we split the work into five focused steps:

1. **Fetch** — get the commits from GitHub
2. **Classify** — label each commit: is this a feature? bug fix? internal chore?
3. **Filter** — remove the noise (merge commits, version bumps, CI fixes)
4. **Draft** — write the release notes from the clean, sorted list
5. **Review** — check the draft didn't miss anything important

Why does this produce better results? The Draft step now gets a pre-sorted, pre-cleaned list. The model can focus on *writing well* instead of also having to figure out *what's important*. That's the same reason humans separate "planning" from "writing".

Why does this cost less? We use the cheap model (Haiku) for Classify and Review — simple tasks. Only Draft uses the expensive model (Sonnet) — the step that actually affects output quality.

We use **LangGraph4j** for this. LangGraph4j is a library that lets you define a pipeline of steps (called nodes) where each step can read from and write to a shared state. Think of it like a relay race where each runner reads the baton and adds something to it before passing it on.

## Step 1 — The shared state

Create `src/main/kotlin/com/yourname/releasenotegenerator/agent/ReleaseNotesState.kt`:

```kotlin
package com.yourname.releasenotegenerator.agent

import com.yourname.releasenotegenerator.model.ClassifiedCommit
import com.yourname.releasenotegenerator.model.CommitInfo
import org.bsc.langgraph4j.state.AgentState

// This object flows through all five nodes.
// Each node reads what it needs and adds its own output.
// LangGraph4j stores everything as a Map<String, Any> internally.
// This class adds typed properties so you can write state.commits instead of casting.
class ReleaseNotesState(data: Map<String, Any>) : AgentState(data) {
    val repo: String    get() = value<String>("repo").orElseThrow { IllegalStateException("repo missing") }
    val fromRef: String get() = value<String>("fromRef").orElseThrow { IllegalStateException("fromRef missing") }
    val toRef: String   get() = value<String>("toRef").orElseThrow { IllegalStateException("toRef missing") }

    val commits: List<CommitInfo>
        get() = value<List<CommitInfo>>("commits").orElse(emptyList())

    val classifiedCommits: List<ClassifiedCommit>
        get() = value<List<ClassifiedCommit>>("classifiedCommits").orElse(emptyList())

    val filteredCommits: List<ClassifiedCommit>
        get() = value<List<ClassifiedCommit>>("filteredCommits").orElse(emptyList())

    val releaseNotes: String  get() = value<String>("releaseNotes").orElse("")
    val totalInputTokens: Long   get() = value<Long>("totalInputTokens").orElse(0L)
    val totalOutputTokens: Long  get() = value<Long>("totalOutputTokens").orElse(0L)
    val totalCostUsd: Double     get() = value<Double>("totalCostUsd").orElse(0.0)
    val totalLatencyMs: Long     get() = value<Long>("totalLatencyMs").orElse(0L)
}
```

**How each node updates state:** Every node returns a `Map<String, Any>` containing *only the fields it changed*. LangGraph4j merges that delta into the existing state. FetchNode returns `mapOf("commits" to listOf(...))`. ClassifyNode returns `mapOf("classifiedCommits" to listOf(...))`. Nothing gets overwritten accidentally.

## Step 2 — The five nodes

Create `src/main/kotlin/com/yourname/releasenotegenerator/agent/nodes/FetchNode.kt`:

```kotlin
package com.yourname.releasenotegenerator.agent.nodes

import com.yourname.releasenotegenerator.agent.ReleaseNotesState
import com.yourname.releasenotegenerator.github.GitHubCommitFetcher
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

class FetchNode(private val fetcher: GitHubCommitFetcher) : NodeAction<ReleaseNotesState> {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        if (state.commits.isNotEmpty()) {
            log.info("[FetchNode] commits already in state — skipping GitHub fetch")
            return emptyMap()  // return nothing = change nothing
        }
        val commits = fetcher.fetchCommits(state.repo, state.fromRef, state.toRef)
        return mapOf("commits" to commits)
    }
}
```

Create `src/main/kotlin/com/yourname/releasenotegenerator/agent/nodes/ClassifyNode.kt`:

```kotlin
package com.yourname.releasenotegenerator.agent.nodes

import com.yourname.releasenotegenerator.agent.ReleaseNotesState
import com.yourname.releasenotegenerator.anthropic.AnthropicClientInterface
import com.yourname.releasenotegenerator.model.ClassifiedCommit
import com.yourname.releasenotegenerator.model.CommitCategory
import com.yourname.releasenotegenerator.model.CommitInfo
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

private const val CLASSIFY_MODEL = "claude-haiku-4-5"  // cheap — this is simple pattern matching

private val CLASSIFY_SYSTEM_PROMPT = """
You are a commit classifier. Given a list of git commits, classify each one.

Categories:
- FEATURE  — new functionality
- BUGFIX   — fixes a bug or incorrect behaviour
- BREAKING — breaking change to API or behaviour
- PERF     — performance improvement
- DOCS     — documentation only
- CHORE    — everything else: merges, version bumps, CI, formatting

Return ONLY a JSON array, no explanation:
[{"sha": "abc1234", "category": "FEATURE"}, ...]
""".trimIndent()

class ClassifyNode(private val llm: AnthropicClientInterface) : NodeAction<ReleaseNotesState> {
    private val log = LoggerFactory.getLogger(javaClass)
    private val mapper = ObjectMapper().registerKotlinModule()

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val commits = state.commits
        if (commits.isEmpty()) return mapOf("classifiedCommits" to emptyList<ClassifiedCommit>())

        log.info("[ClassifyNode] Classifying {} commits with {}", commits.size, CLASSIFY_MODEL)

        val commitList = commits.joinToString("\n") { "- ${it.sha.take(8)} ${it.message.lines().first()}" }
        val response = llm.generate(CLASSIFY_SYSTEM_PROMPT, "Classify these commits:\n$commitList", CLASSIFY_MODEL)

        val classified = parseClassifications(response.text, commits)

        return mapOf(
            "classifiedCommits" to classified,
            "totalInputTokens"  to state.totalInputTokens + response.inputTokens,
            "totalOutputTokens" to state.totalOutputTokens + response.outputTokens,
            "totalCostUsd"      to state.totalCostUsd + response.costUsd,
            "totalLatencyMs"    to state.totalLatencyMs + response.latencyMs
        )
    }

    private fun parseClassifications(json: String, commits: List<CommitInfo>): List<ClassifiedCommit> {
        val bySha = commits.associateBy { it.sha.take(8) }
        return try {
            val raw = json.trim().let { it.substring(it.indexOf('['), it.lastIndexOf(']') + 1) }
            val nodes = mapper.readTree(raw)
            val result = mutableListOf<ClassifiedCommit>()
            for (node in nodes) {
                val sha8    = node.get("sha")?.asText()?.take(8) ?: continue
                val catStr  = node.get("category")?.asText() ?: "CHORE"
                val commit  = bySha[sha8] ?: continue
                val category = runCatching { CommitCategory.valueOf(catStr) }.getOrDefault(CommitCategory.CHORE)
                result += ClassifiedCommit(commit, category)
            }
            // Any commit the model missed → default to CHORE (safe)
            val covered = result.map { it.commit.sha.take(8) }.toSet()
            commits.filter { it.sha.take(8) !in covered }
                .forEach { result += ClassifiedCommit(it, CommitCategory.CHORE) }
            result
        } catch (e: Exception) {
            log.warn("[ClassifyNode] Parse failed, defaulting all to CHORE: {}", e.message)
            commits.map { ClassifiedCommit(it, CommitCategory.CHORE) }
        }
    }
}
```

Create `src/main/kotlin/com/yourname/releasenotegenerator/agent/nodes/FilterNode.kt`:

```kotlin
package com.yourname.releasenotegenerator.agent.nodes

import com.yourname.releasenotegenerator.agent.ReleaseNotesState
import com.yourname.releasenotegenerator.model.CommitCategory
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

class FilterNode : NodeAction<ReleaseNotesState> {
    private val log = LoggerFactory.getLogger(javaClass)

    private val noisePatterns = listOf(
        Regex("^Merge (pull request|branch|remote)", RegexOption.IGNORE_CASE),
        Regex("^bump version", RegexOption.IGNORE_CASE),
        Regex("^prepare (release|v)", RegexOption.IGNORE_CASE),
        Regex("^chore(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        Regex("^ci(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        Regex("^build(\\(.+\\))?:", RegexOption.IGNORE_CASE)
    )

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val filtered = state.classifiedCommits.filter { cc ->
            if (cc.category == CommitCategory.CHORE) return@filter false
            val firstLine = cc.commit.message.lines().first()
            noisePatterns.none { it.containsMatchIn(firstLine) }
        }
        log.info("[FilterNode] {} → {} commits after filtering", state.classifiedCommits.size, filtered.size)
        return mapOf("filteredCommits" to filtered)
    }
}
```

Create `src/main/kotlin/com/yourname/releasenotegenerator/agent/nodes/DraftNode.kt`:

```kotlin
package com.yourname.releasenotegenerator.agent.nodes

import com.yourname.releasenotegenerator.agent.ReleaseNotesState
import com.yourname.releasenotegenerator.anthropic.AnthropicClientInterface
import com.yourname.releasenotegenerator.model.ClassifiedCommit
import com.yourname.releasenotegenerator.model.CommitCategory
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

private const val DRAFT_MODEL = "claude-sonnet-4-5"

private val DRAFT_SYSTEM_PROMPT = """
You are a technical writer generating release notes for software projects.
The commits have already been classified and filtered — every commit you receive is meaningful.

Output format:
## What's New

### Breaking Changes
- ...

### Features
- ...

### Bug Fixes
- ...

### Performance Improvements
- ...

### Documentation
- ...

Rules:
- Only include sections that have entries. Omit empty sections.
- Breaking Changes must always come first if present.
- Each bullet: what changed and why it matters. One sentence, present tense.
- Do not hallucinate. Only use information from the commit list.
""".trimIndent()

class DraftNode(
    private val llm: AnthropicClientInterface,
    private val rag: com.yourname.releasenotegenerator.rag.RagService? = null
) : NodeAction<ReleaseNotesState> {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val filtered = state.filteredCommits
        if (filtered.isEmpty()) {
            return mapOf("releaseNotes" to "## What's New\n\nNo significant changes in this release.")
        }
        log.info("[DraftNode] Drafting from {} filtered commits", filtered.size)

        // RAG: find similar past releases and inject as style examples (Phase 5)
        val commitListText = filtered.joinToString("\n") { "${it.commit.sha.take(8)} ${it.commit.message.lines().first()}" }
        val examples = rag?.retrieveSimilar(commitListText, k = 3) ?: emptyList()
        if (examples.isNotEmpty()) log.info("[DraftNode] RAG injecting {} style examples", examples.size)

        val userPrompt = buildPrompt(state.repo, state.fromRef, state.toRef, filtered, examples.map { it.releaseNotes })
        val response = llm.generate(DRAFT_SYSTEM_PROMPT, userPrompt, DRAFT_MODEL)

        return mapOf(
            "releaseNotes"      to response.text,
            "totalInputTokens"  to state.totalInputTokens + response.inputTokens,
            "totalOutputTokens" to state.totalOutputTokens + response.outputTokens,
            "totalCostUsd"      to state.totalCostUsd + response.costUsd,
            "totalLatencyMs"    to state.totalLatencyMs + response.latencyMs
        )
    }

    private fun buildPrompt(repo: String, fromRef: String, toRef: String,
                            commits: List<ClassifiedCommit>, styleExamples: List<String>): String {
        val byCategory = CommitCategory.entries
            .filter { it != CommitCategory.CHORE }
            .associateWith { cat -> commits.filter { it.category == cat } }
            .filterValues { it.isNotEmpty() }

        val sections = byCategory.entries.joinToString("\n\n") { (cat, items) ->
            val label = cat.name.replace("_", " ").lowercase().replaceFirstChar { it.uppercase() }
            val lines = items.joinToString("\n") { "- ${it.commit.sha.take(8)} ${it.commit.message.lines().first()}" }
            "[$label]\n$lines"
        }

        val examplesBlock = if (styleExamples.isNotEmpty())
            "\n\nStyle examples from past releases:\n\n" +
            styleExamples.mapIndexed { i, ex -> "--- Example ${i+1} ---\n${ex.take(600)}" }.joinToString("\n\n") +
            "\n\n---\n"
        else ""

        return "Repo: $repo\nRange: $fromRef → $toRef\n\n$sections$examplesBlock\nGenerate release notes."
    }
}
```

Create `src/main/kotlin/com/yourname/releasenotegenerator/agent/nodes/ReviewNode.kt`:

```kotlin
package com.yourname.releasenotegenerator.agent.nodes

import com.yourname.releasenotegenerator.agent.ReleaseNotesState
import com.yourname.releasenotegenerator.anthropic.AnthropicClientInterface
import com.yourname.releasenotegenerator.model.CommitCategory
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

private const val REVIEW_MODEL = "claude-haiku-4-5"

class ReviewNode(private val llm: AnthropicClientInterface) : NodeAction<ReleaseNotesState> {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val meaningful = state.filteredCommits.filter { it.category != CommitCategory.CHORE }
        if (meaningful.isEmpty()) return mapOf("releaseNotes" to state.releaseNotes)

        log.info("[ReviewNode] Reviewing draft against {} commits with {}", meaningful.size, REVIEW_MODEL)

        val commitSummary = meaningful.take(80)
            .joinToString("\n") { "- [${it.category}] ${it.commit.sha.take(8)} ${it.commit.message.lines().first()}" }

        val userPrompt = "Original commits:\n$commitSummary\n\nCurrent draft:\n${state.releaseNotes}\n\nReview and return the final release notes."
        val systemPrompt = "You are reviewing a draft of release notes. If everything is covered, return the draft unchanged. If something was missed, add it. Return ONLY the final Markdown."

        val response = llm.generate(systemPrompt, userPrompt, REVIEW_MODEL)

        return mapOf(
            "releaseNotes"      to response.text,
            "totalInputTokens"  to state.totalInputTokens + response.inputTokens,
            "totalOutputTokens" to state.totalOutputTokens + response.outputTokens,
            "totalCostUsd"      to state.totalCostUsd + response.costUsd,
            "totalLatencyMs"    to state.totalLatencyMs + response.latencyMs
        )
    }
}
```

## Step 3 — Wire the graph

Create `src/main/kotlin/com/yourname/releasenotegenerator/agent/ReleaseNotesGraph.kt`:

```kotlin
package com.yourname.releasenotegenerator.agent

import com.yourname.releasenotegenerator.agent.nodes.*
import com.yourname.releasenotegenerator.anthropic.AnthropicClientInterface
import com.yourname.releasenotegenerator.github.GitHubCommitFetcher
import com.yourname.releasenotegenerator.rag.RagService
import org.bsc.langgraph4j.StateGraph
import org.bsc.langgraph4j.StateGraph.END
import org.bsc.langgraph4j.StateGraph.START
import org.bsc.langgraph4j.action.AsyncNodeAction.node_async
import org.springframework.stereotype.Component

@Component
class ReleaseNotesGraph(
    private val fetcher: GitHubCommitFetcher,
    private val llm: AnthropicClientInterface,
    private val ragService: RagService? = null
) {
    fun build(): StateGraph<ReleaseNotesState> {
        // node_async() wraps our sync NodeAction for LangGraph4j 1.5.x which requires AsyncNodeAction
        return StateGraph(::ReleaseNotesState)
            .addNode("fetch",    node_async(FetchNode(fetcher)))
            .addNode("classify", node_async(ClassifyNode(llm)))
            .addNode("filter",   node_async(FilterNode()))
            .addNode("draft",    node_async(DraftNode(llm, ragService)))
            .addNode("review",   node_async(ReviewNode(llm)))
            .addEdge(START,      "fetch")
            .addEdge("fetch",    "classify")
            .addEdge("classify", "filter")
            .addEdge("filter",   "draft")
            .addEdge("draft",    "review")
            .addEdge("review",   END)
    }
}
```

Create `src/main/kotlin/com/yourname/releasenotegenerator/service/AgentReleaseNotesService.kt`:

```kotlin
package com.yourname.releasenotegenerator.service

import com.yourname.releasenotegenerator.agent.ReleaseNotesGraph
import com.yourname.releasenotegenerator.model.CommitInfo
import com.yourname.releasenotegenerator.model.GenerateResponse
import com.yourname.releasenotegenerator.model.ResponseMetadata
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service

@Service
class AgentReleaseNotesService(
    private val graph: ReleaseNotesGraph,
    @Value("\${app.model:claude-sonnet-4-5}") private val model: String
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Cacheable("releaseNotes", key = "'agent:' + #repo + ':' + #fromRef + ':' + #toRef")
    fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse =
        generateFromCommits(repo, fromRef, toRef, emptyList())

    internal fun generateFromCommits(repo: String, fromRef: String, toRef: String, commits: List<CommitInfo>): GenerateResponse {
        val compiled = graph.build().compile()
        val initialState = buildMap<String, Any> {
            put("repo", repo); put("fromRef", fromRef); put("toRef", toRef)
            if (commits.isNotEmpty()) put("commits", commits)
        }
        val finalState = compiled.invoke(initialState)
            .orElseThrow { RuntimeException("Agent graph returned no state") }

        return GenerateResponse(
            repo, fromRef, toRef, finalState.releaseNotes,
            ResponseMetadata(finalState.commits.size, model, finalState.totalInputTokens,
                finalState.totalOutputTokens, finalState.totalCostUsd, finalState.totalLatencyMs)
        )
    }
}
```

Update your controller to support both modes:
```kotlin
val response = when (mode) {
    "agent" -> agentService.generate(request.repo, request.fromRef, request.toRef)
    else    -> naiveService.generate(request.repo, request.fromRef, request.toRef)
}
```

And inject `agentService: AgentReleaseNotesService` into the controller constructor.

Test agent mode:
```bash
curl -s -X POST "http://localhost:8080/api/v1/generate?mode=agent" \
  -H "Content-Type: application/json" \
  -d '{"repo":"pallets/flask","fromRef":"2.3.0","toRef":"2.3.2"}' | jq .
```

Now run your eval suite (Phase 2) against agent mode and compare the report to your Phase 1 baseline. *That* comparison — naive vs agent, with real numbers on accuracy and cost — is the payoff for building the eval suite earlier. You're not guessing the agent is better; you can prove it.

**What you just learned:** an **agent** is not magic — it's the old idea of "break a big job into small focused steps" applied to model calls. Each step does one thing well, you use a cheap model where the task is simple (classify, review) and the expensive model only where quality matters (draft). Smaller, focused prompts beat one giant prompt, *and* cost less.

One thing still bugs us: run the agent on Flask today and React tomorrow, and the two outputs may look stylistically unrelated — different tone, different formatting. There's nothing telling the model "this is *our* house style." Phase 5 gives it a memory.

---

# Phase 5 — RAG (Style Consistency)

## What we are building

Here is the problem: if you generate release notes for Flask today and React tomorrow, the two outputs might look completely different. Different heading styles. Different bullet formats. Different tone. Not because the model is bad — but because nothing is telling it "this is the style we use here".

**RAG** (Retrieval-Augmented Generation) solves this. Before writing, the system finds the 3 most similar past releases and shows them to the model: "here are examples — match this style."

The analogy: imagine you hire a contractor to write your team's blog posts. You hand them your last 10 posts and say "write like this". You haven't changed the contractor (the model). You've just given them context. That is RAG.

### First, what is an embedding? (the part everyone finds spooky)

An **embedding** is just a list of numbers that captures the *meaning* of a piece of text. A separate AI model (we use Voyage AI) reads your text and outputs this list.

The magic property is this: **texts that mean similar things get similar numbers.** Imagine a tiny 3-number version:

```
"fix login bug"        →  [0.91, 0.10, 0.04]
"repair sign-in error" →  [0.89, 0.12, 0.05]   ← almost the same numbers (similar meaning!)
"add dark mode"        →  [0.05, 0.88, 0.20]   ← very different numbers (different meaning)
```

Notice "fix login bug" and "repair sign-in error" share no words, yet their numbers are nearly identical — because they *mean* the same thing. That's the whole point. Search by meaning, not by keyword. Real embeddings use 1024 numbers instead of 3, but the idea is exactly this.

The process:
1. Turn the current commit list into a vector (those 1024 numbers representing its meaning)
2. Search a database for stored vectors that are closest to this one — i.e. past releases that were *about similar things*
3. Retrieve the corresponding release notes and inject them into the prompt as style examples

The closeness between two vectors is called **cosine similarity**. Picture each vector as an arrow pointing out from the centre of a room. If two arrows point in nearly the same direction, the texts mean similar things (similarity near `1.0`). If they point in unrelated directions, the texts are unrelated (similarity near `0`). pgvector does this angle calculation for you inside the database — that's what the `<=>` operator in the SQL below is.

## Step 1 — Set up Flyway and the database

Flyway manages database schema changes. Instead of running SQL manually, you write migration files and Flyway runs them in order.

**Important:** Spring Boot 4 removed Flyway's automatic setup. You must configure it manually.

Create `src/main/kotlin/com/yourname/releasenotegenerator/config/FlywayConfig.kt`:

```kotlin
package com.yourname.releasenotegenerator.config

import org.flywaydb.core.Flyway
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import javax.sql.DataSource

@Configuration
class FlywayConfig(private val dataSource: DataSource) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun flyway(): Flyway {
        log.info("Running Flyway migrations...")
        val flyway = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
        val result = flyway.migrate()
        log.info("Flyway: {} migration(s) applied", result.migrationsExecuted)
        return flyway
    }
}
```

Create the migration file at `src/main/resources/db/migration/V1__create_release_notes_examples.sql`:

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS release_notes_examples (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repo          VARCHAR(255) NOT NULL,
    from_ref      VARCHAR(100) NOT NULL,
    to_ref        VARCHAR(100) NOT NULL,
    release_notes TEXT NOT NULL,
    embedding     vector(1024) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- IVFFlat index for fast similarity search
CREATE INDEX IF NOT EXISTS idx_examples_embedding
    ON release_notes_examples
    USING ivfflat (embedding vector_cosine_ops)
    WITH (lists = 100);
```

## Step 2 — Embedding client

Create `src/main/kotlin/com/yourname/releasenotegenerator/rag/EmbeddingClient.kt`:

```kotlin
package com.yourname.releasenotegenerator.rag

interface EmbeddingClient {
    fun embed(text: String): FloatArray
}
```

Create `src/main/kotlin/com/yourname/releasenotegenerator/rag/VoyageAiEmbeddingClient.kt`:

```kotlin
package com.yourname.releasenotegenerator.rag

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

@Component
class VoyageAiEmbeddingClient(
    @Value("\${voyage.api-key}") private val apiKey: String
) : EmbeddingClient {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client = RestClient.builder()
        .baseUrl("https://api.voyageai.com")
        .defaultHeader("Authorization", "Bearer $apiKey")
        .defaultHeader("Content-Type", "application/json")
        .build()

    override fun embed(text: String): FloatArray {
        val response = client.post()
            .uri("/v1/embeddings")
            .body(mapOf("model" to "voyage-3", "input" to listOf(text.take(8000))))
            .retrieve()
            .body(EmbeddingResponse::class.java)
            ?: error("Voyage AI returned null")
        return response.data.first().embedding.toFloatArray()
    }

    data class EmbeddingResponse(val data: List<EmbeddingData>)
    data class EmbeddingData(val embedding: List<Float>)
}
```

## Step 3 — The example store

Create `src/main/kotlin/com/yourname/releasenotegenerator/rag/ExampleStore.kt`:

```kotlin
package com.yourname.releasenotegenerator.rag

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.DependsOn
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional

data class ReleaseNotesExample(
    val repo: String, val fromRef: String, val toRef: String,
    val releaseNotes: String, val similarity: Double = 0.0
)

@Repository
@DependsOn("flyway")  // makes sure the migration runs before this bean tries to use the table
class ExampleStore(private val jdbc: JdbcTemplate) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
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
                rs.getString("repo"), rs.getString("from_ref"),
                rs.getString("to_ref"), rs.getString("release_notes"),
                rs.getDouble("similarity")
            )},
            vectorLiteral, vectorLiteral, k)
    }

    fun existsFor(repo: String, fromRef: String, toRef: String): Boolean =
        (jdbc.queryForObject("SELECT COUNT(*) FROM release_notes_examples WHERE repo=? AND from_ref=? AND to_ref=?",
            Int::class.java, repo, fromRef, toRef) ?: 0) > 0

    fun count(): Int = jdbc.queryForObject("SELECT COUNT(*) FROM release_notes_examples", Int::class.java) ?: 0
}
```

## Step 4 — The RAG service

Create `src/main/kotlin/com/yourname/releasenotegenerator/rag/RagService.kt`:

```kotlin
package com.yourname.releasenotegenerator.rag

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class RagService(
    private val embeddingClient: EmbeddingClient,
    private val store: ExampleStore
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun store(repo: String, fromRef: String, toRef: String, releaseNotes: String) {
        if (store.existsFor(repo, fromRef, toRef)) return  // already stored — skip
        val embedding = embeddingClient.embed(releaseNotes)
        store.save(ReleaseNotesExample(repo, fromRef, toRef, releaseNotes), embedding)
        log.info("Stored RAG example for {} {}→{} (total: {})", repo, fromRef, toRef, store.count())
    }

    fun retrieveSimilar(queryText: String, k: Int = 3): List<ReleaseNotesExample> {
        if (store.count() == 0) return emptyList()
        val embedding = embeddingClient.embed(queryText)
        val results = store.findSimilar(embedding, k)
        log.info("RAG retrieved {} examples (store size: {})", results.size, store.count())
        return results
    }

    fun storeCount(): Int = store.count()
}
```

## Step 5 — The seeder

Create `src/main/resources/samples/phase1/` directory and add 5 Markdown files — one per repo you tested in Phase 1. Name them like `flask-2.3.0-to-2.3.2.md` and paste the release notes you generated.

Create `src/main/kotlin/com/yourname/releasenotegenerator/rag/RagSeeder.kt`:

```kotlin
package com.yourname.releasenotegenerator.rag

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.stereotype.Component

@Component
class RagSeeder(
    private val ragService: RagService,
    @Value("\${rag.seeder.enabled:true}") private val enabled: Boolean
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val samples = listOf(
        Triple("pallets/flask",               "2.3.0",  "2.3.2"),
        Triple("JetBrains/kotlin",            "v1.9.0", "v1.9.10"),
        Triple("facebook/react",              "v18.2.0","v18.3.0"),
        Triple("langchain4j/langchain4j",     "0.34.0", "0.35.0"),
        Triple("spring-projects/spring-boot", "v3.1.0", "v3.1.1")
    )

    private val filenames = listOf(
        "flask-2.3.0-to-2.3.2.md",
        "kotlin-v1.9.0-to-v1.9.10.md",
        "react-v18.2.0-to-v18.3.0.md",
        "langchain4j-0.34.0-to-0.35.0.md",
        "spring-boot-v3.1.0-to-v3.1.1.md"
    )

    @PostConstruct
    fun seed() {
        if (!enabled) return
        log.info("RAG store has {} examples — seeding samples", ragService.storeCount())
        val resolver = PathMatchingResourcePatternResolver()
        samples.forEachIndexed { i, (repo, from, to) ->
            try {
                val resource = resolver.getResource("classpath:samples/phase1/${filenames[i]}")
                if (resource.exists()) {
                    ragService.store(repo, from, to, resource.inputStream.bufferedReader().readText())
                }
            } catch (e: Exception) {
                log.warn("Failed to seed ${filenames[i]}: ${e.message}")
            }
        }
        log.info("RAG seeder complete. Store now has {} examples.", ragService.storeCount())
    }
}
```

Restart the app. You should see in the logs:
```
RAG store has 0 examples — seeding samples
Stored RAG example for pallets/flask 2.3.0→2.3.2 (total: 1)
...
RAG seeder complete. Store now has 5 examples.
```

Make a request in agent mode and watch for this line:
```
[DraftNode] RAG injecting 3 style examples (similarities: 0.772, 0.349, 0.316)
```

When you see that line, Phase 5 is working.

**What you just learned:** RAG is not training and it's not magic — it's "look up relevant examples, paste them into the prompt." The model's weights never change. You just gave it better context at the moment it writes. And because the store grows every time you generate, the system quietly gets more consistent the more you use it.

Your system is now *capable*. The last engineering question is the one your finance team will ask: **is it efficient?** Phase 6 makes it faster and cheaper — and proves it with before/after numbers.

---

# Phase 6 — Make it Faster and Cheaper

## What we are building

Three targeted improvements, each with a number proving it works:

1. **Model routing** — use the cheap model for small repos, expensive model for large ones
2. **Embedding cache** — remember embedding results so the same text isn't sent to Voyage AI twice
3. **Response cache** — remember full responses so the same repo+version range is never generated twice

## Optimization 1 — Model routing

Create `src/main/kotlin/com/yourname/releasenotegenerator/optimization/ModelRouter.kt`:

```kotlin
package com.yourname.releasenotegenerator.optimization

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

@Component
class ModelRouter(
    @Value("\${app.model.routing.enabled:true}")           val enabled: Boolean,
    @Value("\${app.model.routing.small-repo-threshold:25}") val threshold: Int,
    @Value("\${app.model:claude-sonnet-4-5}")               val defaultModel: String
) {
    private val log = LoggerFactory.getLogger(javaClass)
    companion object { const val CHEAP_MODEL = "claude-haiku-4-5" }

    fun selectModel(commitCount: Int): String {
        if (!enabled) return defaultModel
        val model = if (commitCount <= threshold) CHEAP_MODEL else defaultModel
        log.debug("ModelRouter: {} commits → {}", commitCount, model)
        return model
    }

    fun isCheapModel(model: String) = model == CHEAP_MODEL
}
```

In `NaiveReleaseNotesService`, add `private val modelRouter: ModelRouter? = null` to the constructor and use it:

```kotlin
val selectedModel = modelRouter?.selectModel(commits.size) ?: model
val llmResponse = anthropicClient.generate(systemPrompt, userPrompt, selectedModel)
```

In `DraftNode`, do the same:
```kotlin
class DraftNode(private val llm: AnthropicClientInterface, private val rag: RagService? = null, private val modelRouter: ModelRouter? = null)
// ...
val draftModel = modelRouter?.selectModel(filtered.size) ?: DRAFT_MODEL
```

Pass `modelRouter` through `ReleaseNotesGraph` to `DraftNode`.

**Result:** Flask (15 commits) now routes to Haiku. Cost drops from $0.0029 to $0.0008 — 74% cheaper.

## Optimization 2 — Embedding cache

Create `src/main/kotlin/com/yourname/releasenotegenerator/rag/CachingEmbeddingClient.kt`:

```kotlin
package com.yourname.releasenotegenerator.rag

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.util.Collections

@Primary  // replaces VoyageAiEmbeddingClient as the default EmbeddingClient
@Component
class CachingEmbeddingClient(private val delegate: VoyageAiEmbeddingClient) : EmbeddingClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val cache: MutableMap<String, FloatArray> = Collections.synchronizedMap(
        object : LinkedHashMap<String, FloatArray>(512, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, FloatArray>) = size > 500
        }
    )

    override fun embed(text: String): FloatArray {
        val key = sha256(text)
        val cached = cache[key]
        if (cached != null) { log.debug("Embedding cache HIT"); return cached }
        log.info("Embedding cache MISS — calling Voyage AI")
        val start = System.currentTimeMillis()
        val result = delegate.embed(text)
        log.info("Embedding fetched in {}ms — caching", System.currentTimeMillis() - start)
        cache[key] = result
        return result
    }

    fun cacheSize(): Int = cache.size

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
```

Remove `@Primary` from `VoyageAiEmbeddingClient` since `CachingEmbeddingClient` is now the primary.

**Result:** Second embed of the same text: 448ms → 1ms (448× faster).

## Optimization 3 — Response cache

Create `src/main/kotlin/com/yourname/releasenotegenerator/config/CacheConfig.kt`:

```kotlin
package com.yourname.releasenotegenerator.config

import com.github.benmanes.caffeine.cache.Caffeine
import org.springframework.cache.caffeine.CaffeineCache
import org.springframework.cache.support.SimpleCacheManager
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.TimeUnit

@Configuration
class CacheConfig {
    @Bean
    fun cacheManager(): SimpleCacheManager {
        val releaseNotesCache = CaffeineCache("releaseNotes",
            Caffeine.newBuilder()
                .maximumSize(500)
                .expireAfterWrite(4, TimeUnit.HOURS)  // a release between two fixed tags never changes
                .recordStats()
                .build())
        return SimpleCacheManager().also { it.setCaches(listOf(releaseNotesCache)) }
    }
}
```

Add `@EnableCaching` to your main application class:
```kotlin
@SpringBootApplication
@EnableCaching
class ReleaseNoteGeneratorApplication
```

Add `@Cacheable` to both services:
```kotlin
@Cacheable("releaseNotes", key = "#repo + ':' + #fromRef + ':' + #toRef")
fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse { ... }
```

**Result:** Second request for the same repo/range: 2091ms → 0ms, $0.00 cost.

**What you just learned:** the three classic levers for any AI system's cost and speed — **route** to a cheaper model when the task is easy, **cache** anything you might compute twice, and remember that the cheapest call is the one you never make. Notice you could *prove* each win because you'd been tracking cost and latency since Phase 1. The measurement made the optimisation possible.

The system is built. The last phase isn't code — it's making sure someone else (a teammate, an interviewer, future-you) can understand what you built.

---

# Phase 7 — Polish

## What we are building

The code is done. This phase is about making it explainable to someone who hasn't seen the code.

Write three things:

**A README.md** — what the project does, how to run it, what each phase added, the benchmark numbers. An interviewer should be able to understand what you built in 5 minutes without running it.

**A blog post** — your explanation of why you built each phase and what you learned. Written in plain English. This demonstrates you understand *why* you made each decision, not just *what* you built.

**Record a Loom** — a 5-minute screen recording. Show it working: make a curl request, show the output, switch to Langfuse and show the trace, run the eval. Concrete evidence it works.

> **Why this phase matters more than it looks.** In a portfolio or an interview, the engineer who can *explain* a system clearly beats the one who merely built it. The README and the blog post are where you show you understood the *decisions*, not just the syntax. Don't skip this — it's the difference between "I followed a tutorial" and "I can build AI systems."

---

# Checklist — Is your system complete?

Go through this before you show it to anyone:

**Phase 1**
- [ ] `POST /api/v1/generate` returns release notes for a real GitHub repo
- [ ] Response includes `metadata` with cost and latency

**Phase 2**
- [ ] `./gradlew evalRun` runs without crashing
- [ ] A report file appears in `evals/runs/` with scores

**Phase 3**
- [ ] Traces appear in Langfuse after making a request
- [ ] Log lines include `trace_id` as a JSON field

**Phase 4**
- [ ] `?mode=agent` returns release notes
- [ ] Logs show all 5 nodes running: Fetch, Classify, Filter, Draft, Review

**Phase 5**
- [ ] App starts and logs "RAG seeder complete: 5 examples stored"
- [ ] Agent mode logs "RAG injecting 3 style examples"

**Phase 6**
- [ ] Small repos (< 25 commits) log "model: claude-haiku-4-5" in the response metadata
- [ ] Second identical request is faster and shows no LLM cost

**Phase 7**
- [ ] README is readable by someone who never saw the code
- [ ] Loom exists and shows the system working end to end

---

# Common mistakes to avoid

**Not clearing the MDC trace ID.** If `TraceContext.clear()` isn't in a `finally` block, an exception can leave a stale trace ID in the thread. The next request on the same thread inherits it. Always use `try { ... } finally { TraceContext.clear() }`.

**Using `@WebMvcTest` for controller tests.** Spring Boot 4 removed it entirely. Use `MockMvcBuilders.standaloneSetup(controller)` instead.

**Not adding `@DependsOn("flyway")` to ExampleStore.** Spring Boot 4 doesn't wire Flyway automatically. Without `@DependsOn`, Spring can create `ExampleStore` before the migration has run, and the table won't exist yet.

**Calling `generate()` from inside the same service class.** `@Cacheable` works through Spring's proxy. If service A calls its own `generate()` method internally, it bypasses the proxy and the cache is never checked. Only calls coming from *outside* the class go through the cache.

**Storing a self-referencing node action.** If `DraftNode` or another node stores a reference to the `ReleaseNotesGraph` or `AgentReleaseNotesService`, you'll get a circular dependency at startup. Keep node classes lightweight — they take only what they need (llm, ragService).

---

# What you have built

By following this tutorial you have:

- A working AI service that generates real release notes from real GitHub history
- An eval suite that measures quality with numbers, not guesses
- Full observability — every AI call is logged with cost, tokens, and latency
- A 5-step agent pipeline that produces cleaner output than a single prompt
- A RAG system that keeps style consistent over time and improves with each use
- Three measurable optimisations proving the system is efficient

More importantly, you have a foundation. Every pattern here — the interface/decorator/primary pattern for tracing, the fire-and-forget queue for observability, the eval-before-optimise discipline — applies to any AI backend system you build next.

---

*Source code: https://github.com/darothub/ReleaseNoteGenerator*
