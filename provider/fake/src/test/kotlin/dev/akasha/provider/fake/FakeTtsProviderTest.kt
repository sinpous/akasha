package dev.akasha.provider.fake

import app.cash.turbine.test
import dev.akasha.core.model.ProviderError
import dev.akasha.core.model.VoiceSpec
import kotlin.random.Random
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FakeTtsProviderTest {
    private val voice = VoiceSpec("fake-sine", "Fake", "zh-CN")

    @Test
    fun `synthesis generates 440Hz PCM for 120ms per character`() = runTest {
        val chunks = FakeTtsProvider().synthesize("ab", voice).toList()

        assertEquals(12, chunks.size)
        assertEquals(7_680, chunks.sumOf { it.pcm.size })
        assertTrue(chunks.last().isLast)
        assertTrue(chunks.dropLast(1).none { it.isLast })
        assertTrue(chunks.flatMap { it.pcm.asIterable() }.any { it.toInt() != 0 })
        assertEquals(16_000, chunks.first().sampleRate)
        assertEquals(0, chunks.first().timestampMs)
    }

    @Test
    fun `empty text completes without chunks`() = runTest {
        FakeTtsProvider().synthesize("", voice).test { awaitComplete() }
    }

    @Test
    fun `available voice and capability describe offline streaming provider`() = runTest {
        val provider = FakeTtsProvider()
        assertEquals("fake-sine", provider.availableVoices().single().id)
        assertTrue(provider.capability.streaming)
        assertTrue(provider.capability.offline)
        assertEquals(16_000, provider.capability.sampleRate)
    }

    @Test
    fun `failAfter terminates PCM flow with provider error`() = runTest {
        FakeTtsProvider(failAfter = 1).synthesize("a", voice).test {
            assertFalse(awaitItem().isLast)
            val error = awaitError() as ProviderError
            assertEquals(ProviderError.Code.INJECTED, error.code)
        }
    }

    @Test
    fun `error rate can fail first chunk`() = runTest {
        FakeTtsProvider(errorRate = 1.0, random = Random(1)).synthesize("a", voice).test {
            assertTrue(awaitError() is ProviderError)
        }
    }

    @Test
    fun `invalid configuration is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { FakeTtsProvider(latencyMs = -1) }
        assertThrows(IllegalArgumentException::class.java) { FakeTtsProvider(sampleRate = 0) }
    }
}
