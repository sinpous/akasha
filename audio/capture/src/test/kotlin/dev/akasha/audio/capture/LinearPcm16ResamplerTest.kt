package dev.akasha.audio.capture

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LinearPcm16ResamplerTest {
    @Test
    fun `same sample rate returns an equal copy`() {
        val input = shortArrayOf(-10, 0, 10)
        val output = LinearPcm16Resampler(16_000).resample(input)
        assertArrayEquals(input, output)
        assertTrue(input !== output)
    }

    @Test
    fun `48k 20ms frame becomes exactly 320 samples`() {
        val input = ShortArray(960) { index ->
            (sin(2 * PI * 440 * index / 48_000) * 10_000).toInt().toShort()
        }
        val output = LinearPcm16Resampler(48_000).resample(input)

        assertEquals(320, output.size)
        output.forEachIndexed { index, sample ->
            val expected = input[index * 3]
            assertTrue(abs(sample.toInt() - expected.toInt()) <= 1)
        }
    }

    @Test
    fun `empty and single sample inputs are supported`() {
        assertTrue(LinearPcm16Resampler(44_100).resample(shortArrayOf()).isEmpty())
        assertEquals(1, LinearPcm16Resampler(44_100).resample(shortArrayOf(7)).size)
    }

    @Test
    fun `invalid rates are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { LinearPcm16Resampler(0) }
        assertThrows(IllegalArgumentException::class.java) { LinearPcm16Resampler(16_000, 0) }
    }
}
