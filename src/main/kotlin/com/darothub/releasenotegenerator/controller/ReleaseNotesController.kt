package com.darothub.releasenotegenerator.controller

import com.darothub.releasenotegenerator.model.GenerateRequest
import com.darothub.releasenotegenerator.model.GenerateResponse
import com.darothub.releasenotegenerator.observability.LangfuseClient
import com.darothub.releasenotegenerator.observability.TraceContext
import com.darothub.releasenotegenerator.service.AgentReleaseNotesService
import com.darothub.releasenotegenerator.service.NaiveReleaseNotesService
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1")
class ReleaseNotesController(
    private val naiveService: NaiveReleaseNotesService,
    private val agentService: AgentReleaseNotesService,
    private val langfuse: LangfuseClient
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * @param mode "naive" (default) or "agent"
     *   - naive: single prompt, Phase 1 baseline
     *   - agent: 5-node LangGraph4j pipeline (Phase 4)
     */
    @PostMapping("/generate")
    fun generate(
        @Valid @RequestBody request: GenerateRequest,
        @RequestParam(defaultValue = "naive") mode: String
    ): ResponseEntity<GenerateResponse> {
        val traceId = TraceContext.newTraceId()
        TraceContext.set(traceId, request.repo)

        langfuse.sendTrace(
            traceId  = traceId,
            name     = "generate-release-notes",
            metadata = mapOf(
                "repo"    to request.repo,
                "fromRef" to request.fromRef,
                "toRef"   to request.toRef,
                "mode"    to mode
            )
        )

        try {
            log.info(
                "POST /generate repo={} from={} to={} mode={} trace_id={}",
                request.repo, request.fromRef, request.toRef, mode, traceId
            )
            val response = when (mode) {
                "agent" -> agentService.generate(request.repo, request.fromRef, request.toRef)
                else    -> naiveService.generate(request.repo, request.fromRef, request.toRef)
            }
            return ResponseEntity.ok(response)
        } finally {
            TraceContext.clear()
        }
    }
}
