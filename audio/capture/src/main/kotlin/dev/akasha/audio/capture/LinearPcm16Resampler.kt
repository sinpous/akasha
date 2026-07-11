package dev.akasha.audio.capture

import kotlin.math.roundToInt

/** Deterministic linear-interpolation resampler for mono PCM16 frames. */
class LinearPcm16Resampler(
    private val inputRate: Int,
    private val outputRate: Int = TARGET_SAMPLE_RATE,
) {
    init {
        require(inputRate > 0) { "inputRate must be positive" }
        require(outputRate > 0) { "outputRate must be positive" }
    }

    fun resample(input: ShortArray): ShortArray {
        if (input.isEmpty() || inputRate == outputRate) return input.copyOf()
        val outputSize = (input.size.toDouble() * outputRate / inputRate).roundToInt().coerceAtLeast(1)
        if (input.size == 1) return ShortArray(outputSize) { input[0] }
        val scale = inputRate.toDouble() / outputRate
        return ShortArray(outputSize) { outputIndex ->
            val sourcePosition = (outputIndex * scale).coerceAtMost(input.lastIndex.toDouble())
            val lower = sourcePosition.toInt()
            val upper = (lower + 1).coerceAtMost(input.lastIndex)
            val fraction = sourcePosition - lower
            (input[lower] + (input[upper] - input[lower]) * fraction).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 16_000
    }
}
