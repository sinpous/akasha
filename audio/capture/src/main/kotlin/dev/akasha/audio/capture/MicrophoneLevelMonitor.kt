package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Reports when a full observation window has an average RMS below the configured dBFS threshold. */
class MicrophoneLevelMonitor(
    private val windowMs: Long = 30_000,
    private val thresholdDbfs: Double = -45.0,
) {
    private val mutableLowVolume = MutableStateFlow(false)
    private var accumulatedSquare = 0.0
    private var accumulatedSamples = 0L

    /** True after the latest complete window was quieter than the threshold. */
    val lowVolume: StateFlow<Boolean> = mutableLowVolume.asStateFlow()

    /** Adds one PCM16 chunk and updates [lowVolume] after each complete window. */
    fun add(chunk: AudioChunk) {
        val pcm = chunk.pcm
        var index = 0
        while (index + 1 < pcm.size) {
            val sample = ((pcm[index + 1].toInt() shl 8) or (pcm[index].toInt() and 0xff)).toShort().toInt()
            val normalized = sample / Short.MAX_VALUE.toDouble()
            accumulatedSquare += normalized * normalized
            accumulatedSamples++
            index += 2
        }
        val requiredSamples = windowMs * SAMPLE_RATE / 1_000
        if (accumulatedSamples >= requiredSamples) {
            val rms = sqrt(accumulatedSquare / accumulatedSamples)
            val dbfs = if (rms == 0.0) Double.NEGATIVE_INFINITY else 20.0 * log10(rms)
            mutableLowVolume.value = dbfs < thresholdDbfs
            accumulatedSquare = 0.0
            accumulatedSamples = 0
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000L
    }
}
