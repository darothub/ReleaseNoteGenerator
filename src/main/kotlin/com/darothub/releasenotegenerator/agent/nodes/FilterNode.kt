package com.darothub.releasenotegenerator.agent.nodes

import com.darothub.releasenotegenerator.agent.ReleaseNotesState
import com.darothub.releasenotegenerator.model.ClassifiedCommit
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

/**
 * Node 3 — Filter
 *
 * Drops noise commits so the DraftNode works with a smaller, higher-signal set.
 * This is entirely deterministic. No LLM call needed.
 *
 * What we drop:
 *   - Only commits whose message clearly matches a noise pattern
 *     (merges, version bumps, CI, formatting). See CommitNoise.
 *
 * What we deliberately do NOT do anymore:
 *   - We do NOT drop a commit just because the classifier labeled it CHORE.
 *     The cheap classifier sometimes mislabels a real feature as CHORE. If we
 *     trusted that label and deleted the commit, the feature would vanish from
 *     the notes with no error and no warning. That was the silent drop bug.
 *     So the CHORE label is now only a hint for the draft, never a delete order.
 *     ReviewNode is the second safety net that adds back anything still missed.
 *
 * Returns: delta map containing "filteredCommits"
 */
class FilterNode : NodeAction<ReleaseNotesState> {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val classified = state.classifiedCommits

        val filtered = mutableListOf<ClassifiedCommit>()
        val dropped = mutableListOf<ClassifiedCommit>()

        for (cc in classified) {
            if (CommitNoise.isNoise(cc.commit.message)) {
                dropped += cc
            } else {
                filtered += cc
            }
        }

        log.info(
            "[FilterNode] {} → {} commits after filtering ({} dropped as noise)",
            classified.size, filtered.size, dropped.size
        )

        // Make every removal visible and auditable. A commit silently leaving the
        // pipeline here is exactly how a real feature can vanish from the notes,
        // so we log WHICH commit left and WHY, not just the count.
        for (cc in dropped) {
            log.info(
                "[FilterNode] dropped {} [{}] \"{}\" — reason: matched noise pattern",
                cc.commit.sha.take(8), cc.category,
                cc.commit.message.lines().first().take(72)
            )
        }

        return mapOf("filteredCommits" to filtered)
    }
}
