package com.darothub.releasenotegenerator.observability

import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Sends LLM traces to Langfuse via its REST ingestion API.
 *
 * Design: fire-and-forget with a bounded in-memory queue.
 * - The main request thread enqueues events and returns immediately.
 * - A single background thread drains the queue and POSTs to Langfuse.
 * - If the queue is full (Langfuse is down / slow), events are DROPPED
 *   and a warning is logged — the main flow is never blocked.
 *
 * Langfuse v2 ingestion API:
 *   POST /api/public/ingestion
 *   Authorization: Basic base64(publicKey:secretKey)
 *   Body: { "batch": [ { "id", "type", "timestamp", "body" }, ... ] }
 */
@Component
class LangfuseClient(
    @Value("\${langfuse.base-url}") private val baseUrl: String,
    @Value("\${langfuse.public-key}") private val publicKey: String,
    @Value("\${langfuse.secret-key}") private val secretKey: String,
    @Value("\${langfuse.enabled:true}") private val enabled: Boolean
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Bounded queue: up to 500 batches waiting to be sent.
    // Each batch is a list of raw event maps that go straight into the "batch" array.
    private val queue = LinkedBlockingQueue<List<Map<String, Any?>>>(500)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "langfuse-sender").apply { isDaemon = true }
    }

    private val restClient: RestClient by lazy {
        val credentials = Base64.getEncoder()
            .encodeToString("$publicKey:$secretKey".toByteArray())
        RestClient.builder()
            .baseUrl(baseUrl)
            .defaultHeader("Authorization", "Basic $credentials")
            .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
            .build()
    }

    @PostConstruct
    fun start() {
        if (!enabled) {
            log.info("Langfuse tracing disabled (langfuse.enabled=false)")
            return
        }
        log.info("Langfuse tracing enabled → {}", baseUrl)
        executor.submit(::drain)
    }

    @PreDestroy
    fun stop() {
        executor.shutdownNow()
        executor.awaitTermination(3, TimeUnit.SECONDS)
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Record a top-level trace (one per /generate request).
     * Must be called before sendGeneration for the same traceId.
     */
    fun sendTrace(
        traceId: String,
        name: String,
        metadata: Map<String, Any?> = emptyMap()
    ) {
        enqueue(listOf(traceEvent(traceId, name, metadata)))
    }

    /**
     * Record a single LLM generation (input, output, tokens, cost, latency).
     * Bundles a trace-create + generation-create in one batch so Langfuse
     * always has the parent trace even if sendTrace() wasn't called first.
     */
    fun sendGeneration(
        traceId: String,
        spanId: String = UUID.randomUUID().toString(),
        name: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        output: String,
        inputTokens: Long,
        outputTokens: Long,
        costUsd: Double,
        startTime: Instant,
        endTime: Instant,
        metadata: Map<String, Any?> = emptyMap()
    ) {
        val events = listOf(
            generationEvent(
                traceId, spanId, name, model,
                systemPrompt, userPrompt, output,
                inputTokens, outputTokens, costUsd,
                startTime, endTime, metadata
            )
        )
        enqueue(events)
    }

    // ── Event builders ────────────────────────────────────────────────────────

    private fun traceEvent(
        traceId: String,
        name: String,
        metadata: Map<String, Any?>
    ): Map<String, Any?> = mapOf(
        "id"        to UUID.randomUUID().toString(),
        "type"      to "trace-create",
        "timestamp" to Instant.now().toString(),
        "body"      to mapOf(
            "id"       to traceId,
            "name"     to name,
            "metadata" to metadata
        )
    )

    private fun generationEvent(
        traceId: String,
        spanId: String,
        name: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        output: String,
        inputTokens: Long,
        outputTokens: Long,
        costUsd: Double,
        startTime: Instant,
        endTime: Instant,
        metadata: Map<String, Any?>
    ): Map<String, Any?> = mapOf(
        "id"        to UUID.randomUUID().toString(),
        "type"      to "generation-create",
        "timestamp" to Instant.now().toString(),
        "body"      to mapOf(
            "id"         to spanId,
            "traceId"    to traceId,
            "name"       to name,
            "model"      to model,
            "startTime"  to startTime.toString(),
            "endTime"    to endTime.toString(),
            "input"      to mapOf(
                "system" to systemPrompt.take(10_000),
                "user"   to userPrompt.take(10_000)
            ),
            "output"     to output.take(10_000),
            "usage"      to mapOf(
                "input"  to inputTokens,
                "output" to outputTokens
            ),
            "metadata"   to (metadata + mapOf("cost_usd" to costUsd))
        )
    )

    // ── Queue / send ──────────────────────────────────────────────────────────

    private fun enqueue(events: List<Map<String, Any?>>) {
        if (!enabled) return
        if (!queue.offer(events)) {
            log.warn("Langfuse queue full — dropping {} event(s)", events.size)
        }
    }

    private fun drain() {
        log.debug("Langfuse sender thread started")
        while (!Thread.currentThread().isInterrupted) {
            try {
                val batch = queue.poll(5, TimeUnit.SECONDS) ?: continue
                send(batch)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (e: Exception) {
                log.warn("Langfuse send failed: {}", e.message)
            }
        }
        log.debug("Langfuse sender thread stopped")
    }

    private fun send(events: List<Map<String, Any?>>) {
        restClient.post()
            .uri("/api/public/ingestion")
            .body(mapOf("batch" to events))
            .retrieve()
            .toBodilessEntity()
    }
}
