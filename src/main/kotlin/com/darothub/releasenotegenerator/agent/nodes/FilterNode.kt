package com.darothub.releasenotegenerator.agent.nodes

import com.darothub.releasenotegenerator.agent.ReleaseNotesState
import com.darothub.releasenotegenerator.model.CommitCategory
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

/**
 * Node 3 — Filter
 *
 * Drops noise commits so the DraftNode works with a smaller, higher-signal set.
 * This is entirely deterministic — no LLM call needed.
 *
 * Filtered out:
 *   - Any commit ClassifyNode tagged as CHORE
 *   - Merge commits (message starts with "Merge ")
 *   - Pure version bump commits ("bump version", "release v", "prepare release")
 *
 * Why this matters: the naive baseline sends ALL 200 commits to Sonnet.
 * After filtering a typical large repo goes from 200 → ~40 meaningful commits.
 * The DraftNode prompt is shorter, focused, and the model can give each commit
 * proper attention instead of skimming.
 *
 * Returns: delta map containing "filteredCommits"
 */
class FilterNode : NodeAction<ReleaseNotesState> {

    private val log = LoggerFactory.getLogger(javaClass)

    private val noisePatterns = listOf(
        Regex("^Merge (pull request|branch|remote)", RegexOption.IGNORE_CASE),
        Regex("^bump version", RegexOption.IGNORE_CASE),
        Regex("^prepare (release|v)", RegexOption.IGNORE_CASE),
        Regex("^release v?\\d", RegexOption.IGNORE_CASE),
        Regex("^chore(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        Regex("^ci(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        Regex("^style(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        Regex("^build(\\(.+\\))?:", RegexOption.IGNORE_CASE)
    )

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val classified = state.classifiedCommits

        val filtered = classified.filter { cc ->
            // Keep anything not tagged as CHORE by the classifier
            if (cc.category == CommitCategory.CHORE) return@filter false
            // Double-check with message patterns (catches cases the LLM missed)
            val firstLine = cc.commit.message.lines().first()
            val matchesNoise = noisePatterns.any { it.containsMatchIn(firstLine) }
            !matchesNoise
        }

        log.info(
            "[FilterNode] {} → {} commits after filtering ({} dropped as noise)",
            classified.size, filtered.size, classified.size - filtered.size
        )

        return mapOf("filteredCommits" to filtered)
    }
}
