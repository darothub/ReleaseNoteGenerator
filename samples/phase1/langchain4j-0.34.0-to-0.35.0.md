---
repo: langchain4j/langchain4j
fromRef: 0.34.0
toRef: 0.35.0
commitsAnalyzed: 113
model: claude-sonnet-4-5
inputTokens: 2627
outputTokens: 716
costUsd: 0.0186
latencyMs: 16562
---

## What's New

### Features

- Add support for `Flux<String>` in AI service interfaces for reactive streaming responses, in addition to existing `TokenStream` support
- Add metadata filtering capabilities for Qdrant vector store
- Add function calling support to Amazon Bedrock integration
- Add scoring functionality with ONNX models
- Add Google AI Gemini embedding model support and token counting capabilities
- Add new `ScoringModel` for Google Cloud Vertex AI Ranking API
- Add integration with Voyage AI
- Add integration with Alibaba Cloud TableStore for embedding store and chat memory store
- Add support for GitHub Models using the Azure AI Inference API
- Add `maxCompletionTokens` parameter for OpenAI models
- Add support for Enum structured outputs in Google AI Gemini
- Add auto truncation and output dimensionality parameters for Google Cloud Vertex AI embedding models
- Add Qwen2.5 open-source series models support
- Add capability to set custom headers in Azure OpenAI model builders
- Add `apiCallTimeout` parameter for Bedrock models
- Allow users to modify text key in document processing
- Add `HtmlTextExtractor` constructor that only takes CSS selector parameter

### Bug Fixes

- Fix error handling on Azure streaming responses when content filter is applied
- Fix Google AI Gemini mapping for tools with parameters containing nested object structures
- Fix Google AI Gemini mapping between function execution requests and responses
- Fix Ollama calling tools multiple times incorrectly
- Fix `ToolSpecifications` missing object properties when object appears more than once
- Fix handling of tool methods without parameters in `ToolSpecification`
- Fix Spring Boot AI Service ignoring method parameters without `@V` annotation
- Fix `Metadata` constructor creating redundant `Map` instances
- Return actual token usage from OpenAI API instead of computed values

### Breaking Changes

- Deprecated `Json` class from `langchain4j-core` module
- Deprecated `withApiKey()` static factory methods across multiple model providers
- Extract `HtmlTextExtractor` into its own separate module

### Other Changes

- Migrate multiple integrations from Gson to Jackson serialization:
  - Bedrock
  - Judge0
  - HuggingFace
  - Azure OpenAI
  - Ollama
  - Anthropic
  - Tavily
  - Cohere
  - OpenAI
  - Nomic
- Remove Lombok dependency from multiple modules (Ollama, MongoDB Atlas)
- Add `ChatModelListener` support for:
  - Vertex AI Gemini (streaming and non-streaming)
  - Ollama
  - Anthropic
  - AWS Bedrock
- Add streaming with tools support for Anthropic
- Update Jlama revision and add working Q type to builder
- Improve documentation for Google AI Gemini, Vertex AI Gemini, web search engines, observability, and AI Services
- Update various Azure dependencies (`azure-identity`, `azure-storage-common`, `azure-storage-blob`)
- Improve CI/CD pipeline to build downstream modules even when upstream tests fail