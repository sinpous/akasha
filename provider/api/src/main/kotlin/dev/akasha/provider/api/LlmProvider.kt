package dev.akasha.provider.api

import dev.akasha.core.model.ChatMessage
import dev.akasha.core.model.ProviderError
import kotlinx.coroutines.flow.Flow

interface LlmProvider {
    val id: String

    /** Streams chat-completion token deltas. */
    fun stream(request: LlmRequest): Flow<LlmDelta>
    suspend fun complete(request: LlmRequest): Result<String>
    suspend fun listModels(): Result<List<String>>
}

data class LlmRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Float = 0.2f,
    val maxTokens: Int? = null,
    val stream: Boolean = true,
    val responseFormat: String? = null,
)

sealed interface LlmDelta {
    data class Token(val text: String) : LlmDelta
    data object Done : LlmDelta
    data class Failed(val error: ProviderError) : LlmDelta
}
