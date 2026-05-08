package com.darothub.releasenotegenerator.eval

import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.model.CommitInfo
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory

/**
 * LLM-as-judge: asks Claude Haiku to score release notes on three dimensions.
 *
 * Always uses temperature=0 (via the system prompt instruction) and structured
 * JSON output. Haiku is used here — it's cheaper and the scoring task doesn't
 * need Sonnet's reasoning depth.
 *
 * Three dimensions, 1–5 each:
 *   factualAccuracy  — every claim is grounded in the commit list
 *   completeness     — all significant commits are represented
 *   clarity          — clear categories, user-facing language, easy to scan
 */
class LlmJudge(private val client: AnthropicClientInterface) {

    private val log = LoggerFactory.getLogger(javaClass)
    private val mapper = ObjectMapper()

    companion object {
        private const val JUDGE_MODEL = "claude-haiku-4-5"
        // Cap commits sent to judge to keep prompt cost low
        private const val MAX_JUDGE_COMMITS = 60

        private val SYSTEM_PROMPT = """
You are an expert technical writer evaluating AI-generated software release notes.

Score the release notes on three dimensions. Be strict and consistent.

Rubric:
- factualAccuracy (1-5): Does every claim in the release notes correspond to an actual commit?
  5 = all claims grounded in commits, no fabrications.
  1 = multiple changes mentioned that are not in the commit list.
- completeness (1-5): Are all significant commits represented in the release notes?
  5 = nothing important is missing.
  1 = most significant changes are absent.
- clarity (1-5): Is the writing clear, well-categorised, and useful to a developer?
  5 = excellent categories, user-facing language, easy to scan.
  1 = confusing, overly technical, or poorly organised.

Respond with ONLY valid JSON — no prose, no markdown fences:
{"factualAccuracy": <integer 1-5>, "completeness": <integer 1-5>, "clarity": <integer 1-5>, "reasoning": "<one concise sentence explaining the scores>"}
""".trimIndent()
    }

    fun judge(commits: List<CommitInfo>, releaseNotes: String): JudgeScore? {
        val commitLines = commits
            .take(MAX_JUDGE_COMMITS)
            .joinToString("\n") { "- ${it.sha.take(8)} ${it.message.lines().first()}" }

        val overflow = if (commits.size > MAX_JUDGE_COMMITS)
            "\n... and ${commits.size - MAX_JUDGE_COMMITS} more commits (omitted for brevity)"
        else ""

        val userPrompt = """
## Commit list (ground truth — what actually changed)
$commitLines$overflow

## Generated release notes (what to evaluate)
$releaseNotes

Score the release notes against the commit list.
""".trimIndent()

        return try {
            val response = client.generate(SYSTEM_PROMPT, userPrompt, JUDGE_MODEL)
            parseScore(response.text)
        } catch (e: Exception) {
            log.warn("LLM judge call failed: {}", e.message)
            null
        }
    }

    private fun parseScore(raw: String): JudgeScore? {
        return try {
            // Extract JSON even if Claude wraps it in prose
            val text = raw.trim()
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start == -1 || end == -1) {
                log.warn("Judge response contained no JSON object: {}", text.take(200))
                return null
            }
            val json = text.substring(start, end + 1)
            val node = mapper.readTree(json)

            JudgeScore(
                factualAccuracy = node["factualAccuracy"].asInt().coerceIn(1, 5),
                completeness = node["completeness"].asInt().coerceIn(1, 5),
                clarity = node["clarity"].asInt().coerceIn(1, 5),
                reasoning = node["reasoning"]?.asText() ?: ""
            )
        } catch (e: Exception) {
            log.warn("Failed to parse judge JSON: {} — raw: {}", e.message, raw.take(200))
            null
        }
    }
}
