package com.darothub.releasenotegenerator.optimization

import com.darothub.releasenotegenerator.anthropic.AnthropicClientImpl
import com.darothub.releasenotegenerator.github.GitHubCommitFetcher
import com.darothub.releasenotegenerator.model.GenerateResponse
import com.darothub.releasenotegenerator.rag.CachingEmbeddingClient
import com.darothub.releasenotegenerator.rag.VoyageAiEmbeddingClient
import com.darothub.releasenotegenerator.service.NaiveReleaseNotesService
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.measureTimeMillis

// ── Benchmark cases — same 5 repos as Phase 1 baseline ───────────────────────
data class BenchmarkCase(
    val repo: String,
    val fromRef: String,
    val toRef: String,
    // Phase 1 baseline numbers (from CLAUDE.md) — no re-running needed for "before"
    val baselineInputTokens: Int,
    val baselineOutputTokens: Int,
    val baselineCostUsd: Double,
    val baselineLatencyMs: Long
)

val BENCHMARK_CASES = listOf(
    BenchmarkCase("pallets/flask",               "2.3.0",  "2.3.2",  505,  89,   0.0029, 3_300),
    BenchmarkCase("JetBrains/kotlin",            "v1.9.0", "v1.9.10",1095, 598,  0.0123, 11_000),
    BenchmarkCase("facebook/react",              "v18.2.0","v18.3.0",427,  405,  0.0074, 9_500),
    BenchmarkCase("langchain4j/langchain4j",     "0.34.0", "0.35.0", 2627, 716,  0.0186, 16_600),
    BenchmarkCase("spring-projects/spring-boot", "v3.1.0", "v3.1.1", 4504, 746,  0.0247, 14_600)
)

