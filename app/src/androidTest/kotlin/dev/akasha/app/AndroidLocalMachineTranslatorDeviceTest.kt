package dev.akasha.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.akasha.core.model.LocalTranslationModelState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidLocalMachineTranslatorDeviceTest {
    @Test
    fun installedModelTranslatesAndMissingModelDoesNotAutoDownload() = runBlocking {
        val translator = AndroidLocalMachineTranslator(ApplicationProvider.getApplicationContext<Context>())
        try {
            val state = withTimeout(5_000) { translator.refresh() }
            val result = withTimeout(10_000) { translator.translate("请确认会议时间") }

            if (state == LocalTranslationModelState.Ready) {
                val translated = result.getOrThrow()
                assertTrue(translated.isNotBlank())
                assertNotEquals("请确认会议时间", translated)
            } else {
                assertTrue(result.isFailure)
                assertNotEquals(LocalTranslationModelState.Downloading, translator.modelState.value)
            }
        } finally {
            translator.close()
        }
    }
}
