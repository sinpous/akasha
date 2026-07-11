package dev.akasha.benchmark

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
        setupBlock = { pressHome() },
    ) { startActivityAndWait(); acknowledgePrivacyNotice() }

    @Test fun subtitleSurfaceFrameTiming() = benchmarkRule.measureRepeated(
        packageName = PACKAGE_NAME,
        metrics = listOf(FrameTimingMetric()),
        iterations = 5,
        setupBlock = { startActivityAndWait(); acknowledgePrivacyNotice() },
    ) {
        val surface = device.wait(Until.findObject(By.scrollable(true)), 2_000)
        repeat(8) { surface?.fling(Direction.DOWN) }
    }

    private fun MacrobenchmarkScope.acknowledgePrivacyNotice() {
        device.wait(Until.findObject(By.text("我已了解")), 1_000)?.click()
        device.waitForIdle()
    }

    private companion object { const val PACKAGE_NAME = "dev.akasha" }
}
