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
    val apiKey     = System.getenv("ANTHROPIC_API_KEY") ?: error("ANTHROPIC_API_KEY env var not set")
    val githubToken = System.getenv("GITHUB_TOKEN")     ?: error("GITHUB_TOKEN env var not set")

    // Wire up services directly — no Spring context needed for the eval runner
    val githubFetcher   = GitHubCommitFetcher(githubToken)
    val anthropicClient = AnthropicClientImpl(apiKey)
    val service         = NaiveReleaseNotesService(githubFetcher, anthropicClient, "claude-sonnet-4-5")
    val checker         = DeterministicChecker()
    val judge           = LlmJudge(anthropicClient)
    val reportWriter    = EvalReportWriter()

    val testCases = loadTestCases()
    log.info("Loaded {} test cases", testCases.size)

    val results = testCases.mapIndexed { i, tc ->
        log.info("[{}/{}] {} — {} {}→{}", i + 1, testCases.size, tc.id, tc.repo, tc.fromRef, tc.toRef)
        runEval(tc, service, githubFetcher, checker, judge)
    }

    val run = EvalRun(
        timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")),
        model = "claude-sonnet-4-5",
        results = results
    )

    val reportPath = reportWriter.write(run)

    println()
    println("════════════════════════════════════════════")
    println(" EVAL COMPLETE")
    println("════════════════════════════════════════════")
    println(" Passed  : ${run.passed}/${run.totalCases}")
    println(" Errored : ${run.errored}")
    if (run.passed > 0) {
        println(" Avg det score     : ${String.format("%.1f", run.avgDetScore)}/5")
        println(" Avg judge accuracy: ${String.format("%.1f", run.avgJudgeAccuracy)}/5")
        println(" Avg completeness  : ${String.format("%.1f", run.avgJudgeCompleteness)}/5")
        println(" Avg clarity       : ${String.format("%.1f", run.avgJudgeClarity)}/5")
        println(" Total cost        : \$${String.format("%.4f", run.totalCostUsd)}")
    }
    println(" Report  : $reportPath")
    println("════════════════════════════════════════════")
}

private fun runEval(
    tc: TestCase,
    service: NaiveReleaseNotesService,
    githubFetcher: GitHubCommitFetcher,
    checker: DeterministicChecker,
    judge: LlmJudge
): EvalResult {
    return try {
        // 1. Generate release notes (also fetches commits internally)
        val response = service.generate(tc.repo, tc.fromRef, tc.toRef)

        // 2. Fetch commits separately for the deterministic hallucination check.
        //    Yes, this is a second GitHub API call per test case — acceptable at this scale.
        //    In a future phase we can cache or expose commits from the service response.
        val commits: List<CommitInfo> = try {
            githubFetcher.fetchCommits(tc.repo, tc.fromRef, tc.toRef)
        } catch (e: Exception) {
            log.warn("Could not re-fetch commits for hallucination check ({}): {}", tc.id, e.message)
            emptyList()
        }

        // 3. Deterministic checks
        val detResult = checker.check(response.releaseNotes, tc.expectedKeyChanges, commits)

        // 4. LLM judge (uses Haiku, cheap)
        val judgeScore = judge.judge(commits, response.releaseNotes)

        log.info(
            "  ✅ det={}/5  accuracy={} completeness={} clarity={}",
            detResult.score,
            judgeScore?.factualAccuracy ?: "—",
            judgeScore?.completeness ?: "—",
            judgeScore?.clarity ?: "—"
        )

        EvalResult(
            testCase = tc,
            commits = commits,
            releaseNotes = response.releaseNotes,
            metadata = response.metadata,
            deterministic = detResult,
            judgeScore = judgeScore
        )
    } catch (e: Exception) {
        log.error("  ❌ {} failed: {}", tc.id, e.message)
        EvalResult(testCase = tc, error = e.message ?: "unknown error")
    }
}

private fun loadTestCases(): List<TestCase> {
    val mapper = ObjectMapper().registerKotlinModule()
    val dir = Paths.get("evals/testcases")

    if (!Files.exists(dir)) error("evals/testcases/ directory not found — run from project root")

    return Files.list(dir)
        .filter { it.toString().endsWith(".json") }
        .sorted()
        .map { path ->
            mapper.readValue<TestCase>(path.toFile())
        }
        .toList()
        .also { log.info("Loaded {} test cases from {}", it.size, dir) }
}
