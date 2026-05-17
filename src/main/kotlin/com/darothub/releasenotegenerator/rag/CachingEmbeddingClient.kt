package com.darothub.releasenotegenerator.rag

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.util.Collections

/**
 * Phase 6 — Optimization 2: Embedding cache.
 *
 * Wraps VoyageAiEmbeddingClient with an in-memory LRU cache.
 *
 * Why this matters:
 *   The RAG seeder embeds the same 5 release notes on every restart.
 *   The DraftNode embeds the same commit list if the same repo+range is
 *   requested more than once (common in CI pipelines).
 *   Each Voyage AI call is ~100–300ms.  Cache hits are <1ms.
 *
 * Key:    SHA-256 of the input text (collision-free, bounded length)
 * Size:   500 entries max, then evicts least-recently-used
 * Scope:  JVM lifetime (no persistence — fine for an in-process cache)
 *
 * @Primary ensures Spring injects this wherever EmbeddingClient is needed,
 * transparently wrapping the real Voyage AI client underneath.
 */
@Primary
@Component
class CachingEmbeddingClient(
    private val delegate: VoyageAiEmbeddingClient
) : EmbeddingClient {

    private val log = LoggerFactory.getLogger(javaClass)

    private val cache: MutableMap<String, FloatArray> = Collections.synchronizedMap(
        object : LinkedHashMap<String, FloatArray>(512, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, FloatArray>) = size > MAX_SIZE
        }
    )

    override fun embed(text: String): FloatArray {
        val key = sha256(text)
        val cached = cache[key]
        if (cached != null) {
            log.debug("Embedding cache HIT  (size={})", cache.size)
            return cached
        }
        log.info("Embedding cache MISS — calling Voyage AI ({} chars)", text.length)
        val start  = System.currentTimeMillis()
        val result = delegate.embed(text)
        log.info("Embedding fetched in {}ms — caching (size={})",
            System.currentTimeMillis() - start, cache.size + 1)
        cache[key] = result
        return result
    }

    fun cacheSize(): Int = cache.size

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MAX_SIZE = 500
    }
}
