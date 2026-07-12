package dev.akasha.core.common

import okhttp3.Headers

enum class ProviderHeaderError {
    RESERVED_AUTHORIZATION,
    DUPLICATE_NAME,
    MALFORMED,
}

/** Shared validation for user-configurable provider headers. */
object ProviderHeaderPolicy {
    fun validate(headers: Map<String, String>): ProviderHeaderError? =
        validate(headers.map { (name, value) -> name to value })

    fun validate(headers: Iterable<Pair<String, String>>): ProviderHeaderError? {
        val names = mutableSetOf<String>()
        var count = 0
        for ((rawName, rawValue) in headers) {
            val name = rawName.trim()
            if (name.isEmpty()) continue
            count++
            if (
                count > MAX_HEADER_COUNT ||
                name.length > MAX_NAME_LENGTH ||
                rawValue.length > MAX_VALUE_LENGTH ||
                rawName.contains('\r') ||
                rawName.contains('\n') ||
                rawValue.contains('\r') ||
                rawValue.contains('\n')
            ) {
                return ProviderHeaderError.MALFORMED
            }
            if (name.equals(AUTHORIZATION, ignoreCase = true)) {
                return ProviderHeaderError.RESERVED_AUTHORIZATION
            }
            if (!names.add(name.lowercase())) {
                return ProviderHeaderError.DUPLICATE_NAME
            }
            try {
                Headers.Builder().add(name, rawValue)
            } catch (_: IllegalArgumentException) {
                return ProviderHeaderError.MALFORMED
            }
        }
        return null
    }

    private const val AUTHORIZATION = "Authorization"
    private const val MAX_HEADER_COUNT = 32
    private const val MAX_NAME_LENGTH = 256
    private const val MAX_VALUE_LENGTH = 8 * 1024
}
