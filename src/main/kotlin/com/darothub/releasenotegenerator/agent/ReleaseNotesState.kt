package com.darothub.releasenotegenerator.agent

import com.darothub.releasenotegenerator.model.ClassifiedCommit
import com.darothub.releasenotegenerator.model.CommitInfo
import org.bsc.langgraph4j.state.AgentState

/**
 * The shared state object that flows through every node in the agent graph.
 *
 * LangGraph4j stores state as Map<String, Any> internally.
 * This class wraps that map with typed accessors so node code is readable.
 *
 * How state updates work:
 *   Each node returns a Map<String, Any> containing ONLY the fields it changed.
 *   LangGraph4j merges that delta into the existing state before passing it to
 *   the next node. Think of it like Redux reducers — immutable, delta-based.
 *
 * So FetchNode returns:   mapOf("commits" to listOf(...))
 *    ClassifyNode returns: mapOf("classifiedCommits" to listOf(...))
 *    FilterNode returns:   mapOf("filteredCommits" to listOf(...))
 *    DraftNode returns:    mapOf("releaseNotes" to "## What's New...")
 *    ReviewNode returns:   mapOf("releaseNotes" to finalNotes, "totalCostUsd" to cost)
 */
class ReleaseNotesState(data: Map<String, Any>) : AgentState(data) {

    val repo: String
        get() = value<String>("repo").orElseThrow { IllegalStateException("repo missing from state") }

    val fromRef: String
        get() = value<String>("fromRef").orElseThrow { IllegalStateException("fromRef missing from state") }

    val toRef: String
        get() = value<String>("toRef").orElseThrow { IllegalStateException("toRef missing from state") }

    @Suppress("UNCHECKED_CAST")
    val commits: List<CommitInfo>
        get() = value<List<CommitInfo>>("commits").orElse(emptyList())

    @Suppress("UNCHECKED_CAST")
    val classifiedCommits: List<ClassifiedCommit>
        get() = value<List<ClassifiedCommit>>("classifiedCommits").orElse(emptyList())

    @Suppress("UNCHECKED_CAST")
    val filteredCommits: List<ClassifiedCommit>
        get() = value<List<ClassifiedCommit>>("filteredCommits").orElse(emptyList())

    val releaseNotes: String
        get() = value<String>("releaseNotes").orElse("")

    val totalInputTokens: Long
        get() = value<Long>("totalInputTokens").orElse(0L)

    val totalOutputTokens: Long
        get() = value<Long>("totalOutputTokens").orElse(0L)

    val totalCostUsd: Double
        get() = value<Double>("totalCostUsd").orElse(0.0)

    val totalLatencyMs: Long
        get() = value<Long>("totalLatencyMs").orElse(0L)
}
