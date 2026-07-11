package dev.akasha.audio.vad

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import dev.akasha.core.model.AudioChunk

/** Silero VAD scorer backed by sherpa-onnx 1.10.30. */
class SherpaSileroVadScorer(
    context: Context,
    threshold: Float = 0.5f,
) : VadScorer {
    private val vad = Vad(
        context.assets,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = MODEL_ASSET,
                threshold = threshold,
                minSilenceDuration = 0.6f,
                minSpeechDuration = 0.25f,
                windowSize = WINDOW_SAMPLES,
                maxSpeechDuration = 12f,
            ),
        ),
    )

    override fun score(chunk: AudioChunk): Float {
        require(chunk.sampleRate == 16_000 && chunk.channels == 1) { "Silero requires 16 kHz mono audio" }
        val samples = chunk.pcm.toNormalizedSamples()
        var offset = 0
        var detected = false
        while (offset < samples.size) {
            val window = FloatArray(WINDOW_SAMPLES)
            val count = minOf(WINDOW_SAMPLES, samples.size - offset)
            samples.copyInto(window, endIndex = offset + count, destinationOffset = 0, startIndex = offset)
            vad.acceptWaveform(window)
            detected = detected || vad.isSpeechDetected()
            offset += count
        }
        return if (detected) 1f else 0f
    }

    override fun reset() = vad.reset()
    override fun close() = vad.release()

    private fun ByteArray.toNormalizedSamples(): FloatArray = FloatArray(size / 2) { index ->
        val low = this[index * 2].toInt() and 0xff
        val high = this[index * 2 + 1].toInt() shl 8
        (high or low).toShort() / 32_768f
    }

    private companion object {
        const val MODEL_ASSET = "silero_vad.onnx"
        const val WINDOW_SAMPLES = 512
    }
}
