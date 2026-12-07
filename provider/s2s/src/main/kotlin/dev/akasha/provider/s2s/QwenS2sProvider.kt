package dev.akasha.provider.s2s

import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.S2sCapability
import dev.akasha.provider.api.S2sEvent
import dev.akasha.provider.api.S2sOptions
import dev.akasha.provider.api.S2sOutput
import dev.akasha.provider.api.S2sProvider
import dev.akasha.provider.api.S2sVoiceClone
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Qwen-LiveTranslate-Realtime client (development plan 11.4, M0-validated
 * protocol). One [translate] call equals one server session; cancelling the
 * returned flow finishes and closes the session.
 */
class QwenS2sProvider(
    private val config: QwenS2sConfig,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(20_000, TimeUnit.MILLISECONDS)
        .build(),
) : S2sProvider {

    override val id: String = config.id
    override val isOnline: Boolean = true

    override val capability: S2sCapability = S2sCapability(
        targetLanguages = TARGET_LANGUAGES,
        audioOutputLanguages = AUDIO_LANGUAGES,
        supportsSpeakerDetection = config.family == QwenS2sConfig.ProtocolFamily.V3_8,
        supportsMidSessionReconfigure = true,
    )

    private val closed = AtomicBoolean(false)
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var active: Session? = null

    override fun translate(audio: Flow<AudioChunk>, options: S2sOptions): Flow<S2sEvent> = flow {
        if (closed.get()) {
            emit(S2sEvent.Error(ProviderError(ProviderError.Code.CLOSED, "provider closed", false), false))
            return@flow
        }
        val session = Session(options)
        active = session
        try {
            try {
                session.open()
            } catch (t: Throwable) {
                emit(openFailureEvent(t))
                return@flow
            }
            coroutineScope {
                val pump = launch {
                    runCatching { audio.collect { chunk -> session.send(chunk) } }
                        .onFailure { session.fail(it) }
                    session.finishInput()
                }
                for (event in session.events) {
                    emit(event)
                    if (event is S2sEvent.Error) break
                }
                pump.cancelAndJoin()
            }
        } finally {
            session.close()
            active = null
        }
    }

    override suspend fun warmUp(): Result<Unit> {
        if (closed.get()) {
            return Result.failure(ProviderError(ProviderError.Code.CLOSED, "provider closed", false))
        }
        var failure: Throwable? = null
        translate(emptyFlow(), S2sOptions(targetLanguage = "en")).collect { event ->
            if (event is S2sEvent.Error) failure = event.cause
        }
        return failure?.let { Result.failure(it) } ?: Result.success(Unit)
    }

    override suspend fun updateHotWords(hotWords: Map<String, String>): Result<Unit> {
        val session = active
            ?: return Result.failure(
                ProviderError(ProviderError.Code.INVALID_RESPONSE, "no active session", false),
            )
        return session.updateCorpus(hotWords)
    }

    override fun close() {
        closed.set(true)
        active?.close()
    }

    private inner class Session(private val options: S2sOptions) {
        val events = Channel<S2sEvent>(Channel.UNLIMITED)
        private val updated = CompletableDeferred<Unit>()
        private val finished = CompletableDeferred<Unit>()
        private var socket: WebSocket? = null
        private var utteranceId = ""
        private var pcmBytes = 0L

        suspend fun open() {
            val url = buildString {
                append(config.wsUrl)
                append(if (config.wsUrl.contains('?')) '&' else '?')
                append("model=").append(config.model)
            }
            socket = http.newWebSocket(
                Request.Builder().url(url)
                    .header("Authorization", "Bearer ${config.apiKey}")
                    .build(),
                listener,
            )
            withTimeoutOrNull(config.timeoutMs) { updated.await() }
                ?: throw ProviderError(
                    ProviderError.Code.TIMEOUT, "session.update not confirmed", true,
                )
        }

        fun send(chunk: AudioChunk) {
            val payload = buildJsonObject {
                put("type", "input_audio_buffer.append")
                put("audio", Base64.getEncoder().encodeToString(chunk.pcm))
            }
            check(socket?.send(payload.toString()) == true) { "s2s audio send failed" }
        }

        suspend fun finishInput() {
            socket?.send("""{"type":"session.finish"}""")
            if (withTimeoutOrNull(config.timeoutMs) { finished.await() } == null) {
                events.close()
            }
        }

        suspend fun updateCorpus(hotWords: Map<String, String>): Result<Unit> = runCatching {
            val payload = buildJsonObject {
                put("type", "session.update")
                putJsonObject("session") {
                    putJsonObject("translation") {
                        put("language", options.targetLanguage)
                        putJsonObject("corpus") {
                            putJsonObject("phrases") {
                                hotWords.forEach { (source, target) -> put(source, target) }
                            }
                        }
                    }
                }
            }
            check(socket?.send(payload.toString()) == true) { "s2s reconfigure send failed" }
        }

        fun fail(cause: Throwable) {
            if (!updated.isCompleted) {
                updated.completeExceptionally(cause)
            } else {
                events.trySend(
                    S2sEvent.Error(
                        cause as? ProviderError
                            ?: ProviderError(ProviderError.Code.NETWORK, cause.message ?: "s2s failure", true),
                        recoverable = true,
                    ),
                )
            }
            finished.complete(Unit)
            events.close()
        }

        fun close() {
            socket?.close(1000, "done")
            socket = null
            events.close()
            finished.complete(Unit)
        }

        private val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(sessionUpdateJson(options))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { handle(json.parseToJsonElement(text).jsonObject) }
                    .onFailure { fail(it) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail(t)

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                finished.complete(Unit)
                events.close()
            }
        }

        private fun handle(root: JsonObject) {
            when (root["type"]?.jsonPrimitive?.contentOrNull) {
                "session.created" -> Unit
                "session.updated" -> updated.complete(Unit)
                "input_audio_buffer.speech_started" -> {
                    utteranceId = root["item_id"]?.jsonPrimitive?.contentOrNull
                        ?: "utt-${System.nanoTime()}"
                    events.trySend(
                        S2sEvent.SpeechStarted(
                            utteranceId,
                            root["audio_start_ms"]?.jsonPrimitive?.longOrNull ?: 0L,
                            root["speaker_id"]?.jsonPrimitive?.contentOrNull,
                        ),
                    )
                }
                "input_audio_buffer.speech_stopped" -> events.trySend(
                    S2sEvent.SpeechStopped(utteranceId, root["audio_end_ms"]?.jsonPrimitive?.longOrNull ?: 0L),
                )
                "conversation.item.input_audio_transcription.delta",
                "conversation.item.input_audio_transcription.text",
                -> events.trySend(S2sEvent.SourcePartial(idOf(root), textOf(root, "delta", "text")))
                "conversation.item.input_audio_transcription.completed" -> events.trySend(
                    S2sEvent.SourceFinal(idOf(root), textOf(root, "transcript")),
                )
                "response.audio_transcript.delta", "response.audio_transcript.text",
                "response.text.delta", "response.text.text",
                -> events.trySend(S2sEvent.TranslationPartial(idOf(root), textOf(root, "delta", "text")))
                "response.audio_transcript.done", "response.text.done" -> events.trySend(
                    S2sEvent.TranslationFinal(idOf(root), textOf(root, "transcript", "text")),
                )
                "response.audio.delta" -> {
                    val bytes = root["delta"]?.jsonPrimitive?.contentOrNull
                        ?.let { Base64.getDecoder().decode(it) } ?: return
                    pcmBytes += bytes.size
                    events.trySend(
                        S2sEvent.Audio(idOf(root), PcmChunk(bytes, OUT_RATE, pcmBytes * 1000 / (OUT_RATE * 2))),
                    )
                }
                "response.audio.done" -> events.trySend(
                    S2sEvent.Audio(
                        idOf(root),
                        PcmChunk(EMPTY_PCM, OUT_RATE, pcmBytes * 1000 / (OUT_RATE * 2), isLast = true),
                    ),
                )
                "error" -> {
                    val err = errorEvent(root)
                    events.trySend(err)
                    if (!updated.isCompleted) updated.completeExceptionally(err.cause)
                    events.close()
                }
                "session.finished" -> {
                    finished.complete(Unit)
                    events.close()
                }
                else -> Unit
            }
        }

        private fun errorEvent(root: JsonObject): S2sEvent.Error {
            val element = root["error"] ?: root
            val code = (element as? JsonObject)?.get("code")?.jsonPrimitive?.contentOrNull.orEmpty()
            val message = (element as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: "s2s error"
            val mapped = when {
                "auth" in code.lowercase() || "apikey" in code.lowercase() ||
                    "api-key" in code.lowercase() -> ProviderError.Code.UNAUTHORIZED
                "rate" in code.lowercase() -> ProviderError.Code.RATE_LIMITED
                else -> ProviderError.Code.INVALID_RESPONSE
            }
            return S2sEvent.Error(
                ProviderError(mapped, message, retryable = mapped == ProviderError.Code.RATE_LIMITED),
                recoverable = mapped == ProviderError.Code.RATE_LIMITED,
            )
        }
    }

    private fun idOf(root: JsonObject): String =
        root["item_id"]?.jsonPrimitive?.contentOrNull
            ?: root["response_id"]?.jsonPrimitive?.contentOrNull ?: ""

    private fun textOf(root: JsonObject, vararg fields: String): String =
        fields.firstNotNullOfOrNull { (root[it] as? JsonElement)?.jsonPrimitive?.contentOrNull }.orEmpty()

    private fun openFailureEvent(t: Throwable): S2sEvent.Error = S2sEvent.Error(
        t as? ProviderError
            ?: ProviderError(ProviderError.Code.NETWORK, t.message ?: "s2s connect failed", true),
        recoverable = t is ProviderError && t.retryable,
    )

    private fun sessionUpdateJson(options: S2sOptions): String = buildJsonObject {
        put("type", "session.update")
        putJsonObject("session") {
            val wantsAudio = options.output == S2sOutput.TextAndAudio &&
                options.targetLanguage in AUDIO_LANGUAGES
            if (config.family == QwenS2sConfig.ProtocolFamily.V3_8) {
                putJsonArray("output_modalities") {
                    add("text")
                    if (wantsAudio) add("audio")
                }
            } else {
                putJsonArray("modalities") {
                    add("text")
                    if (wantsAudio) add("audio")
                }
                put("sample_rate", 16_000)
                put("input_audio_format", "pcm16")
                put("output_audio_format", "pcm16")
                options.sourceLanguage?.let { src ->
                    putJsonObject("input_audio_transcription") {
                        put("language", src)
                        put("model", "qwen3-asr-flash-realtime")
                    }
                }
            }
            putJsonObject("translation") {
                put("language", options.targetLanguage)
                if (options.hotWords.isNotEmpty()) {
                    putJsonObject("corpus") {
                        putJsonObject("phrases") {
                            options.hotWords.forEach { (source, target) -> put(source, target) }
                        }
                    }
                }
            }
            when (options.voiceClone) {
                S2sVoiceClone.Off -> options.voice?.let { put("voice", it) }
                S2sVoiceClone.Once, S2sVoiceClone.Always -> {
                    put("enable_voice_clone", true)
                    putJsonObject("voice_clone_options") {
                        put("frequency", if (options.voiceClone == S2sVoiceClone.Once) "once" else "always")
                    }
                    put("voice", "default")
                }
            }
        }
    }.toString()

    private companion object {
        val EMPTY_PCM = ByteArray(0)
        const val OUT_RATE = 24_000

        val TARGET_LANGUAGES: Set<String> = setOf(
            "zh", "en", "ja", "ko", "fr", "de", "es", "pt", "ru", "it", "ar", "th", "vi", "id", "ms", "nl",
        )
        val AUDIO_LANGUAGES: Set<String> = TARGET_LANGUAGES
    }
}
