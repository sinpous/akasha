package dev.akasha.core.common

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Shared transport policy for local/private cleartext endpoints and realtime WebSockets. */
object NetworkEndpointPolicy {
    /** Returns the terminal API version segment for roots such as `/v1` or `/api/paas/v4/`. */
    fun apiVersionSegment(url: HttpUrl): String? =
        VERSIONED_API_ROOT.matchEntire(url.encodedPath)?.groupValues?.get(1)

    /** Returns whether [host] may use a cleartext transport without weakening public endpoints. */
    fun isCleartextHostAllowed(host: String, explicitlyAllowedHosts: Set<String> = emptySet()): Boolean {
        if (explicitlyAllowedHosts.any { it.equals(host, ignoreCase = true) }) return true
        if (host.equals("localhost", ignoreCase = true) || host == "::1") return true
        val parts = host.split('.')
        val octets = parts.mapNotNull(String::toIntOrNull)
        if (parts.size == 4 && octets.size == 4 && octets.all { it in 0..255 }) {
            return octets[0] == 10 ||
                octets[0] == 127 ||
                (octets[0] == 172 && octets[1] in 16..31) ||
                (octets[0] == 192 && octets[1] == 168)
        }
        val lowercase = host.lowercase()
        return ':' in lowercase &&
            (lowercase.startsWith("fc") || lowercase.startsWith("fd") ||
            lowercase.startsWith("fe8") || lowercase.startsWith("fe9") ||
            lowercase.startsWith("fea") || lowercase.startsWith("feb"))
    }

    /** Validates a user-supplied realtime URL without DNS lookup or implicit scheme changes. */
    fun isValidRealtimeWebSocketUrl(
        rawUrl: String,
        explicitlyAllowedCleartextHosts: Set<String> = emptySet(),
    ): Boolean {
        val value = rawUrl.trim()
        val secure = value.startsWith("wss://", ignoreCase = true)
        val cleartext = value.startsWith("ws://", ignoreCase = true)
        if (!secure && !cleartext) return false
        val separator = value.indexOf("://")
        val httpEquivalent = (if (secure) "https" else "http") + value.substring(separator)
        val url = httpEquivalent.toHttpUrlOrNull() ?: return false
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return false
        return secure || isCleartextHostAllowed(url.host, explicitlyAllowedCleartextHosts)
    }

    private val VERSIONED_API_ROOT = Regex("^.*/(v[1-9][0-9]*)/?$")
}
