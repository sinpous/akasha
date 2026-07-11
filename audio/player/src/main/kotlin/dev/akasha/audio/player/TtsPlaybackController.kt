package dev.akasha.audio.player

import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.VoiceSpec
import dev.akasha.provider.api.TtsProvider
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

enum class OutputMode { SubtitleOnly, TtsWithDuck, TtsWithPause }

data class PlaybackRequest(val text: String, val voice: VoiceSpec, val force: Boolean = false)

/** One provider and its provider-specific voice in the current fallback order. */
data class TtsPlaybackRoute(
    val provider: TtsProvider,
    val voice: VoiceSpec? = null,
)

/** Receives metadata-only TTS failures; recognized or synthesized text is never reported. */
interface TtsPlaybackReporter {
    fun onProviderFailure(providerId: String, error: Throwable) = Unit
    fun onRequestFailure(forced: Boolean) = Unit
    fun onPlaybackFailure(forced: Boolean, error: Throwable?) = Unit

    companion object {
        val None = object : TtsPlaybackReporter {}
    }
}

/** Serializes sentence playback and applies the 70% interruption policy. */
class TtsPlaybackController(
    provider: TtsProvider,
    private val backend: AudioPlaybackBackend,
    private val focus: PlaybackFocus,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    initialMode: OutputMode = OutputMode.SubtitleOnly,
    private val reporter: TtsPlaybackReporter = TtsPlaybackReporter.None,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val requests = Channel<PlaybackRequest>(Channel.UNLIMITED)
    private val mode = AtomicReference(initialMode)
    private val routes = AtomicReference(listOf(TtsPlaybackRoute(provider)))
    @Volatile private var playJob: Job? = null
    private val pending = AtomicReference<RoutedSentence?>(null)
    @Volatile private var progress = 0f

    init {
        scope.launch {
            for (request in requests) {
                if (!request.force && mode.get() == OutputMode.SubtitleOnly) continue
                val sentence = synthesize(request)
                if (sentence == null) {
                    report { onRequestFailure(request.force) }
                    continue
                }
                val routed = RoutedSentence(sentence, request.force)
                val current = playJob
                if (current?.isActive == true) {
                    if (progress > WAIT_THRESHOLD) {
                        pending.set(routed)
                        continue
                    }
                    current.cancel()
                    flush(request.force)
                }
                start(routed)
            }
        }
    }

    /** Atomically replaces the provider fallback order used by future synthesis requests. */
    fun setRoutes(value: List<TtsPlaybackRoute>) {
        routes.set(value.distinctBy { it.provider.id })
    }

    fun setMode(value: OutputMode) {
        mode.set(value)
        if (value == OutputMode.SubtitleOnly) {
            pending.set(null)
            playJob?.cancel()
            flush(forced = false)
            runCatching(focus::abandon)
        }
    }

    /** Enqueues a sentence without blocking subtitle delivery. */
    fun speak(text: String, voice: VoiceSpec, force: Boolean = false): Boolean =
        text.isNotBlank() && requests.trySend(PlaybackRequest(text, voice, force)).isSuccess

    override fun close() {
        requests.close()
        pending.set(null)
        playJob?.cancel()
        runCatching(backend::close)
        runCatching(focus::abandon)
        scope.cancel()
    }

    private fun start(routed: RoutedSentence) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val focusMode = when (mode.get()) {
                OutputMode.SubtitleOnly -> if (routed.forced) FocusMode.Duck else return@launch
                OutputMode.TtsWithDuck -> FocusMode.Duck
                OutputMode.TtsWithPause -> FocusMode.Pause
            }
            var focusGranted = false
            try {
                focusGranted = focus.request(focusMode)
                if (!focusGranted) {
                    report { onPlaybackFailure(routed.forced, null) }
                    return@launch
                }
                progress = 0f
                backend.play(routed.sentence) { progress = it.coerceIn(0f, 1f) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                report { onPlaybackFailure(routed.forced, error) }
            } finally {
                if (focusGranted) runCatching(focus::abandon)
                if (playJob === coroutineContext[Job]) {
                    pending.getAndSet(null)?.let(::start)
                }
            }
        }
        playJob = job
        job.start()
    }

    private suspend fun synthesize(request: PlaybackRequest): PreparedSentence? {
        routes.get().forEach { route ->
            try {
                val voice = route.voice?.copy(speed = request.voice.speed) ?: request.voice
                return route.provider.synthesize(request.text, voice).toList().prepare()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                report { onProviderFailure(route.provider.id, error) }
            }
        }
        return null
    }

    private fun flush(forced: Boolean) {
        runCatching(backend::flush).onFailure { error ->
            report { onPlaybackFailure(forced, error) }
        }
    }

    private inline fun report(block: TtsPlaybackReporter.() -> Unit) {
        runCatching { reporter.block() }
    }

    private fun List<PcmChunk>.prepare(): PreparedSentence {
        require(isNotEmpty()) { "TTS provider returned no audio" }
        val rate = first().sampleRate
        require(all { it.sampleRate == rate }) { "Sample rate changed within one sentence" }
        val pcm = flatMap { it.pcm.asIterable() }.toByteArray()
        require(pcm.isNotEmpty()) { "TTS provider returned no PCM samples" }
        return PreparedSentence(rate, pcm)
    }

    private companion object { const val WAIT_THRESHOLD = 0.70f }
}

private data class RoutedSentence(val sentence: PreparedSentence, val forced: Boolean)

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
