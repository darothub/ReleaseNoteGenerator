package com.darothub.releasenotegenerator.anthropic

import com.darothub.releasenotegenerator.model.LlmResponse

interface AnthropicClientInterface {
    fun generate(systemPrompt: String, userPrompt: String, model: String): LlmResponse
}
