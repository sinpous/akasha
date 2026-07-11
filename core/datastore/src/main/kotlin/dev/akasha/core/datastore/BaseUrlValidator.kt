package dev.akasha.core.datastore

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Validates provider base URLs without DNS lookups or implicit path changes. */
object BaseUrlValidator {
    fun validate(rawUrl: String, allowedCleartextHosts: Set<String> = emptySet()): BaseUrlValidation {
        val url = rawUrl.toHttpUrlOrNull() ?: return BaseUrlValidation.Invalid(BaseUrlError.MALFORMED)
        if (url.query != null || url.fragment != null) {
            return BaseUrlValidation.Invalid(BaseUrlError.QUERY_OR_FRAGMENT)
        }
        if (!url.encodedPath.endsWith("/v1") || url.encodedPath.endsWith("/v1/")) {
            return BaseUrlValidation.Invalid(BaseUrlError.MISSING_V1_SUFFIX)
        }
        val explicitlyAllowed = allowedCleartextHosts.any { it.equals(url.host, ignoreCase = true) }
        if (url.scheme != "https" && !(url.scheme == "http" && (isLocalOrPrivate(url.host) || explicitlyAllowed))) {
            return BaseUrlValidation.Invalid(BaseUrlError.INSECURE_HTTP)
        }
        return BaseUrlValidation.Valid(url)
    }

    private fun isLocalOrPrivate(host: String): Boolean {
        if (host.equals("localhost", ignoreCase = true) || host == "::1") return true
        val octets = host.split('.').mapNotNull(String::toIntOrNull)
        if (octets.size == 4 && octets.all { it in 0..255 }) {
            return octets[0] == 10 ||
                octets[0] == 127 ||
                (octets[0] == 172 && octets[1] in 16..31) ||
                (octets[0] == 192 && octets[1] == 168)
        }
        val lowercase = host.lowercase()
        return lowercase.startsWith("fc") || lowercase.startsWith("fd") || lowercase.startsWith("fe8") ||
            lowercase.startsWith("fe9") || lowercase.startsWith("fea") || lowercase.startsWith("feb")
    }
}

sealed interface BaseUrlValidation {
    data class Valid(val url: HttpUrl) : BaseUrlValidation
    data class Invalid(val reason: BaseUrlError) : BaseUrlValidation
}

enum class BaseUrlError {
    MALFORMED,
    MISSING_V1_SUFFIX,
    INSECURE_HTTP,
    QUERY_OR_FRAGMENT,
}
