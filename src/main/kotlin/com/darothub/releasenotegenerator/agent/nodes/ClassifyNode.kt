package com.darothub.releasenotegenerator.agent.nodes

import com.darothub.releasenotegenerator.agent.ReleaseNotesState
import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.model.ClassifiedCommit
import com.darothub.releasenotegenerator.model.CommitCategory
import com.darothub.releasenotegenerator.model.CommitInfo
import com.darothub.releasenotegenerator.model.Confidence
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.bsc.langgraph4j.action.NodeAction
import org.slf4j.LoggerFactory

private const val CLASSIFY_MODEL = "claude-haiku-4-5"  // cheap — classification only

private val SYSTEM_PROMPT = """
You are a commit classifier. For each commit, choose exactly one category.

Categories, in priority order. If a commit could fit more than one, choose the
one highest in this list:

- BREAKING : changes that break existing behaviour, or remove or rename a public API.
- FEATURE  : adds new functionality, a new option, or new user-facing behaviour.
- BUGFIX   : fixes wrong behaviour, a crash, or a regression.
- PERF     : makes something faster or use less memory, with no new behaviour.
- DOCS     : changes only documentation, comments, or examples.
- CHORE    : pure housekeeping with NO user impact. Use ONLY for: merge commits,
             version bumps, release prep, CI or build config, code formatting,
             and internal test-only changes.

Decision rules:
1. CHORE is not a default. Use it only when the commit clearly matches the
   housekeeping list above.
2. If a commit could plausibly affect a user of the software, never label it
   CHORE. When in doubt between CHORE and a meaningful category, choose the
   meaningful one.
3. A refactor that changes behaviour is a FEATURE or BUGFIX, not a CHORE.

For each commit return:
- "sha": the short sha exactly as given.
- "category": one of the categories above.
- "confidence": "high", "medium", or "low" for how sure you are.
- "reason": a short phrase, at most 8 words, justifying the choice.

Return ONLY a JSON array, no other text:
[
  {"sha":"abc1234","category":"FEATURE","confidence":"high","reason":"adds OAuth2 login option"},
  {"sha":"def5678","category":"CHORE","confidence":"high","reason":"merge commit"}
]
""".trimIndent()

/**
 * Node 2 — Classify
 *
 * Sends the full commit list to Claude Haiku in a single batch call. Each commit
 * comes back with a category, a confidence level, and a short reason.
 *
 * Why the prompt is shaped this way:
 *   - CHORE has a closed definition, not "everything else", so uncertainty no
 *     longer drains into the one category that later gets dropped.
 *   - A priority order stops a real change collapsing into CHORE.
 *   - "Never CHORE if it could affect a user" flips the safety bias toward keeping.
 *   - The reason field is light "show your working", which improves accuracy and
 *     is auditable.
 *   - The confidence field lets later steps keep unsure labels instead of trusting
 *     every guess.
 *
 * Note on consistency: current Claude models no longer allow setting a custom
 * temperature, so we rely on the tight prompt and the confidence field rather than
 * temperature 0 to keep classification steady.
 *
 * Why Haiku: classification is simple pattern recognition. Sonnet adds little here.
 * Why one batch call: N calls for N commits would be slow and expensive on big repos.
 *
 * Returns: delta map containing "classifiedCommits" plus accumulated cost fields.
 */
class ClassifyNode(private val llm: AnthropicClientInterface) : NodeAction<ReleaseNotesState> {

    private val log = LoggerFactory.getLogger(javaClass)
    private val mapper = ObjectMapper().registerKotlinModule()

    override fun apply(state: ReleaseNotesState): Map<String, Any> {
        val commits = state.commits
        if (commits.isEmpty()) {
            log.warn("[ClassifyNode] No commits to classify")
            return mapOf("classifiedCommits" to emptyList<ClassifiedCommit>())
        }

        log.info("[ClassifyNode] Classifying {} commits with {}", commits.size, CLASSIFY_MODEL)

        val commitList = commits.joinToString("\n") { c ->
            "- ${c.sha.take(8)} ${c.message.lines().first()}"
        }
        val userPrompt = "Classify these commits:\n$commitList"

        val response = llm.generate(SYSTEM_PROMPT, userPrompt, CLASSIFY_MODEL)

        val classified = parseClassifications(response.text, commits)
        log.info(
            "[ClassifyNode] Classified: {} feature, {} bugfix, {} breaking, {} perf, {} docs, {} chore " +
                "({} low-confidence kept for safety)",
            classified.count { it.category == CommitCategory.FEATURE },
            classified.count { it.category == CommitCategory.BUGFIX },
            classified.count { it.category == CommitCategory.BREAKING },
            classified.count { it.category == CommitCategory.PERF },
            classified.count { it.category == CommitCategory.DOCS },
            classified.count { it.category == CommitCategory.CHORE },
            classified.count { it.confidence != Confidence.HIGH }
        )

        return mapOf(
            "classifiedCommits"  to classified,
            "totalInputTokens"   to state.totalInputTokens + response.inputTokens,
            "totalOutputTokens"  to state.totalOutputTokens + response.outputTokens,
            "totalCostUsd"       to state.totalCostUsd + response.costUsd,
            "totalLatencyMs"     to state.totalLatencyMs + response.latencyMs
        )
    }

    private fun parseClassifications(
        json: String,
        commits: List<CommitInfo>
    ): List<ClassifiedCommit> {
        // Build a sha8 → CommitInfo lookup for matching
        val bySha = commits.associateBy { it.sha.take(8) }

        return try {
            val raw = json.trim()
                .let { it.substring(it.indexOf('['), it.lastIndexOf(']') + 1) }
            val nodes = mapper.readTree(raw)

            val result = mutableListOf<ClassifiedCommit>()
            for (node in nodes) {
                val sha8    = node.get("sha")?.asText()?.take(8) ?: continue
                val catStr  = node.get("category")?.asText() ?: "CHORE"
                val commit  = bySha[sha8] ?: continue
                val category = runCatching { CommitCategory.valueOf(catStr.uppercase()) }
                    .getOrDefault(CommitCategory.CHORE)
                val confidence = parseConfidence(node.get("confidence")?.asText())
                val reason = node.get("reason")?.asText()?.take(80) ?: ""
                result += ClassifiedCommit(commit, category, confidence, reason)
            }

            // Any commits the model did not return are genuinely unknown. Default them
            // to CHORE but with LOW confidence, so the pipeline keeps them rather than
            // silently dropping a commit the model simply forgot to mention.
            val covered = result.map { it.commit.sha.take(8) }.toSet()
            commits
                .filter { it.sha.take(8) !in covered }
                .forEach { result += ClassifiedCommit(it, CommitCategory.CHORE, Confidence.LOW, "not returned by classifier") }

            result
        } catch (e: Exception) {
            // If the whole response is unparseable, keep every commit (LOW confidence
            // CHORE). Better to draft from noise than to lose a real change.
            log.warn("[ClassifyNode] Failed to parse classifications, keeping all as LOW-confidence CHORE: {}", e.message)
            commits.map { ClassifiedCommit(it, CommitCategory.CHORE, Confidence.LOW, "classifier output unparseable") }
        }
    }

    private fun parseConfidence(raw: String?): Confidence =
        when (raw?.trim()?.uppercase()) {
            "HIGH" -> Confidence.HIGH
            "LOW"  -> Confidence.LOW
            else   -> Confidence.MEDIUM  // missing or unrecognised → treat as not fully sure
        }
}
