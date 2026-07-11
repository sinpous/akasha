package dev.akasha.provider.openai

import dev.akasha.core.model.PcmChunk
import dev.akasha.core.common.TextRedactor
import dev.akasha.core.model.ProviderError
import dev.akasha.core.model.VoiceSpec
import dev.akasha.provider.api.TtsCapability
import dev.akasha.provider.api.TtsProvider
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource

/** OpenAI-compatible speech provider with sentence prefetch and PCM-to-MP3 fallback. */
class OpenAiTtsProvider(
    override val id: String,
    private val config: OpenAiConfig,
    private val http: OpenAiHttpClient = OpenAiHttpClient(config),
    private val quirks: ProviderQuirksCache = ProviderQuirksCache(),
    private val mp3Decoder: Mp3Decoder = AndroidMp3Decoder(),
    private val sampleRate: Int = 24_000,
    private val redactor: TextRedactor = TextRedactor(),
) : TtsProvider {
    override val capability = TtsCapability(streaming = true, offline = false, sampleRate = sampleRate)
    private val closed = AtomicBoolean(false)

    override fun synthesize(text: String, voice: VoiceSpec): Flow<PcmChunk> = channelFlow {
        check(!closed.get()) { "Provider is closed" }
        val sentences = splitSentences(redactor.redact(text))
        if (sentences.isEmpty()) return@channelFlow
        var current: Deferred<SpeechResponse> = async { requestSpeech(sentences.first(), voice) }
        var nextIndex = 1
        var timelineMs = 0L
        sentences.indices.forEach { sentenceIndex ->
            val next = if (nextIndex < sentences.size) {
                async { requestSpeech(sentences[nextIndex++], voice) }
            } else {
                null
            }
            timelineMs = emitResponse(
                current.await(),
                finalSentence = sentenceIndex == sentences.lastIndex,
                startTimestampMs = timelineMs,
            )
            if (next != null) current = next
        }
    }

    override suspend fun availableVoices(): List<VoiceSpec> = listOf(
        VoiceSpec(
            id = config.ttsVoice ?: DEFAULT_VOICE,
            displayName = config.ttsVoice ?: DEFAULT_VOICE,
            language = "und",
        ),
    )

    /** Stops accepting new synthesis work. */
    fun close() {
        closed.set(true)
    }

    private suspend fun requestSpeech(text: String, voice: VoiceSpec): SpeechResponse {
        val cached = quirks.get(id)
        var format = if (cached.supportsPcmTts) "pcm" else "mp3"
        var includeSampleRate = cached.supportsTtsSampleRate
        repeat(MAX_CAPABILITY_ATTEMPTS) {
            val response = http.execute { speechRequest(text, voice, format, includeSampleRate) }
            if (response.isSuccessful) return SpeechResponse(response, pcm = format == "pcm")
            val code = response.code
            when {
                includeSampleRate && code in SAMPLE_RATE_REJECTION_CODES -> {
                    response.close()
                    includeSampleRate = false
                    quirks.update(id) { current -> current.copy(supportsTtsSampleRate = false) }
                }
                format == "pcm" && code in FORMAT_REJECTION_CODES -> {
                    response.close()
                    format = "mp3"
                    quirks.update(id) { current -> current.copy(supportsPcmTts = false) }
                }
                else -> {
                    val error = response.toProviderError()
                    response.close()
                    throw error
                }
            }
        }
        error("TTS capability negotiation exceeded $MAX_CAPABILITY_ATTEMPTS attempts")
    }

    private suspend fun ProducerScope<PcmChunk>.emitResponse(
        response: SpeechResponse,
        finalSentence: Boolean,
        startTimestampMs: Long,
    ): Long {
        response.response.use { httpResponse ->
            val body = httpResponse.body ?: throw ProviderError(
                ProviderError.Code.INVALID_RESPONSE,
                "Missing TTS response body",
                false,
            )
            if (response.pcm) {
                return emitPcmSource(body.source(), sampleRate, finalSentence, startTimestampMs)
            } else {
                val decoded = mp3Decoder.decode(body.bytes())
                return emitPcm(decoded.pcm, decoded.sampleRate, finalSentence, startTimestampMs)
            }
        }
    }

    private suspend fun ProducerScope<PcmChunk>.emitPcmSource(
        source: BufferedSource,
        rate: Int,
        finalSentence: Boolean,
        startTimestampMs: Long,
    ): Long {
        val chunkBytes = rate * PCM16_BYTES * CHUNK_MILLIS / 1_000
        var pending: ByteArray? = null
        var emittedBytes = 0L
        while (true) {
            val buffer = Buffer()
            val count = source.read(buffer, chunkBytes.toLong())
            if (count < 0) break
            pending?.let { bytes ->
                send(chunk(bytes, rate, startTimestampMs, emittedBytes, isLast = false))
                emittedBytes += bytes.size
            }
            pending = buffer.readByteArray().evenPcm()
        }
        pending?.takeIf { it.isNotEmpty() }?.let { bytes ->
            send(chunk(bytes, rate, startTimestampMs, emittedBytes, isLast = finalSentence))
            emittedBytes += bytes.size
        }
        return startTimestampMs + emittedBytes * 1_000 / (rate * PCM16_BYTES)
    }

    private suspend fun ProducerScope<PcmChunk>.emitPcm(
        pcm: ByteArray,
        rate: Int,
        finalSentence: Boolean,
        startTimestampMs: Long,
    ): Long {
        val chunkBytes = rate * PCM16_BYTES * CHUNK_MILLIS / 1_000
        var offset = 0
        while (offset < pcm.size) {
            val end = minOf(offset + chunkBytes, pcm.size)
            val bytes = pcm.copyOfRange(offset, end).evenPcm()
            if (bytes.isNotEmpty()) send(chunk(bytes, rate, startTimestampMs, offset.toLong(), finalSentence && end == pcm.size))
            offset = end
        }
        return startTimestampMs + pcm.size.toLong() * 1_000 / (rate * PCM16_BYTES)
    }

    private fun chunk(
        pcm: ByteArray,
        rate: Int,
        startTimestampMs: Long,
        byteOffset: Long,
        isLast: Boolean,
    ) = PcmChunk(
        pcm = pcm,
        sampleRate = rate,
        timestampMs = startTimestampMs + byteOffset * 1_000 / (rate * PCM16_BYTES),
        isLast = isLast,
    )

    private fun ByteArray.evenPcm(): ByteArray = if (size % 2 == 0) this else copyOf(size - 1)

    private fun speechRequest(
        text: String,
        voice: VoiceSpec,
        format: String,
        includeSampleRate: Boolean,
    ): Request {
        val payload = buildJsonObject {
            put("model", JsonPrimitive(config.ttsModel ?: DEFAULT_MODEL))
            put("input", JsonPrimitive(text))
            put("voice", JsonPrimitive(voice.id.ifBlank { config.ttsVoice ?: DEFAULT_VOICE }))
            put("speed", JsonPrimitive(voice.speed))
            put("response_format", JsonPrimitive(format))
            if (includeSampleRate) put("sample_rate", JsonPrimitive(sampleRate))
        }
        return Request.Builder()
            .url(config.endpoint("audio/speech"))
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    internal fun splitSentences(text: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        text.trim().forEach { character ->
            current.append(character)
            if (character in SENTENCE_ENDINGS || current.length >= MAX_SENTENCE_CHARS) {
                current.toString().trim().takeIf(String::isNotEmpty)?.let(result::add)
                current.clear()
            }
        }
        current.toString().trim().takeIf(String::isNotEmpty)?.let(result::add)
        return result
    }

    private data class SpeechResponse(val response: Response, val pcm: Boolean)

    private companion object {
        const val DEFAULT_MODEL = "tts-1"
        const val DEFAULT_VOICE = "alloy"
        const val MAX_SENTENCE_CHARS = 60
        const val CHUNK_MILLIS = 20
        const val PCM16_BYTES = 2
        const val MAX_CAPABILITY_ATTEMPTS = 3
        val SAMPLE_RATE_REJECTION_CODES = setOf(400, 422)
        val FORMAT_REJECTION_CODES = setOf(400, 415, 422)
        val SENTENCE_ENDINGS = setOf('.', '!', '?', ';', '。', '！', '？', '；', '\n')
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
