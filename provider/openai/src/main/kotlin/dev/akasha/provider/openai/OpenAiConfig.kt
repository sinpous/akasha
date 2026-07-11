package dev.akasha.provider.openai

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Connection and model settings for one OpenAI-compatible endpoint. */
data class OpenAiConfig(
    val id: String,
    val baseUrl: String,
    val apiKey: String,
    val chatModel: String? = null,
    val asrModel: String? = null,
    val ttsModel: String? = null,
    val ttsVoice: String? = null,
    val realtimeWsUrl: String? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
    val certificatePins: Set<String> = emptySet(),
    val timeoutMs: Long = 30_000,
) {
    init {
        require(id.isNotBlank())
        require(apiKey.isNotBlank())
        require(timeoutMs > 0)
        baseUrl.toHttpUrl()
        require(extraHeaders.keys.none { it.equals("Authorization", ignoreCase = true) }) {
            "Authorization must be configured through apiKey"
        }
        require(certificatePins.all { it.startsWith("sha256/") }) { "Certificate pins must use sha256/" }
    }

    /** Resolves an API-relative path without duplicating `/v1`. */
    fun endpoint(relativePath: String): HttpUrl {
        val root = baseUrl.toHttpUrl()
        val normalizedBase = root.encodedPath.trimEnd('/')
        val normalizedRelative = relativePath.trimStart('/')
        val path = if (normalizedBase.endsWith("/v1") && normalizedRelative.startsWith("v1/")) {
            normalizedRelative.removePrefix("v1/")
        } else {
            normalizedRelative
        }
        return root.newBuilder().addPathSegments(path).build()
    }
}
