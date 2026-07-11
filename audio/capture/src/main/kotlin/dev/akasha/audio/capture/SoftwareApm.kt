package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk
import java.io.Closeable

/** Software fallback contract for devices whose platform effects are unavailable. */
interface SoftwareApm : Closeable {
    /** Current aggregate counters; they contain no captured audio or transcript text. */
    val diagnostics: SoftwareApmDiagnostics

    /** Initializes optional native state before realtime capture begins. */
    fun prepare() = Unit

    /** Processes one 16 kHz mono PCM16 chunk. */
    fun process(chunk: AudioChunk): AudioChunk

    override fun close() = Unit
}

enum class SoftwareApmBackend {
    BYPASSED,
    RNNOISE,
    UNAVAILABLE,
}

data class SoftwareApmDiagnostics(
    val backend: SoftwareApmBackend = SoftwareApmBackend.BYPASSED,
    val processedFrames: Long = 0,
    val bypassedFrames: Long = 0,
    val failedFrames: Long = 0,
    val meanProcessingNanos: Long = 0,
    val lastVoiceProbability: Float? = null,
)

internal interface RnnoiseBridge {
    fun create(): Long
    fun process(handle: Long, input: ByteArray, output: ByteArray): Float
    fun destroy(handle: Long)
}

internal object RnnoiseNativeBridge : RnnoiseBridge {
    init {
        System.loadLibrary("akasha_rnnoise")
    }

    private external fun nativeCreate(): Long
    private external fun nativeProcess(handle: Long, input: ByteArray, output: ByteArray): Float
    private external fun nativeDestroy(handle: Long)

    override fun create(): Long = nativeCreate()
    override fun process(handle: Long, input: ByteArray, output: ByteArray): Float =
        nativeProcess(handle, input, output)
    override fun destroy(handle: Long) = nativeDestroy(handle)
}

/** Lazy RNNoise wrapper that permanently bypasses after any native failure in this capture session. */
internal class RnnoiseSoftwareApm(
    private val enabled: () -> Boolean = { true },
    private val nanoTime: () -> Long = System::nanoTime,
    private val bridgeProvider: () -> RnnoiseBridge = { RnnoiseNativeBridge },
) : SoftwareApm {
    private var bridge: RnnoiseBridge? = null
    private var handle = 0L
    private var unavailable = false
    private var closed = false
    private var backend = SoftwareApmBackend.BYPASSED
    private var processed = 0L
    private var bypassed = 0L
    private var failed = 0L
    private var unavailableReported = false
    private var totalNanos = 0L
    private var voiceProbability: Float? = null

    override val diagnostics: SoftwareApmDiagnostics
        @Synchronized get() = SoftwareApmDiagnostics(
            backend = backend,
            processedFrames = processed,
            bypassedFrames = bypassed,
            failedFrames = failed,
            meanProcessingNanos = if (processed == 0L) 0 else totalNanos / processed,
            lastVoiceProbability = voiceProbability,
        )

    @Synchronized
    override fun prepare() {
        if (closed || !enabled()) return
        if (!unavailable && ensureHandle() == null) {
            backend = SoftwareApmBackend.UNAVAILABLE
        }
    }

    @Synchronized
    override fun process(chunk: AudioChunk): AudioChunk {
        if (closed || !enabled()) {
            releaseHandle()
            backend = SoftwareApmBackend.BYPASSED
            bypassed++
            return chunk
        }
        if (unavailable) {
            backend = SoftwareApmBackend.UNAVAILABLE
            reportUnavailableOnce()
            bypassed++
            return chunk
        }
        if (chunk.sampleRate != SAMPLE_RATE || chunk.channels != CHANNELS || chunk.pcm.size != FRAME_BYTES) {
            backend = SoftwareApmBackend.UNAVAILABLE
            failed++
            bypassed++
            return chunk
        }

        val activeBridge = ensureHandle() ?: return bypassAfterFailure(chunk)
        val output = ByteArray(FRAME_BYTES)
        val started = nanoTime()
        val probability = try {
            activeBridge.process(handle, chunk.pcm, output)
        } catch (_: Throwable) {
            return bypassAfterFailure(chunk)
        }
        if (!probability.isFinite() || probability < 0f) return bypassAfterFailure(chunk)

        processed++
        totalNanos += (nanoTime() - started).coerceAtLeast(0)
        voiceProbability = probability.coerceIn(0f, 1f)
        backend = SoftwareApmBackend.RNNOISE
        return chunk.copy(pcm = output)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        releaseHandle()
    }

    private fun ensureHandle(): RnnoiseBridge? {
        if (handle != 0L) return bridge
        return try {
            val candidate = bridgeProvider()
            val created = candidate.create()
            if (created == 0L) {
                unavailable = true
                null
            } else {
                bridge = candidate
                handle = created
                candidate
            }
        } catch (_: Throwable) {
            unavailable = true
            null
        }
    }

    private fun bypassAfterFailure(chunk: AudioChunk): AudioChunk {
        unavailable = true
        backend = SoftwareApmBackend.UNAVAILABLE
        reportUnavailableOnce()
        bypassed++
        releaseHandle()
        return chunk
    }

    private fun releaseHandle() {
        val currentHandle = handle
        val currentBridge = bridge
        handle = 0L
        bridge = null
        if (currentHandle != 0L && currentBridge != null) {
            runCatching { currentBridge.destroy(currentHandle) }
        }
    }

    private fun reportUnavailableOnce() {
        if (unavailableReported) return
        unavailableReported = true
        failed++
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHANNELS = 1
        const val FRAME_BYTES = 320 * 2
    }
}

object DeferredSoftwareApm : SoftwareApm {
    override val diagnostics: SoftwareApmDiagnostics = SoftwareApmDiagnostics()
    override fun process(chunk: AudioChunk): AudioChunk = chunk
}
