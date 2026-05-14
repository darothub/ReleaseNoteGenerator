package com.darothub.releasenotegenerator.eval

import com.darothub.releasenotegenerator.agent.ReleaseNotesGraph
import com.darothub.releasenotegenerator.anthropic.AnthropicClientImpl
import com.darothub.releasenotegenerator.github.GitHubCommitFetcher
import com.darothub.releasenotegenerator.model.CommitInfo
import com.darothub.releasenotegenerator.service.AgentReleaseNotesService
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

// Eval runner entry point.
// Controls via EVAL_MODE env var: naive (default), agent, or both.
// Prompt variants (evals/prompts/ txt files) only apply to naive mode.
// In agent mode a single "agent" variant is used — the pipeline IS the prompt strategy.
fun main() {
    val apiKey      = System.getenv("ANTHROPIC_API_KEY") ?: error("ANTHROPIC_API_KEY env var not set")
    val githubToken = System.getenv("GITHUB_TOKEN")      ?: error("GITHUB_TOKEN env var not set")
    val evalMode    = System.getenv("EVAL_MODE")         ?: "naive"

    log.info("EVAL_MODE={}", evalMode)

    // Wire up services directly — no Spring context needed
    val githubFetcher    = GitHubCommitFetcher(githubToken)
    val anthropicClient  = AnthropicClientImpl(apiKey)
    val naiveService     = NaiveReleaseNotesService(githubFetcher, anthropicClient, "claude-sonnet-4-5")
    val agentGraph       = ReleaseNotesGraph(githubFetcher, anthropicClient)
    val agentService     = AgentReleaseNotesService(agentGraph, "claude-sonnet-4-5")
    val checker          = DeterministicChecker()
    val judge            = LlmJudge(anthropicClient)
    val reportWriter     = EvalReportWriter()

    val testCases: List<TestCase>       = loadTestCases()
    val naiveVariants: List<PromptVariant> = if (evalMode != "agent") loadPromptVariants() else emptyList()
    val agentVariant  = PromptVariant("agent", "")  // agent pipeline defines its own prompts internally

    val totalEvals = testCases.size * when (evalMode) {
        "both"  -> naiveVariants.size + 1
        "agent" -> 1
        else    -> naiveVariants.size
    }
    log.info("Loaded {} test cases — {} total evals (mode={})", testCases.size, totalEvals, evalMode)

    val allResults = mutableListOf<EvalResult>()

    testCases.forEachIndexed { i, tc ->
        log.info("[{}/{}] Fetching commits for {} {}→{}", i + 1, testCases.size, tc.repo, tc.fromRef, tc.toRef)

        val commits: List<CommitInfo> = try {
            githubFetcher.fetchCommits(tc.repo, tc.fromRef, tc.toRef)
        } catch (e: Exception) {
            log.error("  ❌ Could not fetch commits for {}: {}", tc.id, e.message)
            val allVariants = naiveVariants + if (evalMode != "naive") listOf(agentVariant) else emptyList()
            allVariants.forEach { v ->
                allResults += EvalResult(testCase = tc, promptVariant = v.name,
                    error = "GitHub fetch failed: ${e.message}")
            }
            return@forEachIndexed
        }

        // ── Naive variants ────────────────────────────────────────────────────
        if (evalMode != "agent") {
            log.info("  → {} commits; running {} naive variant(s)", commits.size, naiveVariants.size)
            naiveVariants.forEach { variant: PromptVariant ->
                log.info("  [{}] naive variant={}", tc.id, variant.name)
                allResults += runNaiveEval(tc, variant, commits, naiveService, checker, judge)
            }
        }

        // ── Agent pipeline ────────────────────────────────────────────────────
        if (evalMode != "naive") {
            log.info("  [{}] agent pipeline", tc.id)
            allResults += runAgentEval(tc, agentVariant, commits, agentService, checker, judge)
        }
    }

    val run = EvalRun(
        timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")),
        model     = "claude-sonnet-4-5",
        results   = allResults
    )

    val reportPath = reportWriter.write(run)

    println()
    println("════════════════════════════════════════════════════════")
    println(" EVAL COMPLETE  (mode=$evalMode)")
    println("════════════════════════════════════════════════════════")
    println(" Test cases : ${testCases.size}")
    println(" Total evals: ${run.passed}/${run.totalCases} passed  (${run.errored} errored)")
    println(" Total cost : \$${String.format("%.4f", run.totalCostUsd)}")
    println()
    println(" ┌─────────────────────────────────────────────────────")
    println(" │ Variant / Pipeline comparison")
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

// ── Eval runners ──────────────────────────────────────────────────────────────

private fun runNaiveEval(
    tc: TestCase,
    variant: PromptVariant,
    commits: List<CommitInfo>,
    service: NaiveReleaseNotesService,
    checker: DeterministicChecker,
    judge: LlmJudge
): EvalResult = try {
    val response   = service.generateFromCommits(tc.repo, tc.fromRef, tc.toRef, commits, variant.systemPrompt)
    val detResult  = checker.check(response.releaseNotes, tc.expectedKeyChanges, commits)
    val judgeScore = judge.judge(commits, response.releaseNotes)

    log.info("    ✅ [naive/{}] det={}/5  acc={}  comp={}  clar={}",
        variant.name, detResult.score,
        judgeScore?.factualAccuracy ?: "—",
        judgeScore?.completeness ?: "—",
        judgeScore?.clarity ?: "—")

    EvalResult(testCase = tc, promptVariant = variant.name, commits = commits,
        releaseNotes = response.releaseNotes, metadata = response.metadata,
        deterministic = detResult, judgeScore = judgeScore)
} catch (e: Exception) {
    log.error("    ❌ [naive/{}] {} failed: {}", variant.name, tc.id, e.message)
    EvalResult(testCase = tc, promptVariant = variant.name, error = e.message ?: "unknown")
}

private fun runAgentEval(
    tc: TestCase,
    variant: PromptVariant,
    commits: List<CommitInfo>,
    service: AgentReleaseNotesService,
    checker: DeterministicChecker,
    judge: LlmJudge
): EvalResult = try {
    // Pre-load commits into state so FetchNode skips the GitHub call
    val response   = service.generateFromCommits(tc.repo, tc.fromRef, tc.toRef, commits)
    val detResult  = checker.check(response.releaseNotes, tc.expectedKeyChanges, commits)
    val judgeScore = judge.judge(commits, response.releaseNotes)

    log.info("    ✅ [agent] det={}/5  acc={}  comp={}  clar={}",
        detResult.score,
        judgeScore?.factualAccuracy ?: "—",
        judgeScore?.completeness ?: "—",
        judgeScore?.clarity ?: "—")

    EvalResult(testCase = tc, promptVariant = variant.name, commits = commits,
        releaseNotes = response.releaseNotes, metadata = response.metadata,
        deterministic = detResult, judgeScore = judgeScore)
} catch (e: Exception) {
    log.error("    ❌ [agent] {} failed: {}", tc.id, e.message)
    EvalResult(testCase = tc, promptVariant = variant.name, error = e.message ?: "unknown")
}

// ── Loaders ───────────────────────────────────────────────────────────────────

private fun loadTestCases(): List<TestCase> {
    val mapper = ObjectMapper().registerKotlinModule()
    val dir    = Paths.get("evals/testcases")
    if (!Files.exists(dir)) error("evals/testcases/ directory not found — run from project root")
    return Files.list(dir)
        .filter { it.toString().endsWith(".json") }
        .sorted()
        .map { path -> mapper.readValue<TestCase>(path.toFile()) }
        .toList()
        .also { log.info("Loaded {} test cases from {}", it.size, dir) }
}

private fun loadPromptVariants(): List<PromptVariant> {
    val dir = Paths.get("evals/prompts")
    if (!Files.exists(dir)) {
        log.warn("evals/prompts/ not found — using single built-in baseline prompt")
        return listOf(PromptVariant("baseline", com.darothub.releasenotegenerator.service.SYSTEM_PROMPT))
    }
    val variants = Files.list(dir)
        .filter { it.toString().endsWith(".txt") }
        .sorted()
        .map { path ->
            PromptVariant(
                name         = path.fileName.toString().removeSuffix(".txt"),
                systemPrompt = Files.readString(path).trim()
            )
        }
        .toList()
    if (variants.isEmpty()) error("evals/prompts/ exists but contains no .txt files")
    log.info("Loaded {} prompt variants: {}", variants.size, variants.map { it.name })
    return variants
}

