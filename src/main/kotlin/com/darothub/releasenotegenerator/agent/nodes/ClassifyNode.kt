package com.darothub.releasenotegenerator.agent.nodes

import com.darothub.releasenotegenerator.agent.ReleaseNotesState
import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.model.ClassifiedCommit
import com.darothub.releasenotegenerator.model.CommitCategory
import com.darothub.releasenotegenerator.model.CommitInfo
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

private const val CLASSIFY_MODEL = "claude-haiku-4-5"  // cheap — classification only

private val SYSTEM_PROMPT = """
You are a commit classifier. Given a list of git commits, classify each one.

Categories:
- FEATURE    — new functionality, new API, new behaviour
- BUGFIX     — fixes a bug, regression, or incorrect behaviour
- BREAKING   — breaking change to API or behaviour (look for "breaking", "BREAKING CHANGE", removed APIs)
- PERF       — performance improvement, memory reduction, speed improvement
- DOCS       — documentation, README, comments, examples only
- CHORE      — everything else: merges, version bumps, CI/CD, test-only, formatting, refactoring

Return ONLY a JSON array, no explanation:
[
  {"sha": "abc1234", "category": "FEATURE"},
  {"sha": "def5678", "category": "CHORE"},
  ...
]
""".trimIndent()

/**
 * Node 2 — Classify
 *
 * Sends the full commit list to Claude Haiku in a single batch call.
 * Each commit comes back tagged with a CommitCategory.
 *
 * Why Haiku here: classification is simple pattern recognition — expensive Sonnet
 * adds nothing. Haiku costs ~10x less.
 *
 * Why one batch call (not per-commit): N API calls for N commits would be
 * prohibitively slow and expensive on large repos.
 *
 * Returns: delta map containing "classifiedCommits", "totalInputTokens",
 *          "totalOutputTokens", "totalCostUsd", "totalLatencyMs"
 */
class ClassifyNode(private val llm: AnthropicClientInterface) : NodeAction<ReleaseNotesState> {

    private val log = LoggerFactory.getLogger(javaClass)
    private val mapper = ObjectMapper().registerKotlinModule()

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val commits = state.commits
        if (commits.isEmpty()) {
            log.warn("[ClassifyNode] No commits to classify")
            return mapOf("classifiedCommits" to emptyList<ClassifiedCommit>())
        }

        log.info("[ClassifyNode] Classifying {} commits with {}", commits.size, CLASSIFY_MODEL)

        val commitList = commits.joinToString("\n") { c ->
            "- ${c.sha.take(8)} ${c.message.lines().first()}"
        }
        val userPrompt = "Classify these commits:\n$commitList"

        val response = llm.generate(SYSTEM_PROMPT, userPrompt, CLASSIFY_MODEL)

        val classified = parseClassifications(response.text, commits)
        log.info(
            "[ClassifyNode] Classified: {} feature, {} bugfix, {} breaking, {} perf, {} docs, {} chore",
            classified.count { it.category == CommitCategory.FEATURE },
            classified.count { it.category == CommitCategory.BUGFIX },
            classified.count { it.category == CommitCategory.BREAKING },
            classified.count { it.category == CommitCategory.PERF },
            classified.count { it.category == CommitCategory.DOCS },
            classified.count { it.category == CommitCategory.CHORE }
        )

        return mapOf(
            "classifiedCommits"  to classified,
            "totalInputTokens"   to state.totalInputTokens + response.inputTokens,
            "totalOutputTokens"  to state.totalOutputTokens + response.outputTokens,
            "totalCostUsd"       to state.totalCostUsd + response.costUsd,
            "totalLatencyMs"     to state.totalLatencyMs + response.latencyMs
        )
    }

    private fun parseClassifications(
        json: String,
        commits: List<CommitInfo>
    ): List<ClassifiedCommit> {
        // Build a sha8 → CommitInfo lookup for matching
        val bySha = commits.associateBy { it.sha.take(8) }

        return try {
            val raw = json.trim()
                .let { it.substring(it.indexOf('['), it.lastIndexOf(']') + 1) }
            val nodes = mapper.readTree(raw)

            val result = mutableListOf<ClassifiedCommit>()
            for (node in nodes) {
                val sha8    = node.get("sha")?.asText()?.take(8) ?: continue
                val catStr  = node.get("category")?.asText() ?: "CHORE"
                val commit  = bySha[sha8] ?: continue
                val category = runCatching { CommitCategory.valueOf(catStr) }
                    .getOrDefault(CommitCategory.CHORE)
                result += ClassifiedCommit(commit, category)
            }

            // Any commits the model didn't return → default to CHORE (safe fallback)
            val covered = result.map { it.commit.sha.take(8) }.toSet()
            commits
                .filter { it.sha.take(8) !in covered }
                .forEach { result += ClassifiedCommit(it, CommitCategory.CHORE) }

            result
        } catch (e: Exception) {
            log.warn("[ClassifyNode] Failed to parse classifications, defaulting all to CHORE: {}", e.message)
            commits.map { ClassifiedCommit(it, CommitCategory.CHORE) }
        }
    }
}
