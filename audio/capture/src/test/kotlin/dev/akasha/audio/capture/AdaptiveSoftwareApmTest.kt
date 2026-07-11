package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk
import kotlin.math.abs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdaptiveSoftwareApmTest {
    @Test fun `bypasses when OEM effects are usable`() {
        val input = chunk(200)
        val apm = AdaptiveSoftwareApm(enabled = { false })
        assertTrue(apm.process(input) === input)
        assertEquals(1, apm.diagnostics.bypassedFrames)
    }

    @Test fun `quiet noise is attenuated and processing stays below two milliseconds`() {
        val input = chunk(120)
        val apm = AdaptiveSoftwareApm()
        var output = input
        repeat(1_000) { output = apm.process(input) }
        assertTrue(meanMagnitude(output.pcm) < meanMagnitude(input.pcm))
        assertTrue(apm.diagnostics.meanProcessingNanos < 2_000_000, apm.diagnostics.toString())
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

    private fun meanMagnitude(bytes: ByteArray): Double = bytes.asList().chunked(2).map { pair ->
        abs(((pair[0].toInt() and 0xff) or (pair[1].toInt() shl 8)).toShort().toInt())
    }.average()
}
