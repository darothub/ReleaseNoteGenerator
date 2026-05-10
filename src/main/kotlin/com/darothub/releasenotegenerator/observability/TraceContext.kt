package com.darothub.releasenotegenerator.observability

import org.slf4j.MDC
import java.util.UUID

/**
 * Thread-local trace context using SLF4J MDC.
 *
 * One trace_id is generated per top-level /generate request.
 * Each LLM call within that request gets its own span_id.
 *
 * MDC (Mapped Diagnostic Context) is a standard logging mechanism —
 * values stored here are automatically included in every log line
 * on the same thread, which means zero-effort trace correlation in logs.
 */
object TraceContext {
    const val TRACE_ID = "trace_id"
    const val REPO_KEY = "repo"

    fun newTraceId(): String = UUID.randomUUID().toString()

    fun set(traceId: String, repo: String? = null) {
        MDC.put(TRACE_ID, traceId)
        if (repo != null) MDC.put(REPO_KEY, repo)
    }

    fun get(): String? = MDC.get(TRACE_ID)

    fun clear() {
        MDC.remove(TRACE_ID)
        MDC.remove(REPO_KEY)
    }
}
