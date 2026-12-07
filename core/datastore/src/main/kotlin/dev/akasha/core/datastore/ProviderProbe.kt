package dev.akasha.core.datastore

import dev.akasha.core.common.NetworkGuard
import dev.akasha.core.common.ProviderHeaderPolicy
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer

/** Performs the minimal endpoint-specific checks needed by the settings screen. */
class ProviderProbe(
    client: OkHttpClient,
    private val apiKeyStore: ApiKeyStore,
    private val allowedCleartextHosts: Set<String> = emptySet(),
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
    private val networkAvailable: () -> Boolean = { true },
    /**
     * Real WebSocket warm-up for S2S profiles, supplied by the composition root
     * (core must stay vendor-free). Null keeps the legacy HTTP models probe.
     */
    private val s2sWarmUp: (suspend (realtimeUrl: String, apiKey: String, model: String) -> ProbeResult)? = null,
) {
    private val client = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(NetworkGuard.Global)
        .build()

    init {
        require(retryDelaysMs.all { it >= 0 }) { "Probe retry delays must not be negative" }
    }

    /** Probes [profile] and returns a structured result without exposing response bodies. */
    suspend fun probe(profile: ProviderProfile): ProbeResult = probe(profile, null)

    /** Probes an unsaved profile using an in-memory key that is never persisted. */
    suspend fun probe(profile: ProviderProfile, apiKeyOverride: String?): ProbeResult {
        val startNanos = System.nanoTime()
        val warmUp = s2sWarmUp
        if (profile.kind == ProviderKind.S2S && warmUp != null) {
            val url = profile.realtimeWsUrl?.trim().orEmpty()
            val model = profile.s2sModel?.trim().orEmpty()
            if (url.isEmpty() || model.isEmpty()) {
                return ProbeResult.SchemaMismatch(elapsedMs(startNanos))
            }
            if (ProviderHeaderPolicy.validate(profile.extraHeaders) != null) {
                return ProbeResult.SchemaMismatch(elapsedMs(startNanos))
            }
            val apiKey = apiKeyOverride ?: apiKeyStore.get(profile.apiKeyRef).orEmpty()
            return try {
                warmUp(url, apiKey, model)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                ProbeResult.Unexpected(exception.javaClass.simpleName, elapsedMs(startNanos))
            }
        }
        return try {
            withContext(Dispatchers.IO) {
                val validation = BaseUrlValidator.validate(profile.baseUrl, allowedCleartextHosts)
                val baseUrl = (validation as? BaseUrlValidation.Valid)?.url
                    ?: return@withContext ProbeResult.SchemaMismatch(elapsedMs(startNanos))
                if (ProviderHeaderPolicy.validate(profile.extraHeaders) != null) {
                    return@withContext ProbeResult.SchemaMismatch(elapsedMs(startNanos))
                }
                if (!baseUrl.isLoopbackEndpoint() && !runCatching(networkAvailable).getOrDefault(true)) {
                    return@withContext ProbeResult.Timeout(elapsedMs(startNanos))
                }
                val apiKey = apiKeyOverride ?: apiKeyStore.get(profile.apiKeyRef)
                val request = buildRequest(profile, baseUrl, apiKey)
                val timeoutMs = profile.timeoutMs.coerceAtLeast(1)
                val callClient = client.newBuilder()
                    .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .build()
                withTimeoutOrNull(timeoutMs) {
                    val result = executeWithRetry(callClient, request, profile.kind.toProbeTarget(), startNanos)
                    val chatModel = profile.chatModel?.trim().orEmpty()
                    if (profile.kind == ProviderKind.CHAT &&
                        chatModel.isNotEmpty() &&
                        result.indicatesMissingModelsEndpoint()
                    ) {
                        executeWithRetry(
                            callClient,
                            buildChatCompletionRequest(profile, baseUrl, apiKey, chatModel),
                            ProbeTarget.CHAT_COMPLETION,
                            startNanos,
                        )
                    } else {
                        result
                    }
                } ?: ProbeResult.Timeout(elapsedMs(startNanos))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            ProbeResult.Timeout(elapsedMs(startNanos))
        } catch (exception: Exception) {
            ProbeResult.Unexpected(exception.javaClass.simpleName, elapsedMs(startNanos))
        }
    }

    private suspend fun executeWithRetry(
        callClient: OkHttpClient,
        request: Request,
        target: ProbeTarget,
        startNanos: Long,
    ): ProbeResult {
        repeat(retryDelaysMs.size + 1) { attempt ->
            try {
                callClient.newCall(request).await().use { response ->
                    if (!response.isTransientFailure() || attempt == retryDelaysMs.size) {
                        return mapResponse(target, response, elapsedMs(startNanos))
                    }
                }
            } catch (io: IOException) {
                if (attempt == retryDelaysMs.size) {
                    return ProbeResult.Timeout(elapsedMs(startNanos))
                }
            }
            delay(retryDelaysMs[attempt])
        }
        error("Probe retry loop completed without a result")
    }

    private fun buildRequest(profile: ProviderProfile, baseUrl: HttpUrl, apiKey: String?): Request {
        val builder = when (profile.kind) {
            ProviderKind.CHAT -> Request.Builder().url(baseUrl.appendPath("models")).get()
            ProviderKind.ASR -> {
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("model", profile.asrModel ?: "whisper-1")
                    .addFormDataPart(
                        "file",
                        "probe.wav",
                        oneSecondSilentWav().toRequestBody(WAV_MEDIA_TYPE),
                    )
                    .build()
                Request.Builder().url(baseUrl.appendPath("audio", "transcriptions")).post(body)
            }
            ProviderKind.TTS -> {
                val json = buildJsonObject {
                    put("model", profile.ttsModel ?: "tts-1")
                    put("voice", profile.ttsVoice ?: "alloy")
                    put("input", "测试连接")
                    put("speed", 1.0)
                    put("response_format", "mp3")
                }.toString()
                Request.Builder()
                    .url(baseUrl.appendPath("audio", "speech"))
                    .post(json.toRequestBody(JSON_MEDIA_TYPE))
            }
            // TODO(step="M1-probe"): replace with a real WS session warm-up probe against
            // realtimeWsUrl; the HTTP models check only validates host + key format.
            ProviderKind.S2S -> Request.Builder().url(baseUrl.appendPath("models")).get()
        }
        return builder.addProbeHeaders(profile, apiKey).build()
    }

    private fun buildChatCompletionRequest(
        profile: ProviderProfile,
        baseUrl: HttpUrl,
        apiKey: String?,
        model: String,
    ): Request {
        val body = buildJsonObject {
            put("model", model)
            put("stream", false)
            put("max_tokens", 1)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", "Reply with OK.")
                })
            })
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        return Request.Builder()
            .url(baseUrl.appendPath("chat", "completions"))
            .post(body)
            .addProbeHeaders(profile, apiKey)
            .build()
    }

    private fun Request.Builder.addProbeHeaders(
        profile: ProviderProfile,
        apiKey: String?,
    ): Request.Builder = apply {
        apiKey?.takeIf(String::isNotBlank)?.let { key ->
            header("Authorization", "Bearer $key")
        }
        profile.extraHeaders.forEach { (name, value) -> header(name.trim(), value.trim()) }
    }

    private fun mapResponse(target: ProbeTarget, response: Response, latencyMs: Long): ProbeResult = when {
        response.code == 401 || response.code == 403 -> ProbeResult.Unauthorized(latencyMs)
        response.code == 404 -> ProbeResult.NotFound(latencyMs)
        response.code == 408 -> ProbeResult.Timeout(latencyMs)
        response.code == 429 -> ProbeResult.RateLimited(latencyMs)
        response.code >= 500 -> ProbeResult.ServerError(response.code, latencyMs)
        !response.isSuccessful -> ProbeResult.RequestRejected(response.code, latencyMs)
        else -> when (target) {
            ProbeTarget.MODELS -> parseModels(response, latencyMs)
            ProbeTarget.CHAT_COMPLETION -> parseChatCompletion(response, latencyMs)
            ProbeTarget.ASR -> parseAsr(response, latencyMs)
            ProbeTarget.TTS -> parseTts(response, latencyMs)
        }
    }

    private fun Response.isTransientFailure(): Boolean = code == 429 || code >= 500

    private fun parseModels(response: Response, latencyMs: Long): ProbeResult = runCatching {
        val root = Json.parseToJsonElement(requireNotNull(response.body).readBoundedUtf8()).jsonObject
        val data = root["data"] as? JsonArray ?: error("Missing models data")
        val models = data.map { item ->
            (item as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull ?: error("Missing model id")
        }
        ProbeResult.Ok(models, latencyMs)
    }.getOrElse { ProbeResult.SchemaMismatch(latencyMs) }

    private fun parseAsr(response: Response, latencyMs: Long): ProbeResult = runCatching {
        val root = Json.parseToJsonElement(requireNotNull(response.body).readBoundedUtf8()).jsonObject
        check(root["text"]?.jsonPrimitive?.contentOrNull != null)
        ProbeResult.Ok(emptyList(), latencyMs)
    }.getOrElse { ProbeResult.SchemaMismatch(latencyMs) }

    private fun parseChatCompletion(response: Response, latencyMs: Long): ProbeResult = runCatching {
        val root = Json.parseToJsonElement(requireNotNull(response.body).readBoundedUtf8()).jsonObject
        check((root["choices"] as? JsonArray)?.isNotEmpty() == true)
        ProbeResult.Ok(emptyList(), latencyMs)
    }.getOrElse { ProbeResult.SchemaMismatch(latencyMs) }

    private fun parseTts(response: Response, latencyMs: Long): ProbeResult =
        if (response.body?.source()?.request(1) == true) {
            ProbeResult.Ok(emptyList(), latencyMs)
        } else {
            ProbeResult.EmptyResponse(response.code, latencyMs)
        }

    private fun HttpUrl.appendPath(vararg segments: String): HttpUrl = newBuilder().apply {
        segments.forEach(::addPathSegment)
    }.build()

    private fun HttpUrl.isLoopbackEndpoint(): Boolean =
        host == "localhost" || host == "127.0.0.1" || host == "::1"

    private fun ProviderKind.toProbeTarget(): ProbeTarget = when (this) {
        ProviderKind.CHAT, ProviderKind.S2S -> ProbeTarget.MODELS
        ProviderKind.ASR -> ProbeTarget.ASR
        ProviderKind.TTS -> ProbeTarget.TTS
    }

    private fun ProbeResult.indicatesMissingModelsEndpoint(): Boolean = when (this) {
        is ProbeResult.NotFound,
        is ProbeResult.SchemaMismatch,
        -> true
        is ProbeResult.RequestRejected -> statusCode == 405
        is ProbeResult.ServerError -> statusCode == 501
        else -> false
    }

    private fun oneSecondSilentWav(): ByteArray {
        val pcmSize = SAMPLE_RATE * PCM_BYTES_PER_SAMPLE
        return ByteArray(WAV_HEADER_SIZE + pcmSize).also { wav ->
            writeAscii(wav, 0, "RIFF")
            writeIntLE(wav, 4, wav.size - 8)
            writeAscii(wav, 8, "WAVEfmt ")
            writeIntLE(wav, 16, 16)
            writeShortLE(wav, 20, 1)
            writeShortLE(wav, 22, 1)
            writeIntLE(wav, 24, SAMPLE_RATE)
            writeIntLE(wav, 28, SAMPLE_RATE * PCM_BYTES_PER_SAMPLE)
            writeShortLE(wav, 32, PCM_BYTES_PER_SAMPLE)
            writeShortLE(wav, 34, PCM_BITS)
            writeAscii(wav, 36, "data")
            writeIntLE(wav, 40, pcmSize)
        }
    }

    private fun writeAscii(target: ByteArray, offset: Int, value: String) {
        value.forEachIndexed { index, char -> target[offset + index] = char.code.toByte() }
    }

    private fun writeShortLE(target: ByteArray, offset: Int, value: Int) {
        target[offset] = value.toByte()
        target[offset + 1] = (value shr 8).toByte()
    }

    private fun writeIntLE(target: ByteArray, offset: Int, value: Int) {
        repeat(4) { index -> target[offset + index] = (value shr (index * 8)).toByte() }
    }

    private fun elapsedMs(startNanos: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, exception: IOException) {
                continuation.resumeWith(Result.failure(exception))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, cancelledResponse, _ -> cancelledResponse.close() }
            }
        })
    }

    private companion object {
        enum class ProbeTarget { MODELS, CHAT_COMPLETION, ASR, TTS }

        const val SAMPLE_RATE = 16_000
        const val PCM_BYTES_PER_SAMPLE = 2
        const val PCM_BITS = 16
        const val WAV_HEADER_SIZE = 44
        val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
        val DEFAULT_RETRY_DELAYS_MS = listOf(200L, 600L, 1_800L)
    }
}

