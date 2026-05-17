package com.darothub.releasenotegenerator.rag

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

/**
 * Calls OpenAI's /v1/embeddings endpoint to produce a 1536-dim vector.
 *
 * Model: text-embedding-3-small
 *   - Fast, cheap, high quality for semantic similarity tasks
 *   - Same model used by most production RAG systems
 *
 * We truncate text to 8000 chars before embedding — the model has an 8191
 * token limit and release notes rarely exceed that, but it's a safe guard.
 */
@Component
@ConditionalOnProperty("openai.embeddings.enabled", havingValue = "true", matchIfMissing = false)
class OpenAiEmbeddingClient(
    @Value("\${openai.api-key}") private val apiKey: String
) : EmbeddingClient {

    private val log = LoggerFactory.getLogger(javaClass)

    private val client: RestClient = RestClient.builder()
        .baseUrl("https://api.openai.com")
        .defaultHeader("Authorization", "Bearer $apiKey")
        .defaultHeader("Content-Type", "application/json")
        .build()

    override fun embed(text: String): FloatArray {
        val truncated = text.take(8000)
        log.debug("Embedding {} chars", truncated.length)

        val response = client.post()
            .uri("/v1/embeddings")
            .body(mapOf("model" to "text-embedding-3-small", "input" to truncated))
            .retrieve()
            .body(EmbeddingResponse::class.java)
            ?: error("OpenAI embeddings returned null response")

        return response.data.first().embedding.toFloatArray()
    }

    // ── Response DTOs ─────────────────────────────────────────────────────────

    data class EmbeddingResponse(val data: List<EmbeddingData>)
    data class EmbeddingData(val embedding: List<Float>)
}
