package com.darothub.releasenotegenerator.rag

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.DependsOn
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional

data class ReleaseNotesExample(
    val repo: String,
    val fromRef: String,
    val toRef: String,
    val releaseNotes: String,
    val similarity: Double = 0.0   // populated on retrieval, 0 on insert
)

/**
 * Stores and retrieves release note examples using pgvector.
 *
 * Key SQL: the <=> operator is pgvector's cosine distance.
 *   1 - (embedding <=> query_vec)  →  cosine SIMILARITY  (higher = more similar)
 *
 * We use JdbcTemplate directly (not Spring Data JPA) because pgvector's
 * vector type needs special casting that JPA doesn't handle out of the box.
 */
@Repository
@DependsOn("flyway")  // ensure migration runs before any SQL touches this table
class ExampleStore(private val jdbc: JdbcTemplate) {

    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun save(example: ReleaseNotesExample, embedding: FloatArray) {
        val vectorLiteral = embedding.joinToString(",", "[", "]")
        jdbc.update(
            """
            INSERT INTO release_notes_examples (repo, from_ref, to_ref, release_notes, embedding)
            VALUES (?, ?, ?, ?, ?::vector)
            ON CONFLICT DO NOTHING
            """.trimIndent(),
            example.repo, example.fromRef, example.toRef,
            example.releaseNotes, vectorLiteral
        )
        log.debug("Stored example for {} {}→{}", example.repo, example.fromRef, example.toRef)
    }

    /**
     * Find the k most similar past release notes to the query embedding.
     * Returns examples ordered by cosine similarity descending (most similar first).
     */
    fun findSimilar(queryEmbedding: FloatArray, k: Int = 3): List<ReleaseNotesExample> {
        val vectorLiteral = queryEmbedding.joinToString(",", "[", "]")
        return jdbc.query(
            """
            SELECT repo, from_ref, to_ref, release_notes,
                   1 - (embedding <=> ?::vector) AS similarity
            FROM release_notes_examples
            ORDER BY embedding <=> ?::vector
            LIMIT ?
            """.trimIndent(),
            { rs, _ ->
                ReleaseNotesExample(
                    repo         = rs.getString("repo"),
                    fromRef      = rs.getString("from_ref"),
                    toRef        = rs.getString("to_ref"),
                    releaseNotes = rs.getString("release_notes"),
                    similarity   = rs.getDouble("similarity")
                )
            },
            vectorLiteral, vectorLiteral, k
        )
    }

    fun count(): Int =
        jdbc.queryForObject("SELECT COUNT(*) FROM release_notes_examples", Int::class.java) ?: 0

    fun existsFor(repo: String, fromRef: String, toRef: String): Boolean =
        (jdbc.queryForObject(
            "SELECT COUNT(*) FROM release_notes_examples WHERE repo=? AND from_ref=? AND to_ref=?",
            Int::class.java, repo, fromRef, toRef
        ) ?: 0) > 0
}
