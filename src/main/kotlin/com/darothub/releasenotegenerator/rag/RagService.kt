package com.darothub.releasenotegenerator.rag

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Orchestrates the RAG (Retrieval-Augmented Generation) pipeline.
 *
 * Two operations:
 *
 * 1. store(repo, fromRef, toRef, releaseNotes)
 *    Embed the release notes and save to pgvector.
 *    Called after every successful generation so the store grows over time.
 *
 * 2. retrieveSimilar(queryText, k)
 *    Embed the query, find the k most similar stored examples.
 *    Called before generation to find style examples for the prompt.
 *
 * What makes a good query text for retrieval?
 *   We embed the COMMIT LIST (the input), not the release notes (the output).
 *   This way we find past releases that had SIMILAR CHANGES, not just
 *   similar-sounding output text. The retrieved examples then teach the
 *   model how to write about that kind of change.
 */
@Service
class RagService(
    private val embeddingClient: EmbeddingClient,
    private val store: ExampleStore
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun store(repo: String, fromRef: String, toRef: String, releaseNotes: String) {
        if (store.existsFor(repo, fromRef, toRef)) {
            log.debug("Example already stored for {} {}→{} — skipping", repo, fromRef, toRef)
            return
        }
        val embedding = embeddingClient.embed(releaseNotes)
        store.save(ReleaseNotesExample(repo, fromRef, toRef, releaseNotes), embedding)
        log.info("Stored RAG example for {} {}→{} (total: {})", repo, fromRef, toRef, store.count())
    }

    fun retrieveSimilar(queryText: String, k: Int = 3): List<ReleaseNotesExample> {
        val total = store.count()
        if (total == 0) {
            log.debug("RAG store is empty — skipping retrieval")
            return emptyList()
        }
        val embedding = embeddingClient.embed(queryText)
        val results   = store.findSimilar(embedding, k)
        log.info("RAG retrieved {} examples (store size: {})", results.size, total)
        results.forEach { ex ->
            log.debug("  similarity={} repo={} {}→{}",
                String.format("%.3f", ex.similarity), ex.repo, ex.fromRef, ex.toRef)
        }
        return results
    }

    fun storeCount(): Int = store.count()
}
