package dev.akasha.core.common

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Interceptor
import okhttp3.Response

object NetworkAccessPolicy {
    private val blocked = AtomicBoolean(false)
    var offlineOnly: Boolean
        get() = blocked.get()
        set(value) = blocked.set(value)
}

/** Global transport gate evaluated immediately before every guarded OkHttp request. */
class NetworkGuard(private val isBlocked: () -> Boolean = { NetworkAccessPolicy.offlineOnly }) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (isBlocked()) throw NetworkBlockedException()
        return chain.proceed(chain.request())
    }

    companion object { val Global = NetworkGuard() }
}

class NetworkBlockedException : IOException("Network access is disabled by offline-only mode")
