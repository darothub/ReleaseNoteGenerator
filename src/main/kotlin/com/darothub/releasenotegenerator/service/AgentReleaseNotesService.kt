package com.darothub.releasenotegenerator.service

import com.darothub.releasenotegenerator.agent.ReleaseNotesGraph
import com.darothub.releasenotegenerator.model.GenerateResponse
import com.darothub.releasenotegenerator.model.ResponseMetadata
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.cache.annotation.Cacheable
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

    @Cacheable("releaseNotes", key = "'agent:' + #repo + ':' + #fromRef + ':' + #toRef")
    fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse =
        generateFromCommits(repo, fromRef, toRef, emptyList())

    /**
     * Run the agent pipeline with pre-fetched commits.
     * When commits are provided, FetchNode skips the GitHub API call.
     * Used by the eval runner to avoid re-fetching per service.
     */
    internal fun generateFromCommits(
        repo: String,
        fromRef: String,
        toRef: String,
        commits: List<com.darothub.releasenotegenerator.model.CommitInfo>
    ): GenerateResponse {
        log.info("Starting agent pipeline for {} {}→{} ({} commits pre-loaded)",
            repo, fromRef, toRef, commits.size)

        val compiled = graph.build().compile()

        val initialState = buildMap<String, Any> {
            put("repo",    repo)
            put("fromRef", fromRef)
            put("toRef",   toRef)
            if (commits.isNotEmpty()) put("commits", commits)
        }

        val finalState = compiled.invoke(initialState)
            .orElseThrow { RuntimeException("Agent graph returned no state for $repo") }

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
