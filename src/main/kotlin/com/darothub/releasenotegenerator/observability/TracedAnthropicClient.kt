package com.darothub.releasenotegenerator.observability

import com.darothub.releasenotegenerator.anthropic.AnthropicClientImpl
import com.darothub.releasenotegenerator.anthropic.AnthropicClientInterface
import com.darothub.releasenotegenerator.model.LlmResponse
import net.logstash.logback.argument.StructuredArguments.kv
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/**
 * Decorator around AnthropicClientImpl that adds:
 *  1. Structured JSON logging for every LLM call (trace_id, span_id, model,
 *     tokens, cost, latency, truncated prompt + response).
 *  2. Fire-and-forget trace to Langfuse via LangfuseClient.
 *
 * Marked @Primary so Spring injects THIS bean wherever AnthropicClientInterface
 * is needed (e.g. NaiveReleaseNotesService). The concrete AnthropicClientImpl
 * is injected directly here to avoid a circular dependency.
 *
 * Trace ID is read from SLF4J MDC (set by ReleaseNotesController per request).
 * If none is present (e.g. eval runner), a new one is auto-generated.
 */
@Primary
@Component
class TracedAnthropicClient(
    private val delegate: AnthropicClientImpl,   // concrete type — avoids circular dep
    private val langfuse: LangfuseClient
) : AnthropicClientInterface {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse {
        val traceId = TraceContext.get() ?: UUID.randomUUID().toString().also {
            log.debug("No traceId in MDC — generating ephemeral traceId={}", it)
        }
        val spanId    = UUID.randomUUID().toString()
        val startTime = Instant.now()

        return try {
            val response  = delegate.generate(systemPrompt, userPrompt, model)
            val endTime   = Instant.now()

            // 1. Structured log — logstash encoder will emit these as JSON fields
            log.info(
                "llm-call",
                kv("trace_id",     traceId),
                kv("span_id",      spanId),
                kv("model",        model),
                kv("input_tokens", response.inputTokens),
                kv("output_tokens",response.outputTokens),
                kv("cost_usd",     response.costUsd),
                kv("latency_ms",   response.latencyMs),
                kv("status",       "ok")
            )

            // 2. Fire-and-forget to Langfuse
            langfuse.sendGeneration(
                traceId     = traceId,
                spanId      = spanId,
                name        = "llm-generate",
                model       = model,
                systemPrompt = systemPrompt,
                userPrompt  = userPrompt,
                output      = response.text,
                inputTokens = response.inputTokens,
                outputTokens= response.outputTokens,
                costUsd     = response.costUsd,
                startTime   = startTime,
                endTime     = endTime
            )

            response
        } catch (e: Exception) {
            val endTime = Instant.now()

            log.error(
                "llm-call-error",
                kv("trace_id",   traceId),
                kv("span_id",    spanId),
                kv("model",      model),
                kv("latency_ms", endTime.toEpochMilli() - startTime.toEpochMilli()),
                kv("status",     "error"),
                kv("error",      e.message ?: "unknown")
            )
            throw e
        }
    }
}
