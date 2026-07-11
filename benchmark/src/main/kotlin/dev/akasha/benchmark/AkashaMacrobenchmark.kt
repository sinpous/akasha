package dev.akasha.benchmark

import android.Manifest
import android.content.Intent
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class AkashaMacrobenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    @Test fun coldStartup() = benchmarkRule.measureRepeated(
        packageName = PACKAGE_NAME,
        metrics = listOf(StartupTimingMetric()),
        iterations = 10,
        startupMode = StartupMode.COLD,
        setupBlock = { prepareMainActivity() },
    ) { startActivityAndWait() }

    @Test fun fiveHundredSentenceSubtitleScrollFrameTiming() = benchmarkRule.measureRepeated(
        packageName = PACKAGE_NAME,
        metrics = listOf(FrameTimingMetric()),
        iterations = 5,
        setupBlock = {
            killProcess()
            startActivityAndWait(
                Intent().setClassName(PACKAGE_NAME, BENCHMARK_ACTIVITY),
            )
        },
    ) {
        val surface = requireNotNull(
            device.wait(Until.findObject(By.res(SOURCE_LIST_TAG)), 2_000),
        ) { "The 500-sentence benchmark fixture did not expose its source subtitle list" }
        repeat(2) { surface.fling(Direction.DOWN) }
        repeat(2) { surface.fling(Direction.UP) }
        device.waitForIdle(2_000)
    }

    private fun MacrobenchmarkScope.prepareMainActivity() {
        device.executeShellCommand("pm grant $PACKAGE_NAME ${Manifest.permission.RECORD_AUDIO}")
        device.executeShellCommand("pm grant $PACKAGE_NAME ${Manifest.permission.POST_NOTIFICATIONS}")
        startActivityAndWait()
        acknowledgePrivacyNotice()
        pressHome()
    }

    private fun MacrobenchmarkScope.acknowledgePrivacyNotice() {
        val acknowledgeSelector = By.text(PRIVACY_ACKNOWLEDGEMENT)
        val acknowledge = device.wait(Until.findObject(acknowledgeSelector), 2_000)
        acknowledge?.click()
        check(device.wait(Until.gone(acknowledgeSelector), 2_000)) {
            "The privacy notice remained visible after benchmark setup"
        }
        device.waitForIdle(2_000)
    }

    private companion object {
        const val PACKAGE_NAME = "dev.akasha"
        const val BENCHMARK_ACTIVITY = "dev.akasha.app.BenchmarkActivity"
        const val SOURCE_LIST_TAG = "source-subtitles"
        val PRIVACY_ACKNOWLEDGEMENT: Pattern = Pattern.compile("我已了解|I understand")
    }
}
