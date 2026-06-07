package com.darothub.releasenotegenerator.agent.nodes

/**
 * The single, shared definition of "deterministic noise".
 *
 * These are commits we can prove are not worth release notes from the message
 * alone: merge commits, version bumps, CI changes, formatting. We can trust
 * these patterns because the author wrote them, not because a model guessed.
 *
 * Why this lives in one place:
 *   FilterNode uses it to decide what to delete.
 *   ReviewNode uses the SAME rule to decide what the draft must still cover.
 * If the two used different rules, a commit could be dropped by one step and
 * ignored by the other, which is exactly how the silent drop bug happened.
 * One definition keeps both steps honest.
 *
 * Important: a commit being labeled CHORE by the classifier is NOT noise.
 * The classifier sometimes mislabels a real feature as CHORE, so we never
 * delete a commit on the label alone. Only a real noise pattern can drop it.
 */
object CommitNoise {

    private val patterns = listOf(
        Regex("^Merge (pull request|branch|remote)", RegexOption.IGNORE_CASE),
        Regex("^bump version", RegexOption.IGNORE_CASE),
        Regex("^prepare (release|v)", RegexOption.IGNORE_CASE),
        Regex("^release v?\\d", RegexOption.IGNORE_CASE),
        Regex("^chore(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        Regex("^ci(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        Regex("^style(\\(.+\\))?:", RegexOption.IGNORE_CASE),
        Regex("^build(\\(.+\\))?:", RegexOption.IGNORE_CASE)
    )

    /** True only when the commit message clearly matches a known noise pattern. */
    fun isNoise(commitMessage: String): Boolean {
        val firstLine = commitMessage.lines().firstOrNull()?.trim() ?: return false
        return patterns.any { it.containsMatchIn(firstLine) }
    }
}
