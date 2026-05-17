package com.darothub.releasenotegenerator.agent

import com.darothub.releasenotegenerator.agent.nodes.*
import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.github.GitHubCommitFetcher
import com.darothub.releasenotegenerator.optimization.ModelRouter
import com.darothub.releasenotegenerator.rag.RagService
import org.bsc.langgraph4j.StateGraph
import org.bsc.langgraph4j.StateGraph.END
import org.bsc.langgraph4j.StateGraph.START
import org.bsc.langgraph4j.action.AsyncNodeAction.node_async
import org.springframework.stereotype.Component

/**
 * Defines and compiles the 5-node release notes agent graph.
 *
 * Graph shape (linear — no conditional branches at this phase):
 *
 *   START → fetch → classify → filter → draft → review → END
 *
 * LangGraph4j 1.5.x requires AsyncNodeAction for addNode.
 * We use the library's node_async() helper to wrap our sync NodeAction
 * implementations — they don't do real async work, the Anthropic SDK
 * calls are blocking, so CompletableFuture.completedFuture is fine.
 */
@Component
class ReleaseNotesGraph(
    private val fetcher: GitHubCommitFetcher,
    private val llm: AnthropicClientInterface,
    private val ragService: RagService? = null,
    private val modelRouter: ModelRouter? = null
) {
    fun build(): StateGraph<ReleaseNotesState> {
        val fetchNode    = FetchNode(fetcher)
        val classifyNode = ClassifyNode(llm)
        val filterNode   = FilterNode()
        val draftNode    = DraftNode(llm, ragService, modelRouter)
        val reviewNode   = ReviewNode(llm)

        return StateGraph(::ReleaseNotesState)
            .addNode("fetch",    node_async(fetchNode))
            .addNode("classify", node_async(classifyNode))
            .addNode("filter",   node_async(filterNode))
            .addNode("draft",    node_async(draftNode))
            .addNode("review",   node_async(reviewNode))
            .addEdge(START,      "fetch")
            .addEdge("fetch",    "classify")
            .addEdge("classify", "filter")
            .addEdge("filter",   "draft")
            .addEdge("draft",    "review")
            .addEdge("review",   END)
    }
}
