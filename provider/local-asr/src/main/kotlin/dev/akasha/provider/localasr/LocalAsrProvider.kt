package dev.akasha.provider.localasr

import android.content.Context
import android.os.PowerManager
import dev.akasha.core.model.AsrError
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import dev.akasha.provider.api.AsrProvider
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Runtime local-ASR performance and thermal-degradation state. */
data class LocalAsrDiagnostics(
    val realTimeFactor: Double = 0.0,
    val thermalFrameSkipping: Boolean = false,
    val skippedFrames: Long = 0,
)

/** Offline sherpa-onnx streaming ASR provider. */
class LocalAsrProvider(
    override val id: String = "local-sherpa-zh",
    private val modelManager: ModelInstaller,
    private val model: ModelDescriptor,
    private val engineFactory: (File) -> StreamingRecognizerEngine = ::SherpaStreamingRecognizerEngine,
    private val thermalMonitor: ThermalMonitor = ThermalMonitor { PowerManager.THERMAL_STATUS_NONE },
    private val elapsedRealtimeMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) : AsrProvider {
    override val isOnline: Boolean = false
    private val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, THREAD_NAME) }
    private val dispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()
    private val initialization = Mutex()
    private val closed = AtomicBoolean(false)
    private var engine: StreamingRecognizerEngine? = null
    private val mutableDiagnostics = MutableStateFlow(LocalAsrDiagnostics())

    /** Live RTF and thermal frame-skip diagnostics. */
    val diagnostics: StateFlow<LocalAsrDiagnostics> = mutableDiagnostics.asStateFlow()

    override fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> = channelFlow {
        if (closed.get()) {
            send(closedEvent())
            return@channelFlow
        }
        withContext(dispatcher) {
            try {
                recognize(audio, options)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                send(errorEvent(error))
            }
        }
    }

    override suspend fun warmUp(): Result<Unit> = try {
        requireEngine()
        Result.success(Unit)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        engine?.close()
        engine = null
        dispatcher.close()
        executor.shutdownNow()
    }

    private suspend fun ProducerScope<AsrEvent>.recognize(audio: Flow<AudioChunk>, options: AsrOptions) {
        val activeEngine = requireEngine()
        val session = activeEngine.createSession(options.hotWords)
        val inferenceStarted = elapsedRealtimeMs()
        var inferenceNanos = 0L
        var audioMs = 0L
        var utteranceStart: Long? = null
        var lastEnd = 0L
        var lastPartial = ""
        var frameIndex = 0L
        var skipped = 0L
        session.use {
            audio.collect { chunk ->
                require(chunk.sampleRate == SAMPLE_RATE && chunk.channels == 1)
                val start = utteranceStart ?: chunk.timestampMs.also { utteranceStart = it }
                lastEnd = chunk.timestampMs + chunk.durationMs
                audioMs += chunk.durationMs
                val thermalSkip = shouldSkip(inferenceStarted, frameIndex++)
                if (thermalSkip) {
                    skipped++
                    updateDiagnostics(inferenceNanos, audioMs, true, skipped)
                    return@collect
                }
                inferenceNanos += kotlin.system.measureNanoTime {
                    session.accept(chunk.normalizedSamples())
                    session.decodeReady()
                }
                val text = session.text().trim()
                if (text.isNotEmpty() && text != lastPartial) {
                    send(AsrEvent.Partial(text, start))
                    lastPartial = text
                }
                if (session.isEndpoint()) {
                    if (text.isNotEmpty()) send(AsrEvent.Final(text, start, lastEnd, null))
                    session.reset()
                    utteranceStart = null
                    lastPartial = ""
                }
                updateDiagnostics(inferenceNanos, audioMs, false, skipped)
            }
            session.finishInput()
            inferenceNanos += kotlin.system.measureNanoTime { session.decodeReady() }
            val finalText = session.text().trim()
            val start = utteranceStart
            if (start != null && finalText.isNotEmpty()) send(AsrEvent.Final(finalText, start, lastEnd, null))
            updateDiagnostics(inferenceNanos, audioMs, skipped > 0, skipped)
        }
    }

    private suspend fun requireEngine(): StreamingRecognizerEngine {
        check(!closed.get()) { "Provider is closed" }
        engine?.let { return it }
        return initialization.withLock {
            engine ?: withContext(dispatcher) {
                engineFactory(modelManager.ensure(model)).also { engine = it }
            }
        }
    }

    private fun shouldSkip(startedMs: Long, frameIndex: Long): Boolean =
        elapsedRealtimeMs() - startedMs >= THERMAL_GRACE_MS &&
            thermalMonitor.status() >= PowerManager.THERMAL_STATUS_MODERATE &&
            frameIndex % 2L == 1L

    private fun updateDiagnostics(inferenceNanos: Long, audioMs: Long, skipping: Boolean, skipped: Long) {
        mutableDiagnostics.value = LocalAsrDiagnostics(
            realTimeFactor = if (audioMs == 0L) 0.0 else inferenceNanos / 1_000_000.0 / audioMs,
            thermalFrameSkipping = skipping,
            skippedFrames = skipped,
        )
    }

    private fun AudioChunk.normalizedSamples(): FloatArray = FloatArray(pcm.size / 2) { index ->
        val low = pcm[index * 2].toInt() and 0xff
        val high = pcm[index * 2 + 1].toInt() shl 8
        (high or low).toShort() / 32_768f
    }

    private fun closedEvent() = AsrEvent.Error(
        AsrError(ProviderError.Code.CLOSED, "Provider is closed"),
        recoverable = false,
    )

    private fun errorEvent(error: Throwable) = AsrEvent.Error(
        AsrError(ProviderError.Code.UNKNOWN, error.message ?: "Local ASR failed"),
        recoverable = false,
    )

    companion object {
        /** Creates the production Chinese local provider with Wi-Fi-only model download by default. */
        fun create(
            context: Context,
            wifiOnlyModelDownload: Boolean = true,
            modelInstaller: ModelInstaller? = null,
        ): LocalAsrProvider = LocalAsrProvider(
            modelManager = modelInstaller ?: ModelManager(
                context.filesDir,
                downloadPolicy = AndroidModelDownloadPolicy(context, wifiOnlyModelDownload),
            ),
            model = LocalAsrModels.ZIPFORMER_ZH_14M_MOBILE,
            thermalMonitor = AndroidThermalMonitor(context),
        )

        const val THREAD_NAME = "asr-local"
        const val SAMPLE_RATE = 16_000
        const val THERMAL_GRACE_MS = 20 * 60 * 1_000L
    }
}
