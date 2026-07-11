package dev.akasha.provider.systemtts

import android.content.Context
import android.media.AudioFormat
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.VoiceSpec
import dev.akasha.provider.api.TtsCapability
import dev.akasha.provider.api.TtsProvider
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** System TextToSpeech provider that consumes API 24+ PCM callbacks directly. */
class SystemTtsProvider(
    private val engine: SystemSpeechEngine,
    override val id: String = "system-tts",
    private val sampleRate: Int = 24_000,
) : TtsProvider {
    constructor(context: Context) : this(AndroidSystemSpeechEngine(context.applicationContext))

    override val capability = TtsCapability(streaming = true, offline = true, sampleRate = sampleRate)

    override fun synthesize(text: String, voice: VoiceSpec): Flow<PcmChunk> = callbackFlow {
        require(text.isNotBlank()) { "Text must not be blank" }
        val requestId = UUID.randomUUID().toString()
        var timestampMs = 0L
        var actualSampleRate = sampleRate
        engine.synthesize(
            requestId = requestId,
            text = text,
            voice = voice,
            callback = object : SpeechCallback {
                override fun onAudio(pcm: ByteArray, rate: Int) {
                    actualSampleRate = rate
                    val completePcm = if (pcm.size % 2 == 0) pcm.copyOf() else pcm.copyOf(pcm.size - 1)
                    if (completePcm.isEmpty()) return
                    trySend(PcmChunk(completePcm, rate, timestampMs))
                    timestampMs += completePcm.size.toLong() * 1_000 / (rate * 2)
                }

                override fun onDone() {
                    trySend(PcmChunk(ByteArray(0), actualSampleRate, timestampMs, isLast = true))
                    close()
                }

                override fun onError(error: Throwable) {
                    close(error)
                }
            },
        )
        awaitClose { engine.cancel(requestId) }
    }

    override suspend fun availableVoices(): List<VoiceSpec> = engine.voices()

    /** Releases the platform TTS service. */
    fun close() = engine.close()
}

/** Small platform boundary used by deterministic provider tests. */
interface SystemSpeechEngine {
    fun synthesize(requestId: String, text: String, voice: VoiceSpec, callback: SpeechCallback)
    fun cancel(requestId: String)
    suspend fun voices(): List<VoiceSpec>
    fun close()
}

interface SpeechCallback {
    fun onAudio(pcm: ByteArray, rate: Int)
    fun onDone()
    fun onError(error: Throwable)
}

private class AndroidSystemSpeechEngine(context: Context) : SystemSpeechEngine {
    private val ready = CompletableDeferred<TextToSpeech>()
    private val callbacks = ConcurrentHashMap<String, SpeechCallback>()
    private val sampleRates = ConcurrentHashMap<String, Int>()
    private val files = ConcurrentHashMap<String, File>()
    private val cacheDir = context.cacheDir
    private lateinit var tts: TextToSpeech

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) ready.complete(tts)
            else ready.completeExceptionally(IllegalStateException("System TTS initialization failed: $status"))
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit
            override fun onDone(utteranceId: String) {
                sampleRates.remove(utteranceId)
                files.remove(utteranceId)?.delete()
                callbacks.remove(utteranceId)?.onDone()
            }
            @Deprecated("Platform callback")
            override fun onError(utteranceId: String) = fail(utteranceId, TextToSpeech.ERROR)
            override fun onError(utteranceId: String, errorCode: Int) = fail(utteranceId, errorCode)

            override fun onAudioAvailable(utteranceId: String, audio: ByteArray) {
                callbacks[utteranceId]?.onAudio(audio, sampleRates[utteranceId] ?: 24_000)
            }

            override fun onBeginSynthesis(utteranceId: String, sampleRateInHz: Int, audioFormat: Int, channelCount: Int) {
                if (audioFormat != AudioFormat.ENCODING_PCM_16BIT || channelCount != 1) {
                    fail(utteranceId, TextToSpeech.ERROR)
                    return
                }
                sampleRates[utteranceId] = sampleRateInHz
            }
        })
    }

    override fun synthesize(requestId: String, text: String, voice: VoiceSpec, callback: SpeechCallback) {
        callbacks[requestId] = callback
        Thread {
            runCatching {
                val service = kotlinx.coroutines.runBlocking { ready.await() }
                service.language = Locale.forLanguageTag(voice.language)
                service.setSpeechRate(voice.speed)
                val output = File.createTempFile("tts-", ".wav", cacheDir)
                files[requestId] = output
                check(service.synthesizeToFile(text, Bundle(), output, requestId) == TextToSpeech.SUCCESS)
            }.onFailure { callbacks.remove(requestId)?.onError(it) }
        }.start()
    }

    override fun cancel(requestId: String) {
        callbacks.remove(requestId)
        sampleRates.remove(requestId)
        files.remove(requestId)?.delete()
        if (callbacks.isEmpty()) tts.stop()
    }

    override suspend fun voices(): List<VoiceSpec> = ready.await().voices.orEmpty().map { voice ->
        VoiceSpec(voice.name, voice.name, voice.locale.toLanguageTag())
    }.sortedBy(VoiceSpec::displayName)

    override fun close() {
        callbacks.clear()
        sampleRates.clear()
        files.values.forEach(File::delete)
        files.clear()
        tts.shutdown()
    }

    private fun fail(id: String, code: Int) {
        sampleRates.remove(id)
        files.remove(id)?.delete()
        callbacks.remove(id)?.onError(IllegalStateException("System TTS synthesis failed: $code"))
    }
}
