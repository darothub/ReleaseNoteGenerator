package com.darothub.releasenotegenerator.rag

/**
 * Converts text into a dense vector (embedding).
 *
 * Embeddings are the foundation of RAG — they turn text into numbers so we
 * can measure similarity between two pieces of text mathematically.
 * "How similar is this new set of commits to past release X?" becomes
 * a cosine distance calculation between two 1536-dimensional vectors.
 *
 * We use OpenAI's text-embedding-3-small:
 *   - 1536 dimensions
 *   - $0.02 per 1M tokens (essentially free at this scale)
 *   - Anthropic has no dedicated embeddings API
 */
interface EmbeddingClient {
    /** Returns a 1536-dimensional unit vector for the given text. */
    fun embed(text: String): FloatArray
}
