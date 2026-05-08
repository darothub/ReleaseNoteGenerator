package com.darothub.releasenotegenerator.eval

import com.darothub.releasenotegenerator.anthropic.AnthropicClientImpl
import com.darothub.releasenotegenerator.github.GitHubCommitFetcher
import com.darothub.releasenotegenerator.model.CommitInfo
import com.darothub.releasenotegenerator.service.NaiveReleaseNotesService
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Paths
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private val log = LoggerFactory.getLogger("EvalRunner")

fun main() {
    val apiKey      = System.getenv("ANTHROPIC_API_KEY") ?: error("ANTHROPIC_API_KEY env var not set")
    val githubToken = System.getenv("GITHUB_TOKEN")      ?: error("GITHUB_TOKEN env var not set")

    // Wire up services directly — no Spring context needed for the eval runner
    val githubFetcher   = GitHubCommitFetcher(githubToken)
    val anthropicClient = AnthropicClientImpl(apiKey)
    val service         = NaiveReleaseNotesService(githubFetcher, anthropicClient, "claude-sonnet-4-5")
    val checker         = DeterministicChecker()
    val judge           = LlmJudge(anthropicClient)
    val reportWriter    = EvalReportWriter()

    val testCases: List<TestCase>        = loadTestCases()
    val variants:  List<PromptVariant>  = loadPromptVariants()

    log.info("Loaded {} test cases × {} prompt variants = {} evals",
        testCases.size, variants.size, testCases.size * variants.size)

    val allResults = mutableListOf<EvalResult>()

    testCases.forEachIndexed { i, tc ->
        log.info("[{}/{}] Fetching commits for {} {}→{}", i + 1, testCases.size, tc.repo, tc.fromRef, tc.toRef)

        // Fetch commits ONCE per test case; reuse for all variants (saves N GitHub API calls)
        val commits: List<CommitInfo> = try {
            githubFetcher.fetchCommits(tc.repo, tc.fromRef, tc.toRef)
        } catch (e: Exception) {
            log.error("  ❌ Could not fetch commits for {}: {}", tc.id, e.message)
            // If we can't fetch commits, record an error result for every variant and skip
            variants.forEach { v ->
                allResults += EvalResult(
                    testCase = tc,
                    promptVariant = v.name,
                    error = "GitHub fetch failed: ${e.message}"
                )
            }
            return@forEachIndexed
        }

        log.info("  → {} commits; running {} variants", commits.size, variants.size)

        variants.forEach { variant: PromptVariant ->
            log.info("  [{}] variant={}", tc.id, variant.name)
            val result = runEval(tc, variant, commits, service, checker, judge)
            allResults += result
        }
    }

    val run = EvalRun(
        timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")),
        model = "claude-sonnet-4-5",
        results = allResults
    )

    val reportPath = reportWriter.write(run)

    println()
    println("════════════════════════════════════════════════════════")
    println(" EVAL COMPLETE")
    println("════════════════════════════════════════════════════════")
    println(" Test cases : ${testCases.size}")
    println(" Variants   : ${variants.map { v: PromptVariant -> v.name }.joinToString(", ")}")
    println(" Total evals: ${run.passed}/${run.totalCases} passed  (${run.errored} errored)")
    println(" Total cost : \$${String.format("%.4f", run.totalCostUsd)}")
    println()
    println(" ┌─────────────────────────────────────────────────────")
    println(" │ Variant comparison")
    println(" ├──────────────┬───────┬─────────┬──────────┬─────────")
    println(" │ Variant      │  Det  │ Accuracy│ Complete │ Clarity ")
    println(" ├──────────────┼───────┼─────────┼──────────┼─────────")
    run.byVariant.entries.sortedBy { it.key }.forEach { (name, stats) ->
        val det  = if (stats.avgDetScore.isNaN())          " —   " else String.format("%.1f/5", stats.avgDetScore)
        val acc  = if (stats.avgJudgeAccuracy.isNaN())     "  —    " else String.format("  %.1f/5  ", stats.avgJudgeAccuracy)
        val comp = if (stats.avgJudgeCompleteness.isNaN()) "  —      " else String.format("   %.1f/5   ", stats.avgJudgeCompleteness)
        val clar = if (stats.avgJudgeClarity.isNaN())      " —    " else String.format(" %.1f/5  ", stats.avgJudgeClarity)
        println(" │ ${name.padEnd(12)} │ $det │$acc│$comp│$clar")
    }
    println(" └──────────────┴───────┴─────────┴──────────┴─────────")
    println()
    println(" Report: $reportPath")
    println("════════════════════════════════════════════════════════")
}

