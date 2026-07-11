package dev.akasha.provider.localtts

import dev.akasha.core.model.VoiceSpec
import java.io.File
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LocalTtsProviderTest {
    @Test
    fun `loads model once supports speed and emits bounded chunks`() = runTest {
        var installs = 0
        var loaded = 0
        var requestedSpeed = 0f
        val provider = LocalTtsProvider(
            installer = TtsModelInstaller { installs++; File("model") },
            descriptor = descriptor(),
            engineFactory = {
                loaded++
                object : LocalTtsEngine {
                    override fun generate(text: String, speed: Float): LocalTtsAudio {
                        requestedSpeed = speed
                        return LocalTtsAudio(ByteArray(3_200), 16_000)
                    }
                    override fun close() = Unit
                }
            },
        )

        val chunks = provider.synthesize("中文 and English", VOICE.copy(speed = 1.25f)).toList()
        provider.synthesize("again", VOICE).toList()

        assertEquals(1, installs)
        assertEquals(1, loaded)
        assertEquals(1f, requestedSpeed)
        assertEquals(3, chunks.size)
        assertTrue(chunks.last().isLast)
    }

    @Test
    fun `advertises offline bilingual voice`() = runTest {
        val provider = LocalTtsProvider(
            installer = TtsModelInstaller { File("model") },
            descriptor = descriptor(),
            engineFactory = { error("not loaded") },
        )
        assertTrue(provider.capability.offline)
        assertTrue(provider.availableVoices().single().language.contains("zh"))
    }

    private fun descriptor() = TtsModelDescriptor("model", "https://example.test/model.tar.bz2", "0".repeat(64))

    private companion object { val VOICE = VoiceSpec("voice", "Voice", "zh-Hans,en") }
}
