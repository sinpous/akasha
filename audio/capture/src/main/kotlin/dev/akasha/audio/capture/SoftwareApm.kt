package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk
import kotlin.math.abs
import kotlin.math.max

/** Software fallback contract for devices whose platform effects are unavailable. */
interface SoftwareApm {
    /** Processes one 16 kHz mono PCM16 chunk. */
    fun process(chunk: AudioChunk): AudioChunk
}

data class SoftwareApmDiagnostics(
    val processedFrames: Long = 0,
    val bypassedFrames: Long = 0,
    val meanProcessingNanos: Long = 0,
)

/** Low-cost high-pass, adaptive noise gate, and bounded AGC fallback. */
class AdaptiveSoftwareApm(
    private val enabled: () -> Boolean = { true },
    private val nanoTime: () -> Long = System::nanoTime,
) : SoftwareApm {
    private var previousInput = 0
    private var previousOutput = 0.0
    private var noiseFloor = 160.0
    private var totalNanos = 0L
    private var processed = 0L
    private var bypassed = 0L

    val diagnostics: SoftwareApmDiagnostics
        @Synchronized get() = SoftwareApmDiagnostics(
            processed,
            bypassed,
            if (processed == 0L) 0 else totalNanos / processed,
        )

    @Synchronized
    override fun process(chunk: AudioChunk): AudioChunk {
        if (!enabled()) {
            bypassed++
            return chunk
        }
        val started = nanoTime()
        val output = chunk.pcm.copyOf()
        var peak = 1
        var offset = 0
        while (offset + 1 < output.size) {
            val input = (output[offset].toInt() and 0xff) or (output[offset + 1].toInt() shl 8)
            val signed = input.toShort().toInt()
            val highPassed = 0.96 * (previousOutput + signed - previousInput)
            previousInput = signed
            previousOutput = highPassed
            val magnitude = abs(highPassed)
            if (magnitude < noiseFloor * 2.2) noiseFloor = noiseFloor * 0.995 + magnitude * 0.005
            val gated = if (magnitude < max(96.0, noiseFloor * 1.35)) highPassed * 0.18 else highPassed
            peak = max(peak, abs(gated).toInt())
            val sample = gated.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output[offset] = sample.toByte()
            output[offset + 1] = (sample shr 8).toByte()
            offset += 2
        }
        val gain = (12_000.0 / peak).coerceIn(0.75, 2.5)
        offset = 0
        while (offset + 1 < output.size) {
            val sample = (((output[offset].toInt() and 0xff) or (output[offset + 1].toInt() shl 8)).toShort().toInt() * gain)
                .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output[offset] = sample.toByte()
            output[offset + 1] = (sample shr 8).toByte()
            offset += 2
        }
        processed++
        totalNanos += (nanoTime() - started).coerceAtLeast(0)
        return chunk.copy(pcm = output)
    }
}

object DeferredSoftwareApm : SoftwareApm {
    override fun process(chunk: AudioChunk): AudioChunk = chunk
}
