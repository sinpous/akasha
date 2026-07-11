package dev.akasha.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ProviderKind {
    CHAT,
    ASR,
    TTS,
}

@Serializable
data class ProviderProfile(
    val uuid: String,
    val displayName: String,
    val baseUrl: String,
    val apiKeyRef: String,
    val kind: ProviderKind,
    val chatModel: String? = null,
    val asrModel: String? = null,
    val ttsModel: String? = null,
    val ttsVoice: String? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
    val timeoutMs: Long = 30_000,
    val enabled: Boolean = true,
    val kinds: Set<ProviderKind> = setOf(kind),
)

@Serializable
data class RoutingPolicy(
    val chatPrimary: String,
    val chatFallback: List<String>,
    val asrPrimary: String,
    val asrFallbackToLocal: Boolean = true,
    val ttsPrimary: String,
    val ttsFallbackToSystem: Boolean = true,
    val offlineOnly: Boolean = false,
)

/** A provider-neutral failure safe to expose outside transport modules. */
data class ProviderError(
    val code: Code,
    override val message: String,
    val retryable: Boolean,
) : RuntimeException(message) {
    enum class Code {
        UNAUTHORIZED,
        NOT_FOUND,
        RATE_LIMITED,
        TIMEOUT,
        NETWORK,
        INVALID_RESPONSE,
        CLOSED,
        INJECTED,
        UNKNOWN,
    }
}

/** A provider-neutral ASR failure. */
data class AsrError(
    val code: ProviderError.Code,
    override val message: String,
) : RuntimeException(message)