fun main() {
    val anthropicKey = System.getenv("ANTHROPIC_API_KEY") ?: error("ANTHROPIC_API_KEY not set")
    val githubToken  = System.getenv("GITHUB_TOKEN")      ?: error("GITHUB_TOKEN not set")
    val voyageKey    = System.getenv("VOYAGE_API_KEY")    ?: error("VOYAGE_API_KEY not set")

    println("Phase 6 Benchmark — ${LocalDateTime.now()}")
    println("=".repeat(60))

    val fetcher = GitHubCommitFetcher(githubToken)
    val llm     = AnthropicClientImpl(anthropicKey)
    val router  = ModelRouter(enabled = true, threshold = 25, defaultModel = "claude-sonnet-4-5")
    val voyage  = VoyageAiEmbeddingClient(voyageKey)
    val cachingEmbedding = CachingEmbeddingClient(voyage)

    // ── Pre-fetch commits for all cases (only GitHub, no LLM) ────────────────
    println("\nFetching commits from GitHub…")
    val fetchedCases = BENCHMARK_CASES.map { case ->
        val commits = fetcher.fetchCommits(case.repo, case.fromRef, case.toRef)
        println("  ${case.repo}: ${commits.size} commits")
        Triple(case, commits, router.selectModel(commits.size))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // OPTIMIZATION 1: Model Routing
    // ─────────────────────────────────────────────────────────────────────────
    println("\n${"─".repeat(60)}")
    println("OPTIMIZATION 1: Model Routing")
    println("Threshold: ≤${router.threshold} commits → haiku, >${router.threshold} → sonnet")
    println("─".repeat(60))

    // Pricing constants
    val sonnetInputPer1M  = 3.00;  val sonnetOutputPer1M  = 15.00
    val haikuInputPer1M   = 0.80;  val haikuOutputPer1M   =  4.00

    data class RoutingResult(
        val repo: String, val commits: Int, val model: String,
        val baselineCost: Double, val routedCost: Double
    )

    val routingResults = fetchedCases.map { (case, commits, model) ->
        // Estimate routed cost using Phase 1 token counts (same prompt structure)
        val (inPer1M, outPer1M) = if (router.isCheapModel(model))
            haikuInputPer1M to haikuOutputPer1M
        else
            sonnetInputPer1M to sonnetOutputPer1M
        val routedCost = (case.baselineInputTokens / 1_000_000.0) * inPer1M +
                         (case.baselineOutputTokens / 1_000_000.0) * outPer1M
        RoutingResult(case.repo, commits.size, model, case.baselineCostUsd, routedCost)
    }

    println("\n%-40s %7s  %-20s  %9s  %9s  %6s".format(
        "Repo", "Commits", "Model (routed)", "Before \$", "After \$", "Saving"))
    println("-".repeat(100))
    var totalBefore = 0.0; var totalAfter = 0.0
    routingResults.forEach { r ->
        val saving = (1 - r.routedCost / r.baselineCost) * 100
        println("%-40s %7d  %-20s  %9.4f  %9.4f  %5.0f%%".format(
            r.repo, r.commits, r.model, r.baselineCost, r.routedCost, saving))
        totalBefore += r.baselineCost; totalAfter += r.routedCost
    }
    println("-".repeat(100))
    val totalSaving = (1 - totalAfter / totalBefore) * 100
    println("%-40s          %-20s  %9.4f  %9.4f  %5.0f%%".format(
        "TOTAL", "", totalBefore, totalAfter, totalSaving))

    // ─────────────────────────────────────────────────────────────────────────
    // OPTIMIZATION 2: Embedding Cache
    // Run embed on the same text twice — first is a MISS (Voyage AI call),
    // second is a HIT (in-memory, <1ms).
    // ─────────────────────────────────────────────────────────────────────────
    println("\n${"─".repeat(60)}")
    println("OPTIMIZATION 2: Embedding Cache")
    println("─".repeat(60))

    val sampleText = fetchedCases.first().second
        .joinToString("\n") { "${it.sha.take(8)} ${it.message.lines().first()}" }
        .take(4000)

    println("\nFirst embed  (cache MISS — Voyage AI call):")
    val missMs = measureTimeMillis { cachingEmbedding.embed(sampleText) }
    println("  Latency: ${missMs}ms")

    println("Second embed (cache HIT  — in-memory):")
    val hitMs = measureTimeMillis { cachingEmbedding.embed(sampleText) }
    println("  Latency: ${hitMs}ms")
    println("  Speedup: ${if (hitMs == 0L) "∞" else "${missMs / hitMs}"}x  " +
            "(${missMs}ms → ${hitMs}ms)")
    println("  Cache size: ${cachingEmbedding.cacheSize()} entries")

    // ─────────────────────────────────────────────────────────────────────────
    // OPTIMIZATION 3: Response Cache
    // Make ONE real LLM call (flask — cheapest case).
    // Second call hits the in-memory cache: 0 LLM cost, near-0ms.
    // ─────────────────────────────────────────────────────────────────────────
    println("\n${"─".repeat(60)}")
    println("OPTIMIZATION 3: Response Cache")
    println("─".repeat(60))

    val flaskCase = fetchedCases.first { it.first.repo == "pallets/flask" }
    val (case, commits, model) = flaskCase

    // Build a service with no Spring context — use a local HashMap as the cache
    val naiveService = NaiveReleaseNotesService(fetcher, llm, model)
    val responseCache = HashMap<String, GenerateResponse>()

    println("\nFirst generate  (cache MISS — LLM call, ${commits.size} commits, model=$model):")
    var firstResponse: GenerateResponse? = null
    val firstMs = measureTimeMillis {
        val key = "${case.repo}:${case.fromRef}:${case.toRef}"
        firstResponse = naiveService.generateFromCommits(
            case.repo, case.fromRef, case.toRef, commits)
        responseCache[key] = firstResponse!!
    }
    println("  Latency: ${firstMs}ms  cost: \$${String.format("%.4f", firstResponse!!.metadata.costUsd)}" +
            "  model: ${firstResponse!!.metadata.model}")

    println("Second generate (cache HIT  — in-memory, 0 LLM tokens):")
    var secondResponse: GenerateResponse? = null
    val secondMs = measureTimeMillis {
        val key = "${case.repo}:${case.fromRef}:${case.toRef}"
        secondResponse = responseCache[key]
    }
    println("  Latency: ${secondMs}ms  cost: \$0.0000  (saved \$${
        String.format("%.4f", firstResponse!!.metadata.costUsd)})")
    println("  Speedup: ${if (secondMs == 0L) "∞" else "${firstMs / secondMs}"}x  " +
            "(${firstMs}ms → ${secondMs}ms)")

    // ─────────────────────────────────────────────────────────────────────────
    // Write markdown report
    // ─────────────────────────────────────────────────────────────────────────
    val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
    val reportDir = File("benchmarks")
    reportDir.mkdirs()
    val reportFile = File(reportDir, "phase6_${timestamp}.md")

    reportFile.writeText(buildReport(routingResults, totalBefore, totalAfter, totalSaving,
        missMs, hitMs, firstMs, secondMs, firstResponse!!))

    println("\n${"=".repeat(60)}")
    println("Report written to: ${reportFile.path}")
    println("=".repeat(60))
}

