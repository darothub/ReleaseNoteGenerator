package com.darothub.releasenotegenerator.eval

import java.nio.file.Files
import java.nio.file.Paths

/**
 * Writes a timestamped Markdown report to evals/runs/.
 *
 * Report structure:
 *  1. Run header (timestamp, model, totals, cost)
 *  2. Prompt comparison table (one column per variant) — NEW
 *  3. Per-test summary table (one row per test × variant)
 *  4. Per-test detail blocks (deterministic + judge + truncated output)
 */
class EvalReportWriter(
    private val outputDir: String = "evals/runs"
) {

    fun write(run: EvalRun): String {
        val filename = "$outputDir/${run.timestamp.replace(":", "-")}-report.md"
        Files.createDirectories(Paths.get(outputDir))
        val content = buildReport(run)
        Files.writeString(Paths.get(filename), content)
        return filename
    }

    private fun buildReport(run: EvalRun): String = buildString {

        val variantNames = run.results.map { it.promptVariant }.distinct().sorted()
        val testCaseIds  = run.results.map { it.testCase.id }.distinct().sorted()

        // ── Header ────────────────────────────────────────────────────────────
        appendLine("# Eval Run — ${run.timestamp}")
        appendLine()
        appendLine("| | |")
        appendLine("|---|---|")
        appendLine("| **Model** | `${run.model}` |")
        appendLine("| **Test cases** | ${testCaseIds.size} |")
        appendLine("| **Prompt variants** | ${variantNames.joinToString(", ") { "`$it`" }} |")
        appendLine("| **Total evals** | ${run.totalCases} (${run.passed} passed, ${run.errored} errored) |")
        appendLine("| **Total cost** | \$${String.format("%.4f", run.totalCostUsd)} |")
        appendLine("| **Total latency** | ${run.totalLatencyMs / 1000}s |")
        appendLine()

        // ── Prompt variant comparison table ───────────────────────────────────
        appendLine("## Prompt Variant Comparison")
        appendLine()
        appendLine("_Higher is better. Det = deterministic score (0–5), others = LLM judge (1–5)._")
        appendLine()

        val headerCols = listOf("Variant", "Passed", "Det", "Accuracy", "Completeness", "Clarity", "Avg Judge", "Cost")
        appendLine("| ${headerCols.joinToString(" | ")} |")
        appendLine("| ${headerCols.map { "---" }.joinToString(" | ")} |")

        variantNames.forEach { name ->
            val stats = run.byVariant[name]
            if (stats == null) {
                appendLine("| `$name` | — | — | — | — | — | — | — |")
                return@forEach
            }
            val passed = "${stats.passed}/${stats.totalCases}"
            val det    = fmtScore(stats.avgDetScore, "/5")
            val acc    = fmtScore(stats.avgJudgeAccuracy, "/5")
            val comp   = fmtScore(stats.avgJudgeCompleteness, "/5")
            val clar   = fmtScore(stats.avgJudgeClarity, "/5")
            val avgJ   = if (listOf(stats.avgJudgeAccuracy, stats.avgJudgeCompleteness, stats.avgJudgeClarity).any { it.isNaN() }) "—"
                         else String.format("%.2f", (stats.avgJudgeAccuracy + stats.avgJudgeCompleteness + stats.avgJudgeClarity) / 3.0)
            val cost   = "\$${String.format("%.4f", stats.totalCostUsd)}"
            appendLine("| `$name` | $passed | $det | $acc | $comp | $clar | $avgJ | $cost |")
        }
        appendLine()

        // ── Per-test summary (one row per test case, columns = variants) ──────
        appendLine("## Per-test Summary")
        appendLine()
        appendLine("_Format per cell: `det / acc / comp / clar`_")
        appendLine()

        // Header row: ID | Repo | baseline | detailed | concise
        val summaryHeader = listOf("ID", "Repo", "Commits") + variantNames
        appendLine("| ${summaryHeader.joinToString(" | ")} |")
        appendLine("| ${summaryHeader.map { "---" }.joinToString(" | ")} |")

        testCaseIds.forEach { tcId ->
            val byVariant = variantNames.map { vName ->
                val r = run.results.find { it.testCase.id == tcId && it.promptVariant == vName }
                when {
                    r == null     -> "—"
                    r.error != null -> "❌"
                    else -> {
                        val det  = r.deterministic?.score?.toString() ?: "—"
                        val acc  = r.judgeScore?.factualAccuracy?.toString() ?: "—"
                        val comp = r.judgeScore?.completeness?.toString() ?: "—"
                        val clar = r.judgeScore?.clarity?.toString() ?: "—"
                        "`$det/$acc/$comp/$clar`"
                    }
                }
            }
            // Get repo and commit count from first available result for this test case
            val anyResult = run.results.find { it.testCase.id == tcId }
            val repo    = anyResult?.testCase?.repo?.let { "`$it`" } ?: "—"
            val commits = anyResult?.commits?.size?.toString() ?: "—"
            appendLine("| $tcId | $repo | $commits | ${byVariant.joinToString(" | ")} |")
        }
        appendLine()

        // ── Per-test detail (grouped by test case, each variant as sub-section) ─
        appendLine("## Per-test Details")
        appendLine()

        testCaseIds.forEach { tcId ->
            val firstResult = run.results.find { it.testCase.id == tcId } ?: return@forEach
            val tc = firstResult.testCase

            appendLine("---")
            appendLine()
            appendLine("### $tcId — `${tc.repo}` ${tc.fromRef} → ${tc.toRef}")
            if (tc.notes.isNotBlank()) appendLine("_${tc.notes}_")
            appendLine()

            variantNames.forEach { vName ->
                val r = run.results.find { it.testCase.id == tcId && it.promptVariant == vName }
                    ?: return@forEach

                appendLine("#### Variant: `$vName`")
                appendLine()

                if (r.error != null) {
                    appendLine("**❌ ERROR:** `${r.error}`")
                    appendLine()
                    return@forEach
                }

                // Metadata
                r.metadata?.let { m ->
                    appendLine("**Metadata:** ${r.commits.size} commits · ${m.inputTokens} in / ${m.outputTokens} out tokens · \$${String.format("%.4f", m.costUsd)} · ${m.latencyMs}ms")
                    appendLine()
                }

                // Deterministic breakdown
                r.deterministic?.let { d ->
                    appendLine("**Deterministic checks** (${d.score}/5):")
                    appendLine("- Valid Markdown: ${if (d.isValidMarkdown) "✅" else "❌"}")
                    appendLine("- Sections present: ${if (d.hasSections) "✅" else "❌"}")
                    if (d.keyChangesTotal > 0) {
                        appendLine("- Key changes: ${d.keyChangesCovered}/${d.keyChangesTotal} covered ${if (d.keyChangesCovered == d.keyChangesTotal) "✅" else "❌"}")
                    } else {
                        appendLine("- Key changes: _(no expected changes defined — skipped)_")
                    }
                    appendLine("- Hallucinated SHAs: ${if (d.hallucinatedShas.isEmpty()) "none ✅" else "❌ `${d.hallucinatedShas.joinToString(", ")}`"}")
                    appendLine("- Word count: ${d.wordCount} ${if (d.withinWordBounds) "✅" else "❌ (out of 50–3000 range)"}")
                    appendLine()
                }

                // Judge scores
                r.judgeScore?.let { j ->
                    appendLine("**LLM judge** (Haiku, temp=0):")
                    appendLine("- Factual accuracy: **${j.factualAccuracy}/5**")
                    appendLine("- Completeness: **${j.completeness}/5**")
                    appendLine("- Clarity: **${j.clarity}/5**")
                    appendLine("- Reasoning: _${j.reasoning}_")
                    appendLine()
                } ?: appendLine("**LLM judge:** _(not run or failed)_\n")

                // Truncated output preview
                if (r.releaseNotes.isNotBlank()) {
                    appendLine("<details>")
                    appendLine("<summary>Release notes output (click to expand)</summary>")
                    appendLine()
                    appendLine("```markdown")
                    appendLine(r.releaseNotes.take(2000))
                    if (r.releaseNotes.length > 2000) appendLine("\n... (truncated)")
                    appendLine("```")
                    appendLine()
                    appendLine("</details>")
                    appendLine()
                }
            }
        }
    }

    private fun fmtScore(value: Double, suffix: String): String =
        if (value.isNaN()) "—" else String.format("%.1f$suffix", value)
}
