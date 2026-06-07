package com.darothub.releasenotegenerator.agent

import com.darothub.releasenotegenerator.agent.nodes.FilterNode
import com.darothub.releasenotegenerator.agent.nodes.ReviewNode
import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.model.ClassifiedCommit
import com.darothub.releasenotegenerator.model.CommitCategory
import com.darothub.releasenotegenerator.model.CommitInfo
import com.darothub.releasenotegenerator.model.Confidence
import com.darothub.releasenotegenerator.model.LlmResponse
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Regression test for the "agent silently dropped a real feature" bug, now with the
 * confidence-aware classifier in place.
 *
 * The defenses, all checked here:
 *   Layer 1a: FilterNode KEEPS a CHORE the model was unsure about (low/medium
 *             confidence), because an unsure CHORE might be a mislabeled feature.
 *   Layer 1b: FilterNode still DROPS a CHORE the model was sure about (high
 *             confidence), and still drops proven noise like merges and version bumps.
 *   Layer 2:  ReviewNode reviews against the FULL classified list (minus proven noise),
 *             so even a commit that Filter dropped is still put in front of the model
 *             and can be added back.
 *
 * No API keys needed. The nodes run directly with hand-built commits, and ReviewNode
 * uses a fake LLM that records the prompt it was asked to review.
 */
class SilentDropReproTest {

    private val realFeature = CommitInfo(
        sha = "a1b2c3d4", message = "Add OAuth2 single sign-on support",
        author = "dev", date = "2026-01-01"
    )

    private val bugfix      = ClassifiedCommit(CommitInfo("11111111", "Fix null pointer in parser", "d", "x"), CommitCategory.BUGFIX, Confidence.HIGH)
    private val versionBump = ClassifiedCommit(CommitInfo("22222222", "Bump version to 2.0.1", "d", "x"), CommitCategory.CHORE, Confidence.HIGH)
    private val mergeCommit = ClassifiedCommit(CommitInfo("33333333", "Merge pull request #42 from feature/x", "d", "x"), CommitCategory.CHORE, Confidence.HIGH)
    private val sureChore    = ClassifiedCommit(CommitInfo("44444444", "Reformat code with linter", "d", "x"), CommitCategory.CHORE, Confidence.HIGH)

    private fun state(classified: List<ClassifiedCommit>, draft: String = "") =
        ReleaseNotesState(mapOf("classifiedCommits" to classified, "releaseNotes" to draft))

    @Test
    fun `layer 1a - FilterNode keeps a feature mislabeled as CHORE when confidence is not high`() {
        // The classifier got it wrong, but it was not sure: low-confidence CHORE.
        val unsureMisclassified = ClassifiedCommit(realFeature, CommitCategory.CHORE, Confidence.LOW)

        val out = FilterNode().apply(state(listOf(bugfix, versionBump, unsureMisclassified)))
        val kept = (out["filteredCommits"] as List<*>).filterIsInstance<ClassifiedCommit>()

        assertTrue(
            kept.any { it.commit.sha == realFeature.sha },
            "An unsure CHORE may be a mislabeled feature, so FilterNode must keep it"
        )
    }

    @Test
    fun `layer 1b - FilterNode drops sure chores and proven noise`() {
        val out = FilterNode().apply(state(listOf(bugfix, versionBump, mergeCommit, sureChore)))
        val kept = (out["filteredCommits"] as List<*>).filterIsInstance<ClassifiedCommit>()

        assertTrue(kept.any { it.commit.sha == bugfix.commit.sha }, "a real bug fix is kept")
        assertFalse(kept.any { it.commit.sha == versionBump.commit.sha }, "version bump is proven noise")
        assertFalse(kept.any { it.commit.sha == mergeCommit.commit.sha }, "merge commit is proven noise")
        assertFalse(kept.any { it.commit.sha == sureChore.commit.sha }, "a high-confidence chore is dropped")
    }

    @Test
    fun `layer 2 - ReviewNode puts a dropped commit in front of the model anyway`() {
        // Worst case: the model was confidently wrong, so Filter drops the feature.
        val confidentlyWrong = ClassifiedCommit(realFeature, CommitCategory.CHORE, Confidence.HIGH)
        val draftMissingFeature = "## What's New\n\n### Bug Fixes\n- Fix null pointer in parser"

        var capturedUserPrompt = ""
        val fakeLlm = object : AnthropicClientInterface {
            override fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse {
                capturedUserPrompt = userPrompt
                return LlmResponse(text = "reviewed", inputTokens = 1, outputTokens = 1, costUsd = 0.0, latencyMs = 1)
            }
        }

        ReviewNode(fakeLlm).apply(
            state(listOf(bugfix, versionBump, confidentlyWrong), draft = draftMissingFeature)
        )

        // Review reads the full classified list, so the dropped feature still reaches the model...
        assertTrue(
            capturedUserPrompt.contains("OAuth2 single sign-on"),
            "ReviewNode must surface even a dropped commit so it can be recovered"
        )
        // ...but proven noise stays out of the review.
        assertFalse(
            capturedUserPrompt.contains("Bump version to 2.0.1"),
            "ReviewNode should still leave out proven noise"
        )
    }
}