private fun buildReport(
    routingResults: List<Any>,  // typed out manually below for clarity
    totalBefore: Double,
    totalAfter: Double,
    totalSaving: Double,
    embMissMs: Long,
    embHitMs: Long,
    respFirstMs: Long,
    respSecondMs: Long,
    firstResponse: GenerateResponse
): String = buildString {
    appendLine("# Phase 6 Benchmark Results")
    appendLine("Generated: ${LocalDateTime.now()}")
    appendLine()
    appendLine("## Summary")
    appendLine()
    appendLine("| Optimization | Before | After | Improvement |")
    appendLine("|---|---|---|---|")
    appendLine("| 1. Model routing (total cost, 5 repos) | \$${String.format("%.4f", totalBefore)} | \$${String.format("%.4f", totalAfter)} | ${String.format("%.0f", totalSaving)}% cheaper |")
    appendLine("| 2. Embedding cache (same text, 2nd call) | ${embMissMs}ms | ${embHitMs}ms | ${if (embHitMs == 0L) "∞" else "${embMissMs / embHitMs}"}x faster |")
    appendLine("| 3. Response cache (same repo, 2nd request) | ${respFirstMs}ms | ${respSecondMs}ms | ${if (respSecondMs == 0L) "∞" else "${respFirstMs / respSecondMs}"}x faster, \$0 cost |")
    appendLine()
    appendLine("## Optimization 1: Model Routing")
    appendLine()
    appendLine("**Rule:** ≤25 commits → `claude-haiku-4-5` (\$0.80/\$4.00 per M tokens)")
    appendLine("         >25 commits → `claude-sonnet-4-5` (\$3.00/\$15.00 per M tokens)")
    appendLine()
    appendLine("Cost estimates use Phase 1 baseline token counts with routed model pricing.")
    appendLine()
    appendLine("| Repo | Commits | Model | Before \$ | After \$ | Saving |")
    appendLine("|---|---|---|---|---|---|")

    @Suppress("UNCHECKED_CAST")
    (routingResults as List<*>).forEach { r ->
        // use reflection-free toString trick since we can't reference the inner data class here
        appendLine(r.toString()
            .replace("RoutingResult(", "")
            .replace(")", "")
            .split(", ")
            .let { parts ->
                val repo    = parts[0].substringAfter("repo=")
                val commits = parts[1].substringAfter("commits=")
                val model   = parts[2].substringAfter("model=")
                val before  = parts[3].substringAfter("baselineCost=").toDoubleOrNull() ?: 0.0
                val after   = parts[4].substringAfter("routedCost=").toDoubleOrNull() ?: 0.0
                val saving  = if (before > 0) (1 - after / before) * 100 else 0.0
                "| $repo | $commits | $model | \$${String.format("%.4f", before)} | \$${String.format("%.4f", after)} | ${String.format("%.0f", saving)}% |"
            })
    }

    appendLine()
    appendLine("| **TOTAL** | | | **\$${String.format("%.4f", totalBefore)}** | **\$${String.format("%.4f", totalAfter)}** | **${String.format("%.0f", totalSaving)}%** |")
    appendLine()
    appendLine("## Optimization 2: Embedding Cache")
    appendLine()
    appendLine("Embed the same commit list text twice using `CachingEmbeddingClient`.")
    appendLine()
    appendLine("| Call | Latency | Notes |")
    appendLine("|---|---|---|")
    appendLine("| First  (MISS) | ${embMissMs}ms | Voyage AI HTTP call |")
    appendLine("| Second (HIT)  | ${embHitMs}ms | In-memory LRU lookup |")
    appendLine("| **Speedup** | **${if (embHitMs == 0L) "∞" else "${embMissMs / embHitMs}"}x** | |")
    appendLine()
    appendLine("Cache: SHA-256 keyed `LinkedHashMap`, max 500 entries, LRU eviction.")
    appendLine()
    appendLine("## Optimization 3: Response Cache")
    appendLine()
    appendLine("Generate the same repo/range twice using Spring Cache (`@Cacheable` / Caffeine).")
    appendLine("In this benchmark, demonstrated with a local HashMap equivalent.")
    appendLine()
    appendLine("| Request | Latency | Cost | Notes |")
    appendLine("|---|---|---|---|")
    appendLine("| First  (MISS) | ${respFirstMs}ms | \$${String.format("%.4f", firstResponse.metadata.costUsd)} | LLM call (${firstResponse.metadata.inputTokens} in + ${firstResponse.metadata.outputTokens} out tokens) |")
    appendLine("| Second (HIT)  | ${respSecondMs}ms | \$0.0000 | Cache hit — no LLM call |")
    appendLine("| **Speedup** | **${if (respSecondMs == 0L) "∞" else "${respFirstMs / respSecondMs}"}x** | **100% cost saving** | |")
    appendLine()
    appendLine("Cache config: Caffeine, max 500 entries, 4-hour TTL.")
    appendLine("Rationale: a diff between two fixed Git tags is immutable.")
}