private fun runEval(
    tc: TestCase,
    variant: PromptVariant,
    commits: List<CommitInfo>,
    service: NaiveReleaseNotesService,
    checker: DeterministicChecker,
    judge: LlmJudge
): EvalResult {
    return try {
        // Generate using pre-fetched commits and this variant's system prompt
        val response = service.generateFromCommits(tc.repo, tc.fromRef, tc.toRef, commits, variant.systemPrompt)

        // Deterministic checks
        val detResult = checker.check(response.releaseNotes, tc.expectedKeyChanges, commits)

        // LLM judge (uses Haiku, cheap)
        val judgeScore = judge.judge(commits, response.releaseNotes)

        log.info(
            "    ✅ [{}] det={}/5  accuracy={}  completeness={}  clarity={}",
            variant.name,
            detResult.score,
            judgeScore?.factualAccuracy ?: "—",
            judgeScore?.completeness ?: "—",
            judgeScore?.clarity ?: "—"
        )

        EvalResult(
            testCase      = tc,
            promptVariant = variant.name,
            commits       = commits,
            releaseNotes  = response.releaseNotes,
            metadata      = response.metadata,
            deterministic = detResult,
            judgeScore    = judgeScore
        )
    } catch (e: Exception) {
        log.error("    ❌ [{}] {} failed: {}", variant.name, tc.id, e.message)
        EvalResult(testCase = tc, promptVariant = variant.name, error = e.message ?: "unknown error")
    }
}

// ── Loaders ───────────────────────────────────────────────────────────────────

private fun loadTestCases(): List<TestCase> {
    val mapper = ObjectMapper().registerKotlinModule()
    val dir = Paths.get("evals/testcases")

    if (!Files.exists(dir)) error("evals/testcases/ directory not found — run from project root")

    return Files.list(dir)
        .filter { it.toString().endsWith(".json") }
        .sorted()
        .map { path -> mapper.readValue<TestCase>(path.toFile()) }
        .toList()
        .also { log.info("Loaded {} test cases from {}", it.size, dir) }
}

// Load prompt variants from evals/prompts/*.txt.
// The filename (without extension) becomes the variant name.
// Files are sorted alphabetically: baseline, concise, detailed.
// Falls back to a single "baseline" variant if the directory is missing.
private fun loadPromptVariants(): List<PromptVariant> {
    val dir = Paths.get("evals/prompts")

    if (!Files.exists(dir)) {
        log.warn("evals/prompts/ not found — running with single built-in baseline prompt")
        return listOf(
            PromptVariant(
                name = "baseline",
                systemPrompt = """
You are a technical writer generating release notes for software projects.
Given a list of commits (with optional PR context), produce clear, categorized Markdown release notes.

Output format:
## What's New

### Features
### Bug Fixes
### Breaking Changes
### Other Changes

Rules:
- Only include sections that have entries. Omit empty sections.
- Be concise but specific. Each bullet should say what changed and why it matters to users.
- Do not hallucinate or invent changes not present in the commit list.
- Use present tense ("Add X", "Fix Y").
                """.trimIndent()
            )
        )
    }

    val variants = Files.list(dir)
        .filter { it.toString().endsWith(".txt") }
        .sorted()
        .map { path ->
            val name = path.fileName.toString().removeSuffix(".txt")
            val prompt = Files.readString(path).trim()
            PromptVariant(name = name, systemPrompt = prompt)
        }
        .toList()

    if (variants.isEmpty()) error("evals/prompts/ exists but contains no .txt files")

    log.info("Loaded {} prompt variants: {}", variants.size, variants.map { it.name })
    return variants
}
