package dev.akasha.feature.pairing

import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * QR/paste payload for local device pairing (development plan 11.2). Carries
 * the LAN/Tailscale endpoint plus a pre-shared key; valid only inside the
 * user's own network. Never logged (SafeLog redacts `psk`-like fields, and
 * [toString] is overridden to keep it out of accidental output).
 */
@Serializable
data class PairingToken(
    val v: Int = VERSION,
    val host: String,
    val port: Int,
    val psk: String,
    val targetLanguage: String,
    val deviceId: String,
    /** Language the host speaks; the joiner translates into this. */
    val sourceLanguage: String = "zh",
) {
    override fun toString(): String = "PairingToken(host=$host, port=$port, lang=$targetLanguage)"

    companion object {
        const val VERSION = 1
        const val URI_PREFIX = "akasha://pair"

        private val json = Json { ignoreUnknownKeys = true }

        fun newPsk(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        fun encode(token: PairingToken): String {
            val payload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(json.encodeToString(serializer(), token).encodeToByteArray())
            return "$URI_PREFIX?token=$payload"
        }

        /** Returns null for malformed or version-mismatched URIs. */
        fun decode(uri: String): PairingToken? {
            val payload = uri.trim()
                .removePrefix("$URI_PREFIX?token=")
                .takeIf { it.isNotBlank() && it != uri.trim() } ?: return fallbackBare(uri)
            return runCatching {
                val text = Base64.getUrlDecoder().decode(payload).decodeToString()
                json.decodeFromString(serializer(), text)
            }.getOrNull()?.takeIf { it.v == VERSION && it.isValid() }
        }

        /** Accept a bare base64 token pasted without the URI scheme. */
        private fun fallbackBare(uri: String): PairingToken? = runCatching {
            val text = Base64.getUrlDecoder().decode(uri.trim()).decodeToString()
            json.decodeFromString(serializer(), text)
        }.getOrNull()?.takeIf { it.v == VERSION && it.isValid() }

        fun PairingToken.isValid(): Boolean =
            host.isNotBlank() && port in 1..65_535 && psk.isNotBlank() &&
                targetLanguage.isNotBlank() && deviceId.isNotBlank()
    }
}
