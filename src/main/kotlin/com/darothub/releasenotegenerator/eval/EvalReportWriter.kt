package com.darothub.releasenotegenerator.eval

import java.nio.file.Files
import java.nio.file.Paths

/**
 * Writes a timestamped Markdown report to evals/runs/.
 *
 * Report structure:
 *  - Run header (timestamp, model, totals, cost)
 *  - Summary table (one row per test case)
 *  - Per-test detail blocks (deterministic breakdown + judge reasoning + truncated output)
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

        // ── Header ────────────────────────────────────────────────────────────
        appendLine("# Eval Run — ${run.timestamp}")
        appendLine()
        appendLine("| | |")
        appendLine("|---|---|")
        appendLine("| **Model** | `${run.model}` |")
        appendLine("| **Test cases** | ${run.totalCases} (${run.passed} passed, ${run.errored} errored) |")
        appendLine("| **Total cost** | \$${String.format("%.4f", run.totalCostUsd)} |")
        appendLine("| **Total latency** | ${run.totalLatencyMs / 1000}s |")
        if (run.passed > 0) {
            appendLine("| **Avg det score** | ${String.format("%.1f", run.avgDetScore)} / 5 |")
            appendLine("| **Avg judge accuracy** | ${String.format("%.1f", run.avgJudgeAccuracy)} / 5 |")
            appendLine("| **Avg judge completeness** | ${String.format("%.1f", run.avgJudgeCompleteness)} / 5 |")
            appendLine("| **Avg judge clarity** | ${String.format("%.1f", run.avgJudgeClarity)} / 5 |")
        }
        appendLine()

        // ── Summary table ─────────────────────────────────────────────────────
        appendLine("## Summary")
        appendLine()
        appendLine("| ID | Repo | Range | Commits | Det | Accuracy | Complete | Clarity | Cost | Status |")
        appendLine("|---|---|---|---|---|---|---|---|---|---|")
        run.results.forEach { r ->
            val det   = r.deterministic?.score?.let { "$it/5" } ?: "—"
            val acc   = r.judgeScore?.factualAccuracy?.toString() ?: "—"
            val comp  = r.judgeScore?.completeness?.toString() ?: "—"
            val clar  = r.judgeScore?.clarity?.toString() ?: "—"
            val cost  = r.metadata?.costUsd?.let { "\$${String.format("%.4f", it)}" } ?: "—"
            val range = "${r.testCase.fromRef}→${r.testCase.toRef}"
            val commits = if (r.commits.isNotEmpty()) r.commits.size.toString() else "—"
            val status = if (r.passed) "✅" else "❌ error"
            appendLine("| ${r.testCase.id} | `${r.testCase.repo}` | $range | $commits | $det | $acc | $comp | $clar | $cost | $status |")
        }
        appendLine()

        // ── Per-test detail ───────────────────────────────────────────────────
        appendLine("## Per-test Details")
        appendLine()
        run.results.forEach { r ->
            appendLine("---")
            appendLine()
            appendLine("### ${r.testCase.id} — `${r.testCase.repo}` ${r.testCase.fromRef} → ${r.testCase.toRef}")
            if (r.testCase.notes.isNotBlank()) appendLine("_${r.testCase.notes}_")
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
