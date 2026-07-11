package dev.akasha.engine.pipeline

import android.os.SystemClock
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import dev.akasha.core.common.NetworkGuard
import okhttp3.Request
import okhttp3.Response

/** Lightweight HEAD probe measured on Android's monotonic clock. */
class OkHttpRttProbe(
    private val url: String,
    client: OkHttpClient = OkHttpClient(),
    private val elapsedNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
) : RttProbe {
    private val client = client.newBuilder().addInterceptor(NetworkGuard.Global).build()
    override suspend fun sampleMs(): Long? {
        val started = elapsedNanos()
        val request = Request.Builder().url(url).head().build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.close()
                    if (continuation.isActive) continuation.resume((elapsedNanos() - started) / 1_000_000)
                }
            })
        }
    }
}
