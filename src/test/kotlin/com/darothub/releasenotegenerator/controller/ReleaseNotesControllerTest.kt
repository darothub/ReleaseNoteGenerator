package com.darothub.releasenotegenerator.controller

import com.darothub.releasenotegenerator.model.GenerateRequest
import com.darothub.releasenotegenerator.model.GenerateResponse
import com.darothub.releasenotegenerator.model.ResponseMetadata
import com.darothub.releasenotegenerator.observability.LangfuseClient
import com.darothub.releasenotegenerator.service.AgentReleaseNotesService
import com.darothub.releasenotegenerator.service.NaiveReleaseNotesService
import com.fasterxml.jackson.databind.ObjectMapper
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean

class ReleaseNotesControllerTest {

    private val naiveService = mockk<NaiveReleaseNotesService>()
    private val agentService = mockk<AgentReleaseNotesService>()
    private val langfuse     = mockk<LangfuseClient>()
    private lateinit var mockMvc: MockMvc
    private val objectMapper = ObjectMapper()

    @BeforeEach
    fun setup() {
        every { langfuse.sendTrace(any(), any(), any()) } just Runs
        every { langfuse.sendGeneration(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } just Runs

        val validator = LocalValidatorFactoryBean().also { it.afterPropertiesSet() }
        mockMvc = MockMvcBuilders
            .standaloneSetup(ReleaseNotesController(naiveService, agentService, langfuse))
            .setValidator(validator)
            .setControllerAdvice(GlobalExceptionHandler())
            .build()
    }

    private val sampleResponse = GenerateResponse(
        repo = "owner/repo",
        fromRef = "v1.0.0",
        toRef = "v1.1.0",
        releaseNotes = "## What's New\n\n### Features\n- Add great feature\n",
        metadata = ResponseMetadata(
            commitsAnalyzed = 3,
            model = "claude-sonnet-4-5",
            inputTokens = 1000,
            outputTokens = 200,
            costUsd = 0.006,
            latencyMs = 1500
        )
    )

    @Test
    fun `returns 200 with well-formed response for valid request`() {
        every { naiveService.generate("owner/repo", "v1.0.0", "v1.1.0") } returns sampleResponse

        mockMvc.post("/api/v1/generate") {
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(
                GenerateRequest(repo = "owner/repo", fromRef = "v1.0.0", toRef = "v1.1.0")
            )
        }.andExpect {
            status { isOk() }
            jsonPath("$.repo") { value("owner/repo") }
            jsonPath("$.fromRef") { value("v1.0.0") }
            jsonPath("$.toRef") { value("v1.1.0") }
            jsonPath("$.releaseNotes") { isNotEmpty() }
            jsonPath("$.metadata.commitsAnalyzed") { value(3) }
            jsonPath("$.metadata.model") { value("claude-sonnet-4-5") }
            jsonPath("$.metadata.inputTokens") { value(1000) }
            jsonPath("$.metadata.outputTokens") { value(200) }
            jsonPath("$.metadata.costUsd") { isNumber() }
            jsonPath("$.metadata.latencyMs") { isNumber() }
        }
    }

    @Test
    fun `returns 400 for blank repo`() {
        mockMvc.post("/api/v1/generate") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"repo":"","fromRef":"v1.0.0","toRef":"v1.1.0"}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.errors") { isArray() }
        }
    }

    @Test
    fun `returns 400 for malformed repo without slash`() {
        mockMvc.post("/api/v1/generate") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"repo":"just-repo-name","fromRef":"v1.0.0","toRef":"v1.1.0"}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.errors") { isArray() }
        }
    }

    @Test
    fun `returns 400 for blank fromRef`() {
        mockMvc.post("/api/v1/generate") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"repo":"owner/repo","fromRef":"","toRef":"v1.1.0"}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.errors") { isArray() }
        }
    }
}
