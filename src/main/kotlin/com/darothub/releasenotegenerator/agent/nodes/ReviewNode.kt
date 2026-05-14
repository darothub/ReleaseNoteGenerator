package com.darothub.releasenotegenerator.agent.nodes

import com.darothub.releasenotegenerator.agent.ReleaseNotesState
import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.model.CommitCategory
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

private const val REVIEW_MODEL = "claude-haiku-4-5"  // cheap — review is a light pass

private val SYSTEM_PROMPT = """
You are reviewing a draft of release notes against the original commit list.

Your job:
1. Check if any FEATURE, BUGFIX, BREAKING, PERF, or DOCS commit was omitted from the draft.
2. If everything is covered, return the draft unchanged.
3. If something was missed, add it to the appropriate section and return the complete updated notes.

Return ONLY the final Markdown release notes — no commentary, no explanation.
""".trimIndent()

/**
 * Node 5 — Review
 *
 * A cheap self-check pass using Haiku. Compares the draft output against
 * the classified commit list to catch any omissions from DraftNode.
 *
 * Why this matters: DraftNode may group or skip commits when writing prose.
 * ReviewNode acts as a safety net, especially for large repos where the
 * model might gloss over minor-but-real changes.
 *
 * Returns: delta map containing final "releaseNotes" + accumulated cost fields
 */
class ReviewNode(private val llm: AnthropicClientInterface) : NodeAction<ReleaseNotesState> {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val draft = state.releaseNotes
        val meaningful = state.filteredCommits
            .filter { it.category != CommitCategory.CHORE }

        if (meaningful.isEmpty()) {
            log.info("[ReviewNode] No meaningful commits — skipping review")
            return mapOf("releaseNotes" to draft)
        }

        log.info("[ReviewNode] Reviewing draft against {} meaningful commits with {}",
            meaningful.size, REVIEW_MODEL)

        val commitSummary = meaningful
            .take(80)  // cap context — if draft covered 80, it covered enough
            .joinToString("\n") { cc ->
                "- [${cc.category}] ${cc.commit.sha.take(8)} ${cc.commit.message.lines().first()}"
            }

        val userPrompt = """
Original meaningful commits:
$commitSummary

Current draft:
$draft

Review and return the final release notes.
""".trimIndent()

        val response = llm.generate(SYSTEM_PROMPT, userPrompt, REVIEW_MODEL)

        log.info("[ReviewNode] Review complete. Total cost so far: \${}",
            String.format("%.4f", state.totalCostUsd + response.costUsd))

        return mapOf(
            "releaseNotes"       to response.text,
            "totalInputTokens"   to state.totalInputTokens + response.inputTokens,
            "totalOutputTokens"  to state.totalOutputTokens + response.outputTokens,
            "totalCostUsd"       to state.totalCostUsd + response.costUsd,
            "totalLatencyMs"     to state.totalLatencyMs + response.latencyMs
        )
    }
}