private fun ResponseBody.readBoundedUtf8(): String {
    if (contentLength() > MAX_PROBE_RESPONSE_BYTES) {
        throw IOException("Provider probe response is too large")
    }
    val input = source()
    val output = Buffer()
    var remaining = MAX_PROBE_RESPONSE_BYTES + 1
    while (remaining > 0) {
        val read = input.read(output, min(8_192L, remaining))
        if (read == -1L) break
        remaining -= read
    }
    if (output.size > MAX_PROBE_RESPONSE_BYTES || !input.exhausted()) {
        throw IOException("Provider probe response is too large")
    }
    return output.readUtf8()
}

private const val MAX_PROBE_RESPONSE_BYTES = 2L * 1024 * 1024

sealed interface ProbeResult {
    val latencyMs: Long

    data class Ok(val models: List<String>, override val latencyMs: Long) : ProbeResult
    data class Unauthorized(override val latencyMs: Long) : ProbeResult
    data class NotFound(override val latencyMs: Long) : ProbeResult
    data class Timeout(override val latencyMs: Long) : ProbeResult
    data class RateLimited(override val latencyMs: Long) : ProbeResult
    data class ServerError(val statusCode: Int, override val latencyMs: Long) : ProbeResult
    data class RequestRejected(val statusCode: Int, override val latencyMs: Long) : ProbeResult
    data class EmptyResponse(val statusCode: Int, override val latencyMs: Long) : ProbeResult
    data class Unexpected(val errorType: String, override val latencyMs: Long) : ProbeResult
    data class SchemaMismatch(override val latencyMs: Long) : ProbeResult
}
