package com.darothub.releasenotegenerator.agent.nodes

import com.darothub.releasenotegenerator.agent.ReleaseNotesState
import com.darothub.releasenotegenerator.model.ClassifiedCommit
import com.darothub.releasenotegenerator.model.CommitCategory
import com.darothub.releasenotegenerator.model.Confidence
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

/**
 * Node 3 — Filter
 *
 * Drops noise commits so the DraftNode works with a smaller, higher-signal set.
 * This is entirely deterministic. No LLM call needed.
 *
 * What we drop:
 *   1. Commits whose message clearly matches a noise pattern (merges, version
 *      bumps, CI, formatting). See CommitNoise.
 *   2. Commits the classifier labeled CHORE AND was HIGH confidence about. If the
 *      model is sure something is housekeeping, we trust that.
 *
 * What we deliberately KEEP:
 *   - A CHORE with LOW or MEDIUM confidence. An unsure CHORE might be a mislabeled
 *     feature, which is exactly the silent drop bug. So we keep it and let later
 *     steps decide, rather than deleting on a shaky guess.
 *   - Everything in a meaningful category.
 *
 * ReviewNode is a second safety net: it reads the FULL classified list, so even a
 * confidently-but-wrongly dropped commit can still be added back.
 *
 * Returns: delta map containing "filteredCommits"
 */
class FilterNode : NodeAction<ReleaseNotesState> {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val classified = state.classifiedCommits

        val filtered = mutableListOf<ClassifiedCommit>()
        val dropped = mutableListOf<Pair<ClassifiedCommit, String>>()  // commit + why it was dropped

        for (cc in classified) {
            when {
                CommitNoise.isNoise(cc.commit.message) ->
                    dropped += cc to "proven noise pattern"
                cc.category == CommitCategory.CHORE && cc.confidence == Confidence.HIGH ->
                    dropped += cc to "high-confidence chore"
                else ->
                    filtered += cc
            }
        }

        log.info(
            "[FilterNode] {} → {} commits after filtering ({} dropped)",
            classified.size, filtered.size, dropped.size
        )

        // Make every removal visible and auditable. A commit silently leaving the
        // pipeline here is exactly how a real feature can vanish from the notes,
        // so we log WHICH commit left and WHY, not just the count.
        for ((cc, reason) in dropped) {
            log.info(
                "[FilterNode] dropped {} [{} / {}] \"{}\" — reason: {}",
                cc.commit.sha.take(8), cc.category, cc.confidence,
                cc.commit.message.lines().first().take(72), reason
            )
        }

        return mapOf("filteredCommits" to filtered)
    }
}
