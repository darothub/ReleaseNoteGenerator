package com.darothub.releasenotegenerator.controller

import com.darothub.releasenotegenerator.model.GenerateRequest
import com.darothub.releasenotegenerator.model.GenerateResponse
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
    private val service: NaiveReleaseNotesService
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostMapping("/generate")
    fun generate(@Valid @RequestBody request: GenerateRequest): ResponseEntity<GenerateResponse> {
        log.info("POST /generate repo={} from={} to={}", request.repo, request.fromRef, request.toRef)
        val response = service.generate(request.repo, request.fromRef, request.toRef)
        return ResponseEntity.ok(response)
    }
}
