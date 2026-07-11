package dev.akasha.provider.systemtts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.akasha.core.model.VoiceSpec
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SystemTtsProviderDeviceTest {
    @Test
    fun systemEngineSynthesizesEnglishPcm() = runBlocking {
        val provider = SystemTtsProvider(ApplicationProvider.getApplicationContext<Context>())
        try {
            val chunks = withTimeout(30_000) {
                provider.synthesize(
                    "Could you clarify the target latency?",
                    VoiceSpec("", "System English", "en-US"),
                ).toList()
            }

            assertTrue(chunks.any { it.pcm.isNotEmpty() })
            assertTrue(chunks.last().isLast)
            assertTrue(chunks.filter { it.pcm.isNotEmpty() }.all { it.pcm.size % 2 == 0 })
        } finally {
            provider.close()
        }
    }
}
