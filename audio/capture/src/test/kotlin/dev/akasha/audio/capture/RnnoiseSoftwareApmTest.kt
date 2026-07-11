package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.AudioProcessingMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RnnoiseSoftwareApmTest {
    @Test
    fun `bypasses without loading native library when platform effects are selected`() {
        var bridgeRequests = 0
        val input = chunk(200)
        val apm = RnnoiseSoftwareApm(
            enabled = { false },
            bridgeProvider = {
                bridgeRequests++
                FakeBridge()
            },
        )

        assertSame(input, apm.process(input))
        assertEquals(0, bridgeRequests)
        assertEquals(SoftwareApmBackend.BYPASSED, apm.diagnostics.backend)
        assertEquals(1, apm.diagnostics.bypassedFrames)
    }

    @Test
    fun `processes exact 20 millisecond frame and records bounded timing`() {
        val bridge = FakeBridge()
        var now = 0L
        val apm = RnnoiseSoftwareApm(
            nanoTime = { now.also { now += 400_000 } },
            bridgeProvider = { bridge },
        )
        val input = chunk(600)
        apm.prepare()
        assertEquals(1, bridge.createCalls)

        val output = apm.process(input)

        assertFalse(output.pcm.contentEquals(input.pcm))
        assertEquals(SoftwareApmBackend.RNNOISE, apm.diagnostics.backend)
        assertEquals(1, apm.diagnostics.processedFrames)
        assertEquals(400_000, apm.diagnostics.meanProcessingNanos)
        assertEquals(0.42f, apm.diagnostics.lastVoiceProbability)
    }

    @Test
    fun `native load failure is fused and all later frames are bypassed`() {
        var attempts = 0
        val input = chunk(100)
        val apm = RnnoiseSoftwareApm(
            bridgeProvider = {
                attempts++
                throw UnsatisfiedLinkError("missing test ABI")
            },
        )
        apm.prepare()

        assertSame(input, apm.process(input))
        assertSame(input, apm.process(input))

        assertEquals(1, attempts)
        assertEquals(SoftwareApmBackend.UNAVAILABLE, apm.diagnostics.backend)
        assertEquals(1, apm.diagnostics.failedFrames)
        assertEquals(2, apm.diagnostics.bypassedFrames)
    }

    @Test
    fun `native processing failure releases handle and returns original audio`() {
        val bridge = FakeBridge(probability = -4f)
        val input = chunk(300)
        val apm = RnnoiseSoftwareApm(bridgeProvider = { bridge })

        assertSame(input, apm.process(input))

        assertEquals(1, bridge.destroyCalls)
        assertEquals(1, apm.diagnostics.failedFrames)
        assertEquals(SoftwareApmBackend.UNAVAILABLE, apm.diagnostics.backend)
    }

    @Test
    fun `close is idempotent and prevents native reinitialization`() {
        val bridge = FakeBridge()
        val input = chunk(400)
        val apm = RnnoiseSoftwareApm(bridgeProvider = { bridge })
        apm.process(input)

        apm.close()
        apm.close()

        assertEquals(1, bridge.destroyCalls)
        assertSame(input, apm.process(input))
        assertEquals(1, bridge.createCalls)
    }

    @Test
    fun `processing modes select platform and software paths deterministically`() {
        val usable = AudioEffectState(
            aec = AudioEffectStatus.ENABLED_UNVERIFIED,
            noiseSuppressor = AudioEffectStatus.ENABLED_UNVERIFIED,
            automaticGain = AudioEffectStatus.ENABLED_UNVERIFIED,
        )
        val missingAec = usable.copy(aec = AudioEffectStatus.UNSUPPORTED)

        assertFalse(shouldUseSoftwareApm(AudioProcessingMode.Auto, usable))
        assertTrue(shouldUseSoftwareApm(AudioProcessingMode.Auto, missingAec))
        assertFalse(shouldUseSoftwareApm(AudioProcessingMode.System, missingAec))
        assertTrue(shouldUseSoftwareApm(AudioProcessingMode.Rnnoise, usable))
        assertFalse(AudioProcessingMode.Rnnoise.effectSettings().aecEnabled)
        assertTrue(AudioProcessingMode.System.effectSettings().aecEnabled)
    }

    private class FakeBridge(private val probability: Float = 0.42f) : RnnoiseBridge {
        var createCalls = 0
        var destroyCalls = 0

        override fun create(): Long {
            createCalls++
            return 7L
        }

        override fun process(handle: Long, input: ByteArray, output: ByteArray): Float {
            input.copyInto(output)
            output[0] = (output[0] + 1).toByte()
            return probability
        }

        override fun destroy(handle: Long) {
            destroyCalls++
        }
    }

    private fun chunk(amplitude: Int): AudioChunk {
        val bytes = ByteArray(640)
        repeat(320) { index ->
            val value = if (index % 2 == 0) amplitude else -amplitude
            bytes[index * 2] = value.toByte()
            bytes[index * 2 + 1] = (value shr 8).toByte()
        }
        return AudioChunk(bytes, 0)
    }
}
