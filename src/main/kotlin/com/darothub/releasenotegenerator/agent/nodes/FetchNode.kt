package com.darothub.releasenotegenerator.agent.nodes

import com.darothub.releasenotegenerator.agent.ReleaseNotesState
import com.darothub.releasenotegenerator.github.GitHubCommitFetcher
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

/**
 * Node 1 — Fetch
 *
 * Pulls commits from GitHub for the given repo + ref range.
 * Nothing smart here — this is pure I/O. The intelligence starts in ClassifyNode.
 *
 * Returns: delta map containing "commits"
 */
class FetchNode(private val fetcher: GitHubCommitFetcher) : NodeAction<ReleaseNotesState> {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        log.info("[FetchNode] Fetching commits for {} {}→{}", state.repo, state.fromRef, state.toRef)
        val commits = fetcher.fetchCommits(state.repo, state.fromRef, state.toRef)
        log.info("[FetchNode] Fetched {} commits", commits.size)
        return mapOf("commits" to commits)
    }
}
