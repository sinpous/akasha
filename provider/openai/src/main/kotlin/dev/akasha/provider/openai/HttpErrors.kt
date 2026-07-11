package dev.akasha.provider.openai

import dev.akasha.core.model.ProviderError
import okhttp3.Response

internal fun Response.toProviderError(): ProviderError {
    val code = when (this.code) {
        401, 403 -> ProviderError.Code.UNAUTHORIZED
        404 -> ProviderError.Code.NOT_FOUND
        408 -> ProviderError.Code.TIMEOUT
        429 -> ProviderError.Code.RATE_LIMITED
        else -> ProviderError.Code.UNKNOWN
    }
    return ProviderError(
        code = code,
        message = "Provider returned HTTP ${this.code}",
        retryable = this.code == 408 || this.code == 429 || this.code >= 500,
    )
}
