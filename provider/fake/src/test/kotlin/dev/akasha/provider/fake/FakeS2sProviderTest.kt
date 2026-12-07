package dev.akasha.provider.fake

import app.cash.turbine.test
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.S2sEvent
import dev.akasha.provider.api.S2sOptions
import dev.akasha.provider.api.S2sProvider
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FakeS2sProviderTest {
    @Test
    fun `one audio chunk yields the full scripted utterance lifecycle`() = runTest {
        val provider = FakeS2sProvider()
        provider.translate(flowOf(AudioChunk(ByteArray(3200), timestampMs = 0)), S2sOptions("en"))
            .test {
                assertTrue(awaitItem() is S2sEvent.SpeechStarted)
                assertTrue(awaitItem() is S2sEvent.SourcePartial)
                assertTrue(awaitItem() is S2sEvent.SourceFinal)
                assertTrue(awaitItem() is S2sEvent.TranslationPartial)
                assertEquals("translation 1 to en", (awaitItem() as S2sEvent.TranslationFinal).text)
                assertTrue(awaitItem() is S2sEvent.Audio)
                assertTrue((awaitItem() as S2sEvent.Audio).chunk.isLast)
                assertTrue(awaitItem() is S2sEvent.SpeechStopped)
                awaitComplete()
            }
    }

    @Test
    fun `failAfter injects a recoverable error instead of the script`() = runTest {
        val provider = FakeS2sProvider(failAfter = 0)
        provider.translate(flowOf(AudioChunk(ByteArray(3200), 0)), S2sOptions("en"))
            .test {
                val error = awaitItem() as S2sEvent.Error
                assertEquals(ProviderError.Code.INJECTED, error.cause.code)
                assertTrue(error.recoverable)
                awaitComplete()
            }
    }

    @Test
    fun `closed provider emits a non-recoverable closed error`() = runTest {
        val provider: S2sProvider = FakeS2sProvider()
        provider.close()
        assertEquals(
            ProviderError.Code.CLOSED,
            provider.translate(flowOf(), S2sOptions("en")).first().let { (it as S2sEvent.Error).cause.code },
        )
        assertTrue(provider.warmUp().isFailure)
    }

    @Test
    fun `hot words are recorded while open and refused after close`() = runTest {
        val provider = FakeS2sProvider(random = Random(1))
        assertTrue(provider.updateHotWords(mapOf("网关" to "gateway")).isSuccess)
        assertEquals(mapOf("网关" to "gateway"), provider.lastSubmittedHotWords())
        provider.close()
        assertTrue(provider.updateHotWords(emptyMap()).isFailure)
    }
}
