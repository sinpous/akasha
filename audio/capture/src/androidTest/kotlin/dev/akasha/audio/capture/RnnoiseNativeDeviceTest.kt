package dev.akasha.audio.capture

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RnnoiseNativeDeviceTest {
    @Test
    fun nativePipelineProcessesFramesWithinRealtimeBudget() {
        val bridge = RnnoiseNativeBridge
        val handle = bridge.create()
        assertTrue("RNNoise state creation failed", handle != 0L)
        try {
            val output = ByteArray(FRAME_BYTES)
            repeat(WARMUP_FRAMES) { frame ->
                val probability = bridge.process(handle, noisySpeechFrame(frame), output)
                assertTrue("native error $probability", probability in 0f..1f)
            }

            var elapsedNanos = 0L
            var outputMagnitude = 0L
            var changedFrames = 0
            repeat(MEASURED_FRAMES) { frame ->
                val input = noisySpeechFrame(frame + WARMUP_FRAMES)
                val started = System.nanoTime()
                val probability = bridge.process(handle, input, output)
                elapsedNanos += System.nanoTime() - started
                assertTrue("native error $probability", probability in 0f..1f)
                if (!output.contentEquals(input)) changedFrames++
                outputMagnitude += output.pcmMagnitude()
            }

            val meanNanos = elapsedNanos / MEASURED_FRAMES
            println("RNNOISE_MEAN_NANOS=$meanNanos")
            assertTrue("mean frame time was $meanNanos ns", meanNanos < 2_000_000L)
            assertTrue("RNNoise returned only silence", outputMagnitude > 0L)
            assertEquals(MEASURED_FRAMES, changedFrames)
            assertTrue(bridge.process(handle, ByteArray(2), ByteArray(2)) < 0f)
        } finally {
            bridge.destroy(handle)
        }
    }

    @Test
    fun nativeStateCanBeCreatedAndReleasedRepeatedly() {
        repeat(20) {
            val handle = RnnoiseNativeBridge.create()
            assertTrue(handle != 0L)
            RnnoiseNativeBridge.destroy(handle)
        }
    }

    @Test
    fun nativePipelineAttenuatesStationaryNoise() {
        val handle = RnnoiseNativeBridge.create()
        assertTrue(handle != 0L)
        try {
            val output = ByteArray(FRAME_BYTES)
            repeat(WARMUP_FRAMES) { frame ->
                assertTrue(RnnoiseNativeBridge.process(handle, noiseFrame(frame), output) in 0f..1f)
            }

            var inputMagnitude = 0L
            var outputMagnitude = 0L
            repeat(NOISE_MEASURED_FRAMES) { frame ->
                val input = noiseFrame(frame + WARMUP_FRAMES)
                assertTrue(RnnoiseNativeBridge.process(handle, input, output) in 0f..1f)
                inputMagnitude += input.pcmMagnitude()
                outputMagnitude += output.pcmMagnitude()
            }

            println("RNNOISE_NOISE_MAGNITUDE=$outputMagnitude/$inputMagnitude")
            assertTrue(
                "stationary noise attenuation was below 6 dB: $outputMagnitude/$inputMagnitude",
                outputMagnitude * 2 < inputMagnitude,
            )
        } finally {
            RnnoiseNativeBridge.destroy(handle)
        }
    }

    private fun noisySpeechFrame(frame: Int): ByteArray {
        var random = frame * 1_103_515_245 + 12_345
        return ByteArray(FRAME_BYTES).also { bytes ->
            repeat(SAMPLES_PER_FRAME) { index ->
                val sampleIndex = frame * SAMPLES_PER_FRAME + index
                random = random * 1_103_515_245 + 12_345
                val noise = ((random ushr 17) and 0x1fff) - 4_096
                val speech = (sin(2.0 * PI * 220.0 * sampleIndex / 16_000.0) * 8_000).toInt()
                val sample = (speech + noise).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                bytes[index * 2] = sample.toByte()
                bytes[index * 2 + 1] = (sample shr 8).toByte()
            }
        }
    }

    private fun noiseFrame(frame: Int): ByteArray {
        var random = frame * 1_664_525 + 1_013_904_223
        return ByteArray(FRAME_BYTES).also { bytes ->
            repeat(SAMPLES_PER_FRAME) { index ->
                random = random * 1_664_525 + 1_013_904_223
                val sample = ((random ushr 17) and 0x1fff) - 4_096
                bytes[index * 2] = sample.toByte()
                bytes[index * 2 + 1] = (sample shr 8).toByte()
            }
        }
    }

    private fun ByteArray.pcmMagnitude(): Long {
        var magnitude = 0L
        var offset = 0
        while (offset + 1 < size) {
            val sample = ((this[offset].toInt() and 0xff) or (this[offset + 1].toInt() shl 8))
                .toShort()
                .toInt()
            magnitude += abs(sample.toLong())
            offset += 2
        }
        return magnitude
    }

    private companion object {
        const val SAMPLES_PER_FRAME = 320
        const val FRAME_BYTES = SAMPLES_PER_FRAME * 2
        const val WARMUP_FRAMES = 50
        const val MEASURED_FRAMES = 500
        const val NOISE_MEASURED_FRAMES = 100
    }
}
