package dev.akasha.app

import dev.akasha.core.common.NetworkGuard
import dev.akasha.engine.pipeline.PipelineFailureMetric
import dev.akasha.feature.diagnostics.AnonymousErrorCode
import dev.akasha.feature.diagnostics.AnonymousTelemetryPayload
import dev.akasha.feature.diagnostics.DiagnosticsSnapshot
import dev.akasha.feature.diagnostics.toAnonymousPayload
import java.io.IOException
import java.util.EnumMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.CertificatePinner
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal fun interface AnonymousTelemetrySender {
    suspend fun send(payload: AnonymousTelemetryPayload): Result<Unit>
}

/** Owns text-free error counters and enforces the persisted opt-in before transport. */
internal class AnonymousTelemetryController(
    private val sender: AnonymousTelemetrySender?,
) {
    private val errorCounts = EnumMap<AnonymousErrorCode, Long>(AnonymousErrorCode::class.java)

    val available: Boolean get() = sender != null

    @Synchronized
    fun record(code: AnonymousErrorCode) {
        val current = errorCounts[code] ?: 0L
        errorCounts[code] = if (current == Long.MAX_VALUE) current else current + 1L
    }

    suspend fun uploadIfEnabled(enabled: Boolean, snapshot: DiagnosticsSnapshot): Result<Boolean> {
        val activeSender = sender
        if (!enabled || activeSender == null) return Result.success(false)
        val payload = snapshot.toAnonymousPayload(snapshotErrorCounts())
        return activeSender.send(payload).map { true }
    }

    @Synchronized
    private fun snapshotErrorCounts(): Map<AnonymousErrorCode, Long> = errorCounts.toMap()
}

/** HTTPS transport for the optional app-owned telemetry backend. */
internal class AnonymousTelemetryUploader private constructor(
    private val endpoint: HttpUrl,
    private val client: OkHttpClient,
) : AnonymousTelemetrySender {
    override suspend fun send(payload: AnonymousTelemetryPayload): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(endpoint)
                .post(payload.json().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Anonymous telemetry failed with HTTP ${response.code}")
                }
            }
        }
    }

    companion object {
        fun createOrNull(
            endpoint: String,
            certificatePin: String,
            baseClient: OkHttpClient = OkHttpClient(),
        ): AnonymousTelemetryUploader? {
            if (endpoint.isBlank() && certificatePin.isBlank()) return null
            require(endpoint.isNotBlank() && certificatePin.isNotBlank()) {
                "Telemetry endpoint and certificate pin must be configured together"
            }
            val url = requireNotNull(endpoint.toHttpUrlOrNull()) { "Invalid telemetry endpoint" }
            require(url.isHttps) { "Anonymous telemetry requires HTTPS" }
            require(url.username.isEmpty() && url.password.isEmpty()) {
                "Telemetry endpoint must not contain user credentials"
            }
            require(certificatePin.matches(PIN_PATTERN)) { "Invalid telemetry certificate pin" }
            val pinner = CertificatePinner.Builder().add(url.host, certificatePin).build()
            val client = baseClient.newBuilder()
                .addInterceptor(NetworkGuard.Global)
                .certificatePinner(pinner)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            return AnonymousTelemetryUploader(url, client)
        }

        private val PIN_PATTERN = Regex("sha256/[A-Za-z0-9+/]{43}=")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

internal fun PipelineFailureMetric.toAnonymousErrorCode(): AnonymousErrorCode = when (this) {
    PipelineFailureMetric.AsrProvider -> AnonymousErrorCode.AsrProvider
    PipelineFailureMetric.TranslationDropped -> AnonymousErrorCode.TranslationDropped
    PipelineFailureMetric.TranslationUnavailable -> AnonymousErrorCode.TranslationUnavailable
    PipelineFailureMetric.Explanation -> AnonymousErrorCode.Explanation
}

internal fun canUploadAnonymousTelemetry(
    enabled: Boolean,
    available: Boolean,
    offlineOnly: Boolean?,
): Boolean = enabled && available && offlineOnly == false

private fun AnonymousTelemetryPayload.json(): String = buildJsonObject {
    put("schema_version", JsonPrimitive(1))
    asrFirstTokenP50Ms?.let { put("asr_first_result_p50_ms", JsonPrimitive(it)) }
    asrFirstTokenP95Ms?.let { put("asr_first_result_p95_ms", JsonPrimitive(it)) }
    translationP50Ms?.let { put("translation_p50_ms", JsonPrimitive(it)) }
    translationP95Ms?.let { put("translation_p95_ms", JsonPrimitive(it)) }
    put("dropped_frames", JsonPrimitive(droppedFrames))
    put(
        "error_counts",
        buildJsonObject {
            errorCounts.entries.sortedBy { it.key.wireName }.forEach { (code, count) ->
                put(code.wireName, JsonPrimitive(count))
            }
        },
    )
}.toString()
