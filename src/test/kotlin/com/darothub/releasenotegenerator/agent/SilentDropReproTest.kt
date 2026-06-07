package com.darothub.releasenotegenerator.agent

import com.darothub.releasenotegenerator.agent.nodes.FilterNode
import com.darothub.releasenotegenerator.agent.nodes.ReviewNode
import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.model.ClassifiedCommit
import com.darothub.releasenotegenerator.model.CommitCategory
import com.darothub.releasenotegenerator.model.CommitInfo
import com.darothub.releasenotegenerator.model.LlmResponse
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Regression test for the "agent silently dropped a real feature" bug.
 *
 * The bug: the cheap ClassifyNode sometimes mislabels a genuine FEATURE commit as
 * CHORE. The old FilterNode then deleted every CHORE commit, so the feature vanished
 * before DraftNode ever saw it. No exception, no warning.
 *
 * The fix has two layers, and this test checks both:
 *   1. FilterNode now drops a commit ONLY when its message matches a proven noise
 *      pattern, never on the CHORE label alone. So a mislabeled feature survives.
 *   2. ReviewNode now reviews the draft against the FULL classified list (minus proven
 *      noise), so even if a feature slipped past, the review step sees it is missing.
 *
 * No API keys needed. Layer 1 uses the real FilterNode. Layer 2 uses the real
 * ReviewNode with a fake LLM that records the prompt it was asked to review.
 */
class SilentDropReproTest {

    private val realFeature = CommitInfo(
        sha = "a1b2c3d4", message = "Add OAuth2 single sign-on support",
        author = "dev", date = "2026-01-01"
    )

    // Background commits, including real noise (a version bump and a merge).
    private val bugfix      = ClassifiedCommit(CommitInfo("11111111", "Fix null pointer in parser", "d", "x"), CommitCategory.BUGFIX)
    private val versionBump = ClassifiedCommit(CommitInfo("22222222", "Bump version to 2.0.1", "d", "x"), CommitCategory.CHORE)
    private val mergeCommit = ClassifiedCommit(CommitInfo("33333333", "Merge pull request #42 from feature/x", "d", "x"), CommitCategory.CHORE)

    private fun state(classified: List<ClassifiedCommit>, draft: String = "") =
        ReleaseNotesState(mapOf("classifiedCommits" to classified, "releaseNotes" to draft))

    @Test
    fun `layer 1 - FilterNode keeps a feature even when it is mislabeled as CHORE`() {
        // The classifier got it wrong: a real feature tagged CHORE.
        val misclassified = ClassifiedCommit(realFeature, CommitCategory.CHORE)

        val out = FilterNode().apply(state(listOf(bugfix, versionBump, mergeCommit, misclassified)))
        val kept = (out["filteredCommits"] as List<*>).filterIsInstance<ClassifiedCommit>()

        // The feature survives now, despite the wrong label.
        assertTrue(
            kept.any { it.commit.sha == realFeature.sha },
            "FilterNode must keep a mislabeled feature. It may only drop on proven noise."
        )
        // Real noise is still removed.
        assertFalse(kept.any { it.commit.sha == versionBump.commit.sha }, "version bump is proven noise, should be dropped")
        assertFalse(kept.any { it.commit.sha == mergeCommit.commit.sha }, "merge commit is proven noise, should be dropped")
    }

    @Test
    fun `layer 2 - ReviewNode puts a mislabeled feature in front of the model`() {
        val misclassified = ClassifiedCommit(realFeature, CommitCategory.CHORE)
        // A draft that mentions the bug fix but NOT the OAuth2 feature.
        val draftMissingFeature = "## What's New\n\n### Bug Fixes\n- Fix null pointer in parser"

        // Fake LLM that records the prompt it is asked to review.
        var capturedUserPrompt = ""
        val fakeLlm = object : AnthropicClientInterface {
            override fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse {
                capturedUserPrompt = userPrompt
                return LlmResponse(text = "reviewed", inputTokens = 1, outputTokens = 1, costUsd = 0.0, latencyMs = 1)
            }
        }

        ReviewNode(fakeLlm).apply(
            state(listOf(bugfix, versionBump, mergeCommit, misclassified), draft = draftMissingFeature)
        )

        // Review must see the mislabeled feature so it can add it back...
        assertTrue(
            capturedUserPrompt.contains("OAuth2 single sign-on"),
            "ReviewNode must put the mislabeled feature in front of the model"
        )
        // ...but proven noise must NOT clutter the review.
        assertFalse(
            capturedUserPrompt.contains("Bump version to 2.0.1"),
            "ReviewNode should still leave out proven noise"
        )
    }
}
