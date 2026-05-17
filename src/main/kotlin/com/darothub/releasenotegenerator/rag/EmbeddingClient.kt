package com.darothub.releasenotegenerator.rag

/**
 * Converts text into a dense vector (embedding).
 *
 * Embeddings are the foundation of RAG — they turn text into numbers so we
 * can measure similarity between two pieces of text mathematically.
 * "How similar is this new set of commits to past release X?" becomes
 * a cosine distance calculation between two dense vectors.
 *
 * Default implementation: VoyageAiEmbeddingClient (voyage-3, 1024 dimensions)
 *   - Free tier: 200M tokens/month
 *   - Anthropic's recommended embedding provider
 *   - MTEB top performer for semantic similarity
 *
 * Fallback: OpenAiEmbeddingClient (text-embedding-3-small, 1536 dims)
 *   - Enable with: openai.embeddings.enabled=true
 *   - Requires paid OpenAI account
 */
interface EmbeddingClient {
    // Returns a dense float vector for the given text.
    // Dimension depends on the active implementation (1024 for Voyage AI voyage-3).
    fun embed(text: String): FloatArray
}
