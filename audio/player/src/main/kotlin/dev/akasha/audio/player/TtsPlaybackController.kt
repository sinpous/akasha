package dev.akasha.audio.player

import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.VoiceSpec
import dev.akasha.provider.api.TtsProvider
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch

enum class OutputMode { SubtitleOnly, TtsWithDuck, TtsWithPause }

data class PlaybackRequest(val text: String, val voice: VoiceSpec)

/** Serializes sentence playback and applies the 70% interruption policy. */
class TtsPlaybackController(
    private val provider: TtsProvider,
    private val backend: AudioPlaybackBackend,
    private val focus: PlaybackFocus,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    initialMode: OutputMode = OutputMode.SubtitleOnly,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val requests = Channel<PlaybackRequest>(Channel.UNLIMITED)
    private val mode = AtomicReference(initialMode)
    private var playJob: Job? = null
    private var pending: PreparedSentence? = null
    @Volatile private var progress = 0f

    init {
        scope.launch {
            for (request in requests) {
                if (mode.get() == OutputMode.SubtitleOnly) continue
                val sentence = provider.synthesize(request.text, request.voice).toList().prepare()
                val current = playJob
                if (current?.isActive == true) {
                    if (progress > WAIT_THRESHOLD) {
                        pending = sentence
                        continue
                    }
                    current.cancel()
                    backend.flush()
                }
                start(sentence)
            }
        }
    }

    fun setMode(value: OutputMode) {
        mode.set(value)
        if (value == OutputMode.SubtitleOnly) {
            pending = null
            playJob?.cancel()
            backend.flush()
            focus.abandon()
        }
    }

    /** Enqueues a sentence without blocking subtitle delivery. */
    fun speak(text: String, voice: VoiceSpec): Boolean =
        text.isNotBlank() && requests.trySend(PlaybackRequest(text, voice)).isSuccess

    override fun close() {
        requests.close()
        playJob?.cancel()
        backend.close()
        focus.abandon()
        scope.cancel()
    }

    private fun start(sentence: PreparedSentence) {
        playJob = scope.launch {
            val focusMode = when (mode.get()) {
                OutputMode.SubtitleOnly -> return@launch
                OutputMode.TtsWithDuck -> FocusMode.Duck
                OutputMode.TtsWithPause -> FocusMode.Pause
            }
            if (!focus.request(focusMode)) return@launch
            try {
                progress = 0f
                backend.play(sentence) { progress = it.coerceIn(0f, 1f) }
            } finally {
                focus.abandon()
            }
            pending.also { pending = null }?.let(::start)
        }
    }

    private fun List<PcmChunk>.prepare(): PreparedSentence {
        require(isNotEmpty()) { "TTS provider returned no audio" }
        val rate = first().sampleRate
        require(all { it.sampleRate == rate }) { "Sample rate changed within one sentence" }
        return PreparedSentence(rate, flatMap { it.pcm.asIterable() }.toByteArray())
    }

    private companion object { const val WAIT_THRESHOLD = 0.70f }
}

data class PreparedSentence(val sampleRate: Int, val pcm: ByteArray)

enum class FocusMode { Duck, Pause }

interface PlaybackFocus {
    fun request(mode: FocusMode): Boolean
    fun abandon()
}

interface AudioPlaybackBackend : AutoCloseable {
    suspend fun play(sentence: PreparedSentence, onProgress: (Float) -> Unit)
    fun flush()
}

/** Rejects online providers from selection while privacy mode is active. */
class TtsProviderSelector(private val providers: List<TtsProvider>) {
    fun selectable(offlineOnly: Boolean): List<TtsProvider> =
        if (offlineOnly) providers.filter { it.capability.offline } else providers

    fun select(id: String, offlineOnly: Boolean): TtsProvider =
        selectable(offlineOnly).firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("TTS provider is unavailable in the current routing mode")
}
