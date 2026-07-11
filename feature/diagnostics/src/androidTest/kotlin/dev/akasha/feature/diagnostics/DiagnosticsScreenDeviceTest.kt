package dev.akasha.feature.diagnostics

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import dev.akasha.core.model.AudioProcessingMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DiagnosticsScreenDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun latencyPercentilesRenderAsMeasuredValues() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.setContent {
            MaterialTheme {
                DiagnosticsScreen(
                    snapshot = DiagnosticsSnapshot(
                        asrFirstTokenP50Ms = 120,
                        asrFirstTokenP95Ms = 450,
                        translationP50Ms = 600,
                        translationP95Ms = 1_200,
                        modelVersion = "whisper-live-2026-07",
                    ),
                    onBack = {},
                    onExport = {},
                )
            }
        }

        compose.onNodeWithText(
            "${context.getString(R.string.milliseconds, 120)} / " +
                context.getString(R.string.milliseconds, 450),
        ).assertIsDisplayed()
        compose.onNodeWithText(
            "${context.getString(R.string.milliseconds, 600)} / " +
                context.getString(R.string.milliseconds, 1_200),
        ).performScrollTo().assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("whisper-live-2026-07"))
        compose.onNodeWithText("whisper-live-2026-07").assertIsDisplayed()
    }

    @Test
    fun audioProcessingModeCanBeSelectedForAbComparison() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var selected = AudioProcessingMode.Auto
        compose.setContent {
            MaterialTheme {
                DiagnosticsScreen(
                    snapshot = DiagnosticsSnapshot(),
                    onBack = {},
                    onExport = {},
                    audioProcessingMode = selected,
                    onAudioProcessingModeChanged = { selected = it },
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.audio_processing_rnnoise)).performClick()

        compose.runOnIdle { assertEquals(AudioProcessingMode.Rnnoise, selected) }
    }

    @Test
    fun unconfiguredTelemetryBackendIsExplicit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.setContent {
            MaterialTheme {
                DiagnosticsScreen(
                    snapshot = DiagnosticsSnapshot(),
                    onBack = {},
                    onExport = {},
                    anonymousTelemetryAvailable = false,
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.anonymous_telemetry_unavailable))
            .assertIsDisplayed()
    }
}
