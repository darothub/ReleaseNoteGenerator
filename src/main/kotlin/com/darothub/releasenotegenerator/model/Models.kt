package com.darothub.releasenotegenerator.model

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern

data class GenerateRequest(
    @field:NotBlank(message = "repo must not be blank")
    @field:Pattern(
        regexp = "^[\\w.-]+/[\\w.-]+$",
        message = "repo must be in owner/name format"
    )
    val repo: String = "",

    @field:NotBlank(message = "fromRef must not be blank")
    val fromRef: String = "",

    @field:NotBlank(message = "toRef must not be blank")
    val toRef: String = ""
)

data class GenerateResponse(
    val repo: String,
    val fromRef: String,
    val toRef: String,
    val releaseNotes: String,
    val metadata: ResponseMetadata
)

data class ResponseMetadata(
    val commitsAnalyzed: Int,
    val model: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val costUsd: Double,
    val latencyMs: Long
)

data class CommitInfo(
    val sha: String,
    val message: String,
    val author: String,
    val date: String,
    val prTitle: String? = null,
    val prNumber: Int? = null
) : java.io.Serializable

// ── Agent models ─────────────────────────────────────────────────────────────

/**
 * How a commit was categorised by the ClassifyNode.
 * CHORE = internal noise (merge commits, CI fixes, version bumps) — filtered out later.
 */
enum class CommitCategory {
    FEATURE, BUGFIX, BREAKING, PERF, DOCS, CHORE
}

/**
 * How sure the classifier was about a commit's category.
 *
 * This lets the pipeline treat an unsure label differently from a confident one.
 * A LOW or MEDIUM confidence CHORE is kept (it might be a mislabeled feature),
 * while a HIGH confidence CHORE can be safely dropped.
 */
enum class Confidence { HIGH, MEDIUM, LOW }

data class ClassifiedCommit(
    val commit: CommitInfo,
    val category: CommitCategory,
    val confidence: Confidence = Confidence.MEDIUM,
    val reason: String = ""
) : java.io.Serializable

data class LlmResponse(
    val text: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val costUsd: Double,
    val latencyMs: Long
)
