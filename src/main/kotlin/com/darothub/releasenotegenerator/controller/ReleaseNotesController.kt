package com.darothub.releasenotegenerator.controller

import com.darothub.releasenotegenerator.model.GenerateRequest
import com.darothub.releasenotegenerator.model.GenerateResponse
import com.darothub.releasenotegenerator.observability.LangfuseClient
import com.darothub.releasenotegenerator.observability.TraceContext
import com.darothub.releasenotegenerator.service.NaiveReleaseNotesService
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1")
class ReleaseNotesController(
    private val service: NaiveReleaseNotesService,
    private val langfuse: LangfuseClient
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostMapping("/generate")
    fun generate(@Valid @RequestBody request: GenerateRequest): ResponseEntity<GenerateResponse> {
        val traceId = TraceContext.newTraceId()
        TraceContext.set(traceId, request.repo)

        // Create the top-level trace in Langfuse (the generation-create will link to it)
        langfuse.sendTrace(
            traceId  = traceId,
            name     = "generate-release-notes",
            metadata = mapOf(
                "repo"    to request.repo,
                "fromRef" to request.fromRef,
                "toRef"   to request.toRef
            )
        )

        try {
            log.info(
                "POST /generate repo={} from={} to={} trace_id={}",
                request.repo, request.fromRef, request.toRef, traceId
            )
            val response = service.generate(request.repo, request.fromRef, request.toRef)
            return ResponseEntity.ok(response)
        } finally {
            TraceContext.clear()
        }
    }
}
