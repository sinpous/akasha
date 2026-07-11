package dev.akasha.core.model

import kotlinx.serialization.Serializable

/** A chat message independent of any provider wire format. */
@Serializable
data class ChatMessage(
    val role: ChatRole,
    val content: String,
)

@Serializable
enum class ChatRole {
    SYSTEM,
    USER,
    ASSISTANT,
}

/** A voice exposed by a [dev.akasha.provider.api.TtsProvider]. */
@Serializable
data class VoiceSpec(
    val id: String,
    val displayName: String,
    val language: String,
    val speed: Float = 1.0f,
)

/** A single recognized utterance and its downstream results. */
@Serializable
data class Utterance(
    val id: String,
    val sourceText: String,
    val translatedText: String? = null,
    val explanation: String? = null,
    val startMs: Long,
    val endMs: Long,
    val speakerLabel: String? = null,
) {
    init {
        require(endMs >= startMs) { "endMs must not precede startMs" }
    }
}
