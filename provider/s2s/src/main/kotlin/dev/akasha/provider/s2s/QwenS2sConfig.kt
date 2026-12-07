package dev.akasha.provider.s2s

import java.net.URI

/**
 * Transport config for Qwen-LiveTranslate-Realtime (development plan 11.4).
 * [wsUrl] must be wss:// unless its host is explicitly cleartext-allowed
 * (loopback test gateways).
 */
data class QwenS2sConfig(
    val id: String,
    val wsUrl: String,
    val apiKey: String,
    val model: String = MODEL_38,
    val family: ProtocolFamily = ProtocolFamily.V3_8,
    val timeoutMs: Long = 30_000,
    val allowedCleartextHosts: Set<String> = emptySet(),
) {
    enum class ProtocolFamily { V3_5, V3_8 }

    init {
        require(apiKey.isNotBlank()) { "apiKey must not be blank" }
        val uri = runCatching { URI(wsUrl) }.getOrNull()
            ?: throw IllegalArgumentException("wsUrl is malformed")
        val cleartextAllowed = uri.host in allowedCleartextHosts
        require(uri.scheme == "wss" || (uri.scheme == "ws" && cleartextAllowed)) {
            "wsUrl must be wss:// (ws:// only for allowed cleartext hosts)"
        }
        require(timeoutMs > 0) { "timeoutMs must be positive" }
    }

    companion object {
        const val MODEL_38 = "qwen3.8-livetranslate-flash-realtime"
        const val MODEL_35 = "qwen3.5-livetranslate-flash-realtime"
        const val BEIJING_URL = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime"
    }
}
