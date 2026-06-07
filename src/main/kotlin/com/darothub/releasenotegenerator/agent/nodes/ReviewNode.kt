package com.darothub.releasenotegenerator.agent.nodes

import com.darothub.releasenotegenerator.agent.ReleaseNotesState
import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

private const val REVIEW_MODEL = "claude-haiku-4-5"  // cheap — review is a light pass

private val SYSTEM_PROMPT = """
You are reviewing a draft of release notes against the original list of commits.

The commit list below is the full set of potentially meaningful changes. Their
categories were guessed by an earlier step and may be wrong, so judge each commit
by its message, not by any label.

Your job:
1. Check whether any commit that describes a real, user-facing change is missing
   from the draft. That means a feature, a bug fix, a breaking change, a
   performance change, or a documentation change.
2. If every meaningful change is already covered, return the draft unchanged.
3. If a meaningful change was missed, add it to the right section and return the
   complete updated notes.

Ignore pure noise such as merge commits, version bumps, CI changes, and formatting.

Return ONLY the final Markdown release notes. No commentary, no explanation.
""".trimIndent()

/**
 * Node 5 — Review
 *
 * A cheap self-check pass using Haiku. This is the second safety net against the
 * silent drop bug.
 *
 * The key fix: this node reads the FULL classified commit list (state.classifiedCommits),
 * not the already-filtered list. FilterNode and DraftNode work off categories, and a
 * misclassified feature can slip past both. By reviewing against the full list (with
 * only proven noise removed, using the same CommitNoise rule as FilterNode), this node
 * can notice a real change that is missing from the draft and add it back.
 *
 * Earlier this node reviewed against state.filteredCommits, which had already lost any
 * mislabeled feature. So it could never recover one. Reviewing the full list fixes that.
 *
 * Returns: delta map containing the final "releaseNotes" plus accumulated cost fields
 */
class ReviewNode(private val llm: AnthropicClientInterface) : NodeAction<ReleaseNotesState> {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val draft = state.releaseNotes

        // Start from the FULL classified list, remove only proven noise.
        // We do NOT exclude CHORE here, because a mislabeled feature is the exact
        // thing we are trying to catch.
        val candidates = state.classifiedCommits
            .filter { !CommitNoise.isNoise(it.commit.message) }

        if (candidates.isEmpty()) {
            log.info("[ReviewNode] No meaningful commits — skipping review")
            return mapOf("releaseNotes" to draft)
        }

        log.info("[ReviewNode] Reviewing draft against {} candidate commits with {}",
            candidates.size, REVIEW_MODEL)

        // We deliberately leave the category label off the summary. The label may be
        // wrong, and showing it could make the review model trust a bad guess. We want
        // it to judge by the message text alone.
        val commitSummary = candidates
            .take(80)  // cap context — if the draft covered 80, it covered enough
            .joinToString("\n") { cc ->
                "- ${cc.commit.sha.take(8)} ${cc.commit.message.lines().first()}"
            }

        val userPrompt = """
Original commits (judge by the message, not any label):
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
