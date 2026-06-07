package com.darothub.releasenotegenerator.anthropic

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.messages.MessageCreateParams
import com.darothub.releasenotegenerator.model.LlmResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import kotlin.system.measureTimeMillis

// Hardcoded price table (USD per token). Update when Anthropic changes pricing.
private val PRICE_PER_INPUT_TOKEN = mapOf(
    "claude-sonnet-4-5" to 3.0 / 1_000_000,
    "claude-haiku-4-5"  to 0.8 / 1_000_000
)
private val PRICE_PER_OUTPUT_TOKEN = mapOf(
    "claude-sonnet-4-5" to 15.0 / 1_000_000,
    "claude-haiku-4-5"  to 4.0  / 1_000_000
)

@Component
class AnthropicClientImpl(
    @Value("\${anthropic.api-key}") apiKey: String
) : AnthropicClientInterface {

    private val log = LoggerFactory.getLogger(javaClass)
    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .build()

    override fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse {
        log.info("Calling Anthropic model={}", model)

        // Note: we do NOT set temperature. Current Claude models (after Opus 4.6)
        // only accept the default temperature and reject any other value with a 400.
        // Consistency for classification comes from a tight prompt instead.
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(4096)
            .system(systemPrompt)
            .addUserMessage(userPrompt)
            .build()

        var message: com.anthropic.models.messages.Message? = null
        val latencyMs = measureTimeMillis {
            message = client.messages().create(params)
        }

        val msg = message!!
        val text = msg.content()
            .filter { it.isText() }
            .joinToString("") { it.asText().text() }

        val inputTokens = msg.usage().inputTokens()
        val outputTokens = msg.usage().outputTokens()
        val costUsd = inputTokens * (PRICE_PER_INPUT_TOKEN[model] ?: 0.0) +
                outputTokens * (PRICE_PER_OUTPUT_TOKEN[model] ?: 0.0)

        log.info("Anthropic response: inputTokens={} outputTokens={} costUsd={} latencyMs={}", inputTokens, outputTokens, costUsd, latencyMs)

        return LlmResponse(
            text = text,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            costUsd = costUsd,
            latencyMs = latencyMs
        )
    }
}
