package com.darothub.releasenotegenerator.eval

import com.darothub.releasenotegenerator.model.CommitInfo
import com.darothub.releasenotegenerator.model.ResponseMetadata

// ── Prompt variant (loaded from evals/prompts/*.txt) ────────────────────────

data class PromptVariant(
    val name: String,
    val systemPrompt: String
)

// ── Test case (loaded from evals/testcases/*.json) ──────────────────────────

data class TestCase(
    val id: String,
    val repo: String,
    val fromRef: String,
    val toRef: String,
    // Substrings that MUST appear in the output (case-insensitive).
    // Empty = skip the key-changes coverage check.
    val expectedKeyChanges: List<String> = emptyList(),
    val notes: String = ""
)

// ── Deterministic check results ──────────────────────────────────────────────

data class DeterministicResult(
    // 1. Does the output contain Markdown headers?
    val isValidMarkdown: Boolean,
    // 2. Does it contain at least one expected section heading?
    val hasSections: Boolean,
    // 3. How many expectedKeyChanges appear in the output?
    val keyChangesCovered: Int,
    val keyChangesTotal: Int,
    // 4. Any SHA-like tokens in the output that aren't in the real commit list?
    val hallucinatedShas: List<String>,
    // 5. Word count and bounds check (50–3000 words)
    val wordCount: Int,
    val withinWordBounds: Boolean
) {
    /** 0–5 composite score: one point per passing check. */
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

// ── LLM-as-judge score ───────────────────────────────────────────────────────

data class JudgeScore(
    val factualAccuracy: Int,   // 1–5
    val completeness: Int,      // 1–5
    val clarity: Int,           // 1–5
    val reasoning: String
) {
    val average: Double get() = (factualAccuracy + completeness + clarity) / 3.0
}

// ── Per-test result ───────────────────────────────────────────────────────────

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

// ── Per-variant aggregate stats ───────────────────────────────────────────────

data class VariantStats(
    val name: String,
    val results: List<EvalResult>
) {
    val totalCases: Int get() = results.size
    val passed: Int get() = results.count { it.passed }
    val errored: Int get() = results.count { !it.passed }
    val totalCostUsd: Double get() = results.mapNotNull { it.metadata?.costUsd }.sum()
    val totalLatencyMs: Long get() = results.mapNotNull { it.metadata?.latencyMs }.sum()
    val avgDetScore: Double get() = results.mapNotNull { it.deterministic?.score?.toDouble() }.let {
        if (it.isEmpty()) Double.NaN else it.average()
    }
    val avgJudgeAccuracy: Double get() = results.mapNotNull { it.judgeScore?.factualAccuracy?.toDouble() }.let {
        if (it.isEmpty()) Double.NaN else it.average()
    }
    val avgJudgeCompleteness: Double get() = results.mapNotNull { it.judgeScore?.completeness?.toDouble() }.let {
        if (it.isEmpty()) Double.NaN else it.average()
    }
    val avgJudgeClarity: Double get() = results.mapNotNull { it.judgeScore?.clarity?.toDouble() }.let {
        if (it.isEmpty()) Double.NaN else it.average()
    }
}

// ── Aggregate run summary ─────────────────────────────────────────────────────

data class EvalRun(
    val timestamp: String,
    val model: String,
    val results: List<EvalResult>
) {
    val totalCases: Int get() = results.size
    val passed: Int get() = results.count { it.passed }
    val errored: Int get() = results.count { !it.passed }
    val totalCostUsd: Double get() = results.mapNotNull { it.metadata?.costUsd }.sum()
    val totalLatencyMs: Long get() = results.mapNotNull { it.metadata?.latencyMs }.sum()

    // Overall averages (across all variants)
    val avgDetScore: Double get() = results.mapNotNull { it.deterministic?.score?.toDouble() }.average()
    val avgJudgeAccuracy: Double get() = results.mapNotNull { it.judgeScore?.factualAccuracy?.toDouble() }.average()
    val avgJudgeCompleteness: Double get() = results.mapNotNull { it.judgeScore?.completeness?.toDouble() }.average()
    val avgJudgeClarity: Double get() = results.mapNotNull { it.judgeScore?.clarity?.toDouble() }.average()

    /** Results grouped by prompt variant name. */
    val byVariant: Map<String, VariantStats> get() =
        results.groupBy { it.promptVariant }
            .mapValues { (name, rs) -> VariantStats(name, rs) }
}
