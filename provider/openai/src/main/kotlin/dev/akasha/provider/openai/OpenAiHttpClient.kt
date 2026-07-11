package dev.akasha.provider.openai

import dev.akasha.core.model.ProviderError
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.CertificatePinner
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** Retry timing for transient OpenAI-compatible HTTP failures. */
data class RetryPolicy(val delaysMs: List<Long> = listOf(200, 600, 1_800))

/** Adds authentication and performs narrowly-scoped transient retries. */
class OpenAiHttpClient(
    private val config: OpenAiConfig,
    baseClient: OkHttpClient = OkHttpClient(),
    private val retryPolicy: RetryPolicy = RetryPolicy(),
    private val pause: suspend (Long) -> Unit = { delay(it) },
    networkGuard: NetworkGuard = NetworkGuard.Global,
) {
    private val client = baseClient.newBuilder().apply {
        if (config.certificatePins.isNotEmpty()) {
            certificatePinner(CertificatePinner.Builder().apply {
                config.certificatePins.forEach { add(config.endpoint("").host, it) }
            }.build())
        }
    }
        .addInterceptor(networkGuard)
        .callTimeout(config.timeoutMs, TimeUnit.MILLISECONDS)
        .build()

    /** Executes a freshly-created request, retrying only 429, 5xx, and I/O failures. */
    suspend fun execute(factory: () -> Request): Response {
        var lastIo: IOException? = null
        repeat(retryPolicy.delaysMs.size + 1) { attempt ->
            try {
                val response = client.newCall(authenticated(factory())).await()
                if (!response.isRetryable() || attempt == retryPolicy.delaysMs.size) return response
                response.close()
            } catch (io: IOException) {
                lastIo = io
                if (attempt == retryPolicy.delaysMs.size) throw io.toProviderError()
            }
            pause(retryPolicy.delaysMs[attempt])
        }
        throw checkNotNull(lastIo).toProviderError()
    }

    /** Opens an authenticated WebSocket using the same endpoint headers. */
    fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
        client.newWebSocket(authenticated(request), listener)

    private fun authenticated(request: Request): Request = request.newBuilder().apply {
        header("Authorization", "Bearer ${config.apiKey}")
        config.extraHeaders.forEach { (name, value) -> header(name, value) }
    }.build()

    private fun Response.isRetryable(): Boolean = code == 429 || code >= 500
}

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = continuation.resumeExceptionSafely(e)
        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) continuation.resume(response) else response.close()
        }
    })
}

private fun <T> CancellableContinuation<T>.resumeExceptionSafely(error: Throwable) {
    if (isActive) resumeWithException(error)
}

internal fun IOException.toProviderError() = ProviderError(
    ProviderError.Code.NETWORK,
    message ?: "Network request failed",
    retryable = true,
)
