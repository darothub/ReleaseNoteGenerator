package com.darothub.releasenotegenerator.rag

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

/**
 * Calls Voyage AI's /v1/embeddings endpoint to produce a 1024-dim vector.
 *
 * Model: voyage-3
 *   - 1024 dimensions, MTEB state-of-the-art for semantic similarity
 *   - Free tier: 200M tokens/month (easily enough for this project)
 *   - Anthropic's recommended embedding provider
 *
 * Why Voyage AI instead of OpenAI?
 *   OpenAI requires a paid account (minimum $5 credit).  Voyage AI's free tier
 *   is generous enough for a portfolio project and the models are on-par or
 *   better for code / release-note similarity tasks.
 *
 * API reference: https://docs.voyageai.com/reference/embeddings-api
 */
@Primary
@Component
class VoyageAiEmbeddingClient(
    @Value("\${voyage.api-key}") private val apiKey: String
) : EmbeddingClient {

    private val log = LoggerFactory.getLogger(javaClass)

    private val client: RestClient = RestClient.builder()
        .baseUrl("https://api.voyageai.com")
        .defaultHeader("Authorization", "Bearer $apiKey")
        .defaultHeader("Content-Type", "application/json")
        .build()

    override fun embed(text: String): FloatArray {
        // Voyage AI's context window is 32K tokens; 8000 chars is a safe truncation
        val truncated = text.take(8000)
        log.debug("Embedding {} chars via Voyage AI", truncated.length)

        val response = client.post()
            .uri("/v1/embeddings")
            .body(mapOf("model" to "voyage-3", "input" to listOf(truncated)))
            .retrieve()
            .body(EmbeddingResponse::class.java)
            ?: error("Voyage AI embeddings returned null response")

        return response.data.first().embedding.toFloatArray()
    }

    // ── Response DTOs ─────────────────────────────────────────────────────────

    data class EmbeddingResponse(val data: List<EmbeddingData>)
    data class EmbeddingData(val embedding: List<Float>)
}
