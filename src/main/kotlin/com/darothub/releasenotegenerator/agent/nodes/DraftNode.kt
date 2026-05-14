package com.darothub.releasenotegenerator.agent.nodes

import com.darothub.releasenotegenerator.agent.ReleaseNotesState
import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.model.ClassifiedCommit
import com.darothub.releasenotegenerator.model.CommitCategory
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

private const val DRAFT_MODEL = "claude-sonnet-4-5"

private val SYSTEM_PROMPT = """
You are a technical writer generating release notes for software projects.
The commits have already been classified and filtered — every commit you receive
is meaningful. Noise and housekeeping have been removed.

Output format:
## What's New

### Breaking Changes
- ...

### Features
- ...

### Bug Fixes
- ...

### Performance Improvements
- ...

### Documentation
- ...

Rules:
- Only include sections that have entries. Omit empty sections entirely.
- Breaking Changes must always come first if present.
- Each bullet: what changed and why it matters. One sentence, present tense.
- Group closely related commits into a single bullet (e.g. two fixups for the same feature).
- Do not hallucinate. Only use information from the commit list provided.
""".trimIndent()

/**
 * Node 4 — Draft
 *
 * Writes the release notes from the filtered, classified commit list.
 * Key difference from naive baseline: commits arrive pre-grouped by category,
 * so the prompt explicitly signals to the model what belongs in each section.
 *
 * Returns: delta map containing "releaseNotes" + accumulated cost/token fields
 */
class DraftNode(private val llm: AnthropicClientInterface) : NodeAction<ReleaseNotesState> {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val filtered = state.filteredCommits
        if (filtered.isEmpty()) {
            log.warn("[DraftNode] No filtered commits — returning minimal notes")
            return mapOf(
                "releaseNotes" to "## What's New\n\nNo significant changes in this release."
            )
        }

        log.info("[DraftNode] Drafting from {} filtered commits with {}", filtered.size, DRAFT_MODEL)

        val userPrompt = buildPrompt(state.repo, state.fromRef, state.toRef, filtered)
        val response = llm.generate(SYSTEM_PROMPT, userPrompt, DRAFT_MODEL)

        log.info("[DraftNode] Draft complete ({} output tokens)", response.outputTokens)

        return mapOf(
            "releaseNotes"       to response.text,
            "totalInputTokens"   to state.totalInputTokens + response.inputTokens,
            "totalOutputTokens"  to state.totalOutputTokens + response.outputTokens,
            "totalCostUsd"       to state.totalCostUsd + response.costUsd,
            "totalLatencyMs"     to state.totalLatencyMs + response.latencyMs
        )
    }

    private fun buildPrompt(
        repo: String,
        fromRef: String,
        toRef: String,
        commits: List<ClassifiedCommit>
    ): String {
        // Group by category so the model sees them pre-sorted
        val byCategory = CommitCategory.entries
            .filter { it != CommitCategory.CHORE }
            .associateWith { cat -> commits.filter { it.category == cat } }
            .filterValues { it.isNotEmpty() }

        val sections = byCategory.entries.joinToString("\n\n") { (cat, items) ->
            val label = cat.name.replace("_", " ").lowercase()
                .replaceFirstChar { it.uppercase() }
            val lines = items.joinToString("\n") { cc ->
                "- ${cc.commit.sha.take(8)} ${cc.commit.message.lines().first()}"
            }
            "[$label]\n$lines"
        }

        return """
Repo: $repo
Range: $fromRef → $toRef
Meaningful commits (${commits.size} total, noise removed):

$sections

Generate release notes.
""".trimIndent()
    }
}
