package dev.akasha.core.datastore

import dev.akasha.core.common.NetworkEndpointPolicy
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Validates provider base URLs without DNS lookups or implicit path changes. */
object BaseUrlValidator {
    fun validate(rawUrl: String, allowedCleartextHosts: Set<String> = emptySet()): BaseUrlValidation {
        val url = rawUrl.toHttpUrlOrNull() ?: return BaseUrlValidation.Invalid(BaseUrlError.MALFORMED)
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
            return BaseUrlValidation.Invalid(BaseUrlError.MALFORMED)
        }
        if (url.query != null || url.fragment != null) {
            return BaseUrlValidation.Invalid(BaseUrlError.QUERY_OR_FRAGMENT)
        }
        if (NetworkEndpointPolicy.apiVersionSegment(url) == null) {
            return BaseUrlValidation.Invalid(BaseUrlError.MISSING_VERSION_SUFFIX)
        }
        if (url.scheme != "https" &&
            !(url.scheme == "http" && NetworkEndpointPolicy.isCleartextHostAllowed(url.host, allowedCleartextHosts))
        ) {
            return BaseUrlValidation.Invalid(BaseUrlError.INSECURE_HTTP)
        }
        return BaseUrlValidation.Valid(url)
    }
}

sealed interface BaseUrlValidation {
    data class Valid(val url: HttpUrl) : BaseUrlValidation
    data class Invalid(val reason: BaseUrlError) : BaseUrlValidation
}

enum class BaseUrlError {
    MALFORMED,
    MISSING_VERSION_SUFFIX,
    INSECURE_HTTP,
    QUERY_OR_FRAGMENT,
}
