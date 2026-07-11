package dev.akasha.provider.openai

import dev.akasha.core.model.AsrError
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import dev.akasha.provider.api.AsrProvider
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer

/** OpenAI-compatible multipart ASR with optional realtime WebSocket acceleration. */
class OpenAiAsrProvider(
    override val id: String,
    private val config: OpenAiConfig,
    private val http: OpenAiHttpClient = OpenAiHttpClient(config),
    private val quirks: ProviderQuirksCache = ProviderQuirksCache(),
) : AsrProvider {
    override val isOnline: Boolean = true
    private val closed = AtomicBoolean(false)
    private val json = Json { ignoreUnknownKeys = true }

    override fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> = flow {
        if (closed.get()) {
            emit(errorEvent(ProviderError(ProviderError.Code.CLOSED, "Provider is closed", false)))
            return@flow
        }
        val chunks = mutableListOf<AudioChunk>()
        val realtime = config.realtimeWsUrl?.let { RealtimeSession(it, options) }
        var realtimeUsable = false
        var snapshotSent = false
        var totalDurationMs = 0L
        try {
            realtimeUsable = realtime?.let { runCatching { it.open() }.isSuccess } == true
            audio.collect { chunk ->
                require(chunk.sampleRate == SAMPLE_RATE && chunk.channels == 1)
                chunks += chunk
                totalDurationMs += chunk.durationMs
                if (realtimeUsable) {
                    runCatching {
                        realtime?.send(chunk)
                        realtime?.drain()?.forEach { emit(it) }
                    }.onFailure { realtimeUsable = false }
                }
                if (!realtimeUsable && options.eagerPartial && !snapshotSent && totalDurationMs > SNAPSHOT_MS) {
                    val upload = upload(chunks, options)
                    emit(AsrEvent.Partial(upload.text, chunks.first().timestampMs))
                    snapshotSent = true
                }
            }
            if (chunks.isEmpty()) return@flow
            val start = chunks.first().timestampMs
            val end = chunks.last().timestampMs + chunks.last().durationMs
            val realtimeEvents = if (realtimeUsable) {
                runCatching { realtime?.finish().orEmpty() }.getOrNull()?.map { event ->
                    if (event is AsrEvent.Final) event.copy(startMs = start, endMs = end) else event
                }
            } else null
            val realtimeFinal = realtimeEvents?.also { events -> events.forEach { emit(it) } }
                ?.filterIsInstance<AsrEvent.Final>()?.lastOrNull()
            if (realtimeFinal == null) {
                val upload = upload(chunks, options)
                emit(AsrEvent.Final(upload.text, start, end, confidence = null, speakerId = upload.speakerId))
            }
        } catch (error: Exception) {
            emit(errorEvent(error))
        } finally {
            realtime?.close()
        }
    }

    override suspend fun warmUp(): Result<Unit> = runCatching {
        check(!closed.get()) { "Provider is closed" }
    }

    override fun close() {
        closed.set(true)
    }

    private suspend fun upload(chunks: List<AudioChunk>, options: AsrOptions): AsrUpload {
        val pcm = ByteArrayOutputStream().also { output -> chunks.forEach { output.write(it.pcm) } }.toByteArray()
        val model = config.asrModel
        val response = http.execute { multipartRequest(wav(pcm), options, model) }
        return response.use {
            if (!it.isSuccessful) {
                if (it.code == 400 && model.isNullOrBlank()) {
                    quirks.update(id) { current -> current.copy(requiresModelInAsr = true) }
                }
                throw it.toProviderError()
            }
            val body = it.body?.string() ?: throw invalid("Missing ASR response body")
            val root = json.parseToJsonElement(body).jsonObject
            val text = root["text"]?.jsonPrimitive?.contentOrNull
                ?: (root["data"] as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                ?: throw invalid("Missing ASR text")
            val speaker = root["speaker"]?.jsonPrimitive?.contentOrNull
                ?: root["speaker_id"]?.jsonPrimitive?.contentOrNull
                ?: (root["data"] as? JsonObject)?.get("speaker")?.jsonPrimitive?.contentOrNull
                ?: (root["segments"] as? JsonArray)?.firstOrNull()?.let { segment ->
                    (segment as? JsonObject)?.get("speaker")?.jsonPrimitive?.contentOrNull
                        ?: (segment as? JsonObject)?.get("speaker_id")?.jsonPrimitive?.contentOrNull
                }
            AsrUpload(text, speaker)
        }
    }

    private fun multipartRequest(wav: ByteArray, options: AsrOptions, model: String?): Request {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "segment.wav", wav.toRequestBody(WAV_MEDIA_TYPE))
            .addFormDataPart("language", options.language)
            .apply {
                if (quirks.get(id).requiresModelInAsr || !model.isNullOrBlank()) {
                    addFormDataPart("model", model ?: DEFAULT_ASR_MODEL)
                }
                if (options.hotWords.isNotEmpty()) addFormDataPart("prompt", options.hotWords.joinToString(","))
            }
            .build()
        return Request.Builder().url(config.endpoint("audio/transcriptions")).post(body).build()
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val output = ByteBuffer.allocate(WAV_HEADER_BYTES + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        output.put("RIFF".encodeToByteArray()).putInt(36 + pcm.size).put("WAVE".encodeToByteArray())
        output.put("fmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1)
        output.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        output.put("data".encodeToByteArray()).putInt(pcm.size).put(pcm)
        return output.array()
    }

    private inner class RealtimeSession(private val url: String, private val options: AsrOptions) {
        private val opened = CompletableDeferred<Unit>()
        private val failed = CompletableDeferred<Throwable?>()
        private val events = Channel<AsrEvent>(Channel.UNLIMITED)
        private val packet = Buffer()
        private val segmentStartMs = AtomicLong(UNSET_TIMESTAMP)
        private var socket: WebSocket? = null

        suspend fun open() {
            socket = http.newWebSocket(Request.Builder().url(url).build(), listener)
            withTimeoutOrNull(REALTIME_OPEN_TIMEOUT_MS) { opened.await() }
                ?: throw ProviderError(ProviderError.Code.TIMEOUT, "Realtime ASR handshake timed out", true)
        }

        fun send(chunk: AudioChunk) {
            segmentStartMs.compareAndSet(UNSET_TIMESTAMP, chunk.timestampMs)
            packet.write(chunk.pcm)
            while (packet.size >= REALTIME_PACKET_BYTES.toLong()) {
                check(socket?.send(packet.readByteString(REALTIME_PACKET_BYTES.toLong())) == true) {
                    "Realtime ASR send failed"
                }
            }
        }

        fun drain(): List<AsrEvent> = buildList {
            while (true) add(events.tryReceive().getOrNull() ?: break)
        }

        suspend fun finish(): List<AsrEvent> {
            if (!packet.exhausted()) check(socket?.send(packet.readByteString()) == true)
            check(socket?.send("{\"type\":\"input_audio_buffer.commit\",\"language\":\"${options.language}\"}") == true)
            withTimeoutOrNull(REALTIME_FINAL_TIMEOUT_MS) { failed.await() }
            return drain()
        }

        fun close() {
            socket?.close(1000, "complete")
            events.close()
        }

        private val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val root = json.parseToJsonElement(text).jsonObject
                    val value = root["text"]?.jsonPrimitive?.contentOrNull
                        ?: root["transcript"]?.jsonPrimitive?.contentOrNull
                        ?: return
                    val final = root["final"]?.jsonPrimitive?.contentOrNull == "true" ||
                        root["type"]?.jsonPrimitive?.contentOrNull?.contains("completed") == true
                    val timestamp = segmentStartMs.get()
                    if (timestamp == UNSET_TIMESTAMP) return
                    val speaker = root["speaker"]?.jsonPrimitive?.contentOrNull
                        ?: root["speaker_id"]?.jsonPrimitive?.contentOrNull
                    events.trySend(
                        if (final) AsrEvent.Final(value, timestamp, timestamp, null, speaker)
                        else AsrEvent.Partial(value, timestamp),
                    )
                    if (final && !failed.isCompleted) failed.complete(null)
                }.onFailure { if (!failed.isCompleted) failed.complete(it) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!opened.isCompleted) opened.completeExceptionally(t)
                if (!failed.isCompleted) failed.complete(t)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!failed.isCompleted) failed.complete(null)
            }
        }
    }

    private fun errorEvent(error: Throwable): AsrEvent.Error {
        val provider = error as? ProviderError ?: ProviderError(
            ProviderError.Code.INVALID_RESPONSE,
            error.message ?: "ASR failed",
            retryable = false,
        )
        return AsrEvent.Error(AsrError(provider.code, provider.message), provider.retryable)
    }

    private fun invalid(message: String) = ProviderError(ProviderError.Code.INVALID_RESPONSE, message, false)

    companion object {
        /** Model sent when a compatible endpoint requires the otherwise optional ASR model field. */
        const val DEFAULT_ASR_MODEL = "whisper-1"
        private const val SAMPLE_RATE = 16_000
        private const val SNAPSHOT_MS = 4_000L
        private const val WAV_HEADER_BYTES = 44
        private const val REALTIME_OPEN_TIMEOUT_MS = 3_000L
        private const val REALTIME_FINAL_TIMEOUT_MS = 1_000L
        private const val REALTIME_PACKET_BYTES = SAMPLE_RATE * 2 / 5
        private const val UNSET_TIMESTAMP = -1L
        private val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
    }

    private data class AsrUpload(val text: String, val speakerId: String?)
}
