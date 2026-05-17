package com.darothub.releasenotegenerator.service

import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.github.GitHubCommitFetcher
import com.darothub.releasenotegenerator.model.CommitInfo
import com.darothub.releasenotegenerator.model.GenerateResponse
import com.darothub.releasenotegenerator.model.ResponseMetadata
import com.darothub.releasenotegenerator.optimization.ModelRouter
import com.darothub.releasenotegenerator.rag.RagService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service

private const val DEFAULT_MODEL = "claude-sonnet-4-5"

// Exposed so the eval runner can use it as a fallback when no prompt files exist
val SYSTEM_PROMPT = """
You are a technical writer generating release notes for software projects.
Given a list of commits (with optional PR context), produce clear, categorized Markdown release notes.

Output format:
## What's New

### Features
- ...

### Bug Fixes
- ...

### Breaking Changes
- ...

### Other Changes
- ...

Rules:
- Only include sections that have entries. Omit empty sections.
- Be concise but specific. Each bullet should say what changed and why it matters to users.
- Do not hallucinate or invent changes not present in the commit list.
- If a commit message is unclear, summarize it faithfully without embellishing.
- Use present tense ("Add X", "Fix Y", not "Added X", "Fixed Y").
""".trimIndent()

@Service
class NaiveReleaseNotesService(
    private val githubFetcher: GitHubCommitFetcher,
    private val anthropicClient: AnthropicClientInterface,
    @Value("\${app.model:$DEFAULT_MODEL}")
    private val model: String,
    // Optional — if null, RAG / routing are skipped (e.g. eval runner)
    private val ragService: RagService? = null,
    private val modelRouter: ModelRouter? = null
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Phase 6 — Optimization 3: cache by (repo, fromRef, toRef).
    // A diff between two fixed Git tags never changes, so a 4-hour TTL is safe.
    // Cache is only active when called through the Spring proxy (i.e. from the controller).
    @Cacheable("releaseNotes", key = "#repo + ':' + #fromRef + ':' + #toRef")
    fun generate(repo: String, fromRef: String, toRef: String): GenerateResponse {
        val commits = githubFetcher.fetchCommits(repo, fromRef, toRef)
        return generateFromCommits(repo, fromRef, toRef, commits)
    }

    /**
     * Generate release notes from a pre-fetched commit list.
     * When ragService is wired, retrieves similar past examples and includes
     * them in the prompt as style guidance. After generation, stores the result.
     */
    internal fun generateFromCommits(
        repo: String,
        fromRef: String,
        toRef: String,
        commits: List<CommitInfo>,
        systemPrompt: String = SYSTEM_PROMPT
    ): GenerateResponse {
        // Phase 6 — Optimization 1: route to haiku for small repos
        val selectedModel = modelRouter?.selectModel(commits.size) ?: model
        if (selectedModel != model) {
            log.info("ModelRouter: {} commits → {} (was {})", commits.size, selectedModel, model)
        }

        log.info("Building prompt with {} commits for {} using {}", commits.size, repo, selectedModel)

        val commitText = buildCommitText(commits)
        val examples   = ragService?.retrieveSimilar(commitText) ?: emptyList()
        val userPrompt = buildPrompt(repo, fromRef, toRef, commits, examples)

        val llmResponse = anthropicClient.generate(systemPrompt, userPrompt, selectedModel)

        val response = GenerateResponse(
            repo         = repo,
            fromRef      = fromRef,
            toRef        = toRef,
            releaseNotes = llmResponse.text,
            metadata     = ResponseMetadata(
                commitsAnalyzed = commits.size,
                model           = selectedModel,
                inputTokens     = llmResponse.inputTokens,
                outputTokens    = llmResponse.outputTokens,
                costUsd         = llmResponse.costUsd,
                latencyMs       = llmResponse.latencyMs
            )
        )

        // Store this result as a future example (grows the RAG corpus over time)
        ragService?.store(repo, fromRef, toRef, llmResponse.text)

        return response
    }

    private fun buildCommitText(commits: List<CommitInfo>): String =
        commits.joinToString("\n") { "- ${it.sha.take(8)} ${it.message.lines().first()}" }

    private fun buildPrompt(
        repo: String,
        fromRef: String,
        toRef: String,
        commits: List<CommitInfo>,
        examples: List<com.darothub.releasenotegenerator.rag.ReleaseNotesExample>
    ): String {
        val commitLines = commits.joinToString("\n") { commit ->
            val prInfo = if (commit.prTitle != null) " [PR #${commit.prNumber}: ${commit.prTitle}]" else ""
            "- ${commit.sha.take(8)} ${commit.message.lines().first()}$prInfo"
        }

        val examplesSection = if (examples.isEmpty()) "" else buildString {
            appendLine()
            appendLine("Style examples from similar past releases (match this format and tone):")
            examples.forEachIndexed { i, ex ->
                appendLine()
                appendLine("--- Example ${i + 1}: ${ex.repo} ${ex.fromRef}→${ex.toRef} ---")
                appendLine(ex.releaseNotes.take(800))
                appendLine("---")
            }
        }

        return """
Repo: $repo
Range: $fromRef → $toRef
Total commits: ${commits.size}
$examplesSection
Commits:
$commitLines

Generate release notes for this version range.
""".trimIndent()
    }
}
