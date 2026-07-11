package dev.akasha.provider.systemtts

import dev.akasha.core.model.VoiceSpec
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SystemTtsProviderTest {
    @Test
    fun `bridges platform audio callbacks and marks final chunk`() = runTest {
        val engine = FakeEngine()
        val provider = SystemTtsProvider(engine)

        val chunks = provider.synthesize("hello", VOICE).toList()

        assertEquals(2, chunks.size)
        assertArrayEquals(byteArrayOf(1, 0, 2, 0), chunks[0].pcm)
        assertEquals(16_000, chunks[0].sampleRate)
        assertEquals(16_000, chunks[1].sampleRate)
        assertEquals(true, chunks[1].isLast)
        assertEquals("hello", engine.text)
    }

    @Test
    fun `exposes platform voices`() = runTest {
        assertEquals(listOf(VOICE), SystemTtsProvider(FakeEngine()).availableVoices())
    }

    private class FakeEngine : SystemSpeechEngine {
        var text = ""
        override fun synthesize(requestId: String, text: String, voice: VoiceSpec, callback: SpeechCallback) {
            this.text = text
            callback.onAudio(byteArrayOf(1, 0, 2, 0), 16_000)
            callback.onDone()
        }
        override fun cancel(requestId: String) = Unit
        override suspend fun voices() = listOf(VOICE)
        override fun close() = Unit
    }

    private companion object {
        val VOICE = VoiceSpec("voice", "Voice", "en")
    }
}
