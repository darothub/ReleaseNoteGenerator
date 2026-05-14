package com.darothub.releasenotegenerator.service

import com.darothub.releasenotegenerator.agent.ReleaseNotesGraph
import com.darothub.releasenotegenerator.model.GenerateResponse
import com.darothub.releasenotegenerator.model.ResponseMetadata
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

/**
 * Agent-based release notes service.
 *
 * Runs the 5-node LangGraph4j pipeline:
 *   Fetch → Classify (Haiku) → Filter (deterministic) → Draft (Sonnet) → Review (Haiku)
 *
 * Produces the same GenerateResponse shape as NaiveReleaseNotesService so the
 * controller and eval runner can swap between them without any other changes.
 */
@Service
class AgentReleaseNotesService(
    private val graph: ReleaseNotesGraph,
    @Value("\${app.model:claude-sonnet-4-5}")
    private val model: String
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse {
        log.info("Starting agent pipeline for {} {}→{}", repo, fromRef, toRef)

        val compiled = graph.build().compile()

        val finalState = compiled.invoke(
            mapOf(
                "repo"    to repo,
                "fromRef" to fromRef,
                "toRef"   to toRef
            )
        ).orElseThrow { RuntimeException("Agent graph returned no state for $repo") }

        log.info(
            "Agent pipeline complete: {} commits → {} filtered → \${}",
            finalState.commits.size,
            finalState.filteredCommits.size,
            String.format("%.4f", finalState.totalCostUsd)
        )

        return GenerateResponse(
            repo         = repo,
            fromRef      = fromRef,
            toRef        = toRef,
            releaseNotes = finalState.releaseNotes,
            metadata     = ResponseMetadata(
                commitsAnalyzed = finalState.commits.size,
                model           = model,
                inputTokens     = finalState.totalInputTokens,
                outputTokens    = finalState.totalOutputTokens,
                costUsd         = finalState.totalCostUsd,
                latencyMs       = finalState.totalLatencyMs
            )
        )
    }
}
