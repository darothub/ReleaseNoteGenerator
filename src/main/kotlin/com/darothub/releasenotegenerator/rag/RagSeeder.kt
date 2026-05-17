package com.darothub.releasenotegenerator.rag

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.stereotype.Component

/**
 * Seeds the RAG vector store with the Phase 1 sample outputs on startup.
 *
 * Reads every .md file from samples/phase1/ and stores them as examples.
 * Skips files already in the store (idempotent).
 *
 * Disable with: rag.seeder.enabled=false
 */
@Component
class RagSeeder(
    private val ragService: RagService,
    @Value("\${rag.seeder.enabled:true}") private val enabled: Boolean
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Hardcoded metadata for our existing sample files
    private val samples = listOf(
        SeedEntry("pallets/flask",                "2.3.0",  "2.3.2",  "flask-2.3.0-to-2.3.2.md"),
        SeedEntry("JetBrains/kotlin",             "v1.9.0", "v1.9.10","kotlin-v1.9.0-to-v1.9.10.md"),
        SeedEntry("langchain4j/langchain4j",      "0.34.0", "0.35.0", "langchain4j-0.34.0-to-0.35.0.md"),
        SeedEntry("facebook/react",               "v18.2.0","v18.3.0","react-v18.2.0-to-v18.3.0.md"),
        SeedEntry("spring-projects/spring-boot",  "v3.1.0", "v3.1.1", "spring-boot-v3.1.0-to-v3.1.1.md")
    )

    @PostConstruct
    fun seed() {
        if (!enabled) {
            log.info("RAG seeder disabled")
            return
        }
        log.info("RAG store has {} examples — seeding Phase 1 samples", ragService.storeCount())

        val resolver = PathMatchingResourcePatternResolver()
        var seeded = 0

        samples.forEach { entry ->
            try {
                val resource = resolver.getResource("classpath:samples/phase1/${entry.filename}")
                if (!resource.exists()) {
                    // Try file system path (when running from project root)
                    val file = java.io.File("samples/phase1/${entry.filename}")
                    if (!file.exists()) {
                        log.warn("Sample file not found: {}", entry.filename)
                        return@forEach
                    }
                    ragService.store(entry.repo, entry.fromRef, entry.toRef, file.readText())
                } else {
                    ragService.store(entry.repo, entry.fromRef, entry.toRef,
                        resource.inputStream.bufferedReader().readText())
                }
                seeded++
            } catch (e: Exception) {
                log.warn("Failed to seed {}: {}", entry.filename, e.message)
            }
        }
        log.info("RAG seeder complete: {} examples stored ({} total)", seeded, ragService.storeCount())
    }

    private data class SeedEntry(
        val repo: String,
        val fromRef: String,
        val toRef: String,
        val filename: String
    )
}
