package com.darothub.releasenotegenerator.eval

import com.darothub.releasenotegenerator.model.CommitInfo

/**
 * Cheap, deterministic checks that run on every eval output.
 * No LLM calls — these are instant and free.
 *
 * Five checks, one point each (max score = 5):
 *  1. Valid Markdown  — output contains at least one ## header
 *  2. Sections present — at least one recognised section heading exists
 *  3. Key changes covered — all expectedKeyChanges substrings appear (skipped if list is empty)
 *  4. No hallucinated SHAs — no SHA-like tokens that aren't in the real commit list
 *  5. Word count in bounds — between MIN_WORDS and MAX_WORDS
 */
class DeterministicChecker {

    companion object {
        private val KNOWN_SECTIONS = listOf(
            "Features", "Bug Fixes", "Breaking Changes",
            "Other Changes", "Deprecations", "What's New",
            "Improvements", "Performance", "Security", "Fixes"
        )
        // Matches 7-40 lowercase hex chars surrounded by word boundaries
        private val SHA_PATTERN = Regex("""\b[0-9a-f]{7,40}\b""")
        private const val MIN_WORDS = 50
        private const val MAX_WORDS = 3000
    }

    fun check(
        releaseNotes: String,
        expectedKeyChanges: List<String>,
        commits: List<CommitInfo>
    ): DeterministicResult {

        // 1. Valid Markdown
        val isValidMarkdown = releaseNotes.contains("##")

        // 2. At least one known section heading present
        val hasSections = KNOWN_SECTIONS.any { section ->
            releaseNotes.contains(section, ignoreCase = true)
        }

        // 3. Key changes coverage (substring match, case-insensitive)
        val keyChangesCovered = expectedKeyChanges.count { change ->
            releaseNotes.contains(change, ignoreCase = true)
        }

        // 4. Hallucination check — find any 7-40 char hex strings in the output
        //    and flag those not traceable to a real commit SHA
        val realShas = commits.map { it.sha.lowercase() }.toSet()
        val hallucinatedShas = SHA_PATTERN
            .findAll(releaseNotes.lowercase())
            .map { it.value }
            .filter { candidate ->
                // allow if any real SHA starts with this candidate or vice-versa
                realShas.none { real ->
                    real.startsWith(candidate) || candidate.startsWith(real.take(7))
                }
            }
            .distinct()
            .toList()

        // 5. Word count
        val wordCount = releaseNotes.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.size
        val withinWordBounds = wordCount in MIN_WORDS..MAX_WORDS

        return DeterministicResult(
            isValidMarkdown = isValidMarkdown,
            hasSections = hasSections,
            keyChangesCovered = keyChangesCovered,
            keyChangesTotal = expectedKeyChanges.size,
            hallucinatedShas = hallucinatedShas,
            wordCount = wordCount,
            withinWordBounds = withinWordBounds
        )
    }
}
