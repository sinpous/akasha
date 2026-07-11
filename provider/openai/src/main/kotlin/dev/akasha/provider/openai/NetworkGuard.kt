package dev.akasha.provider.openai

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response

/** Transport-level privacy gate checked immediately before every HTTP request. */
class NetworkGuard(
    private val blocked: () -> Boolean,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (blocked()) throw NetworkBlockedException()
        return chain.proceed(chain.request())
    }

    companion object {
        val Allow = NetworkGuard { false }
    }
}

/** Signals that privacy mode rejected a request before it reached the network. */
class NetworkBlockedException : IOException("Network access is disabled by offline-only mode")
