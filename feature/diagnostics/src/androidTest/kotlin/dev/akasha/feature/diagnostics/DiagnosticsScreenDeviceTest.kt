package dev.akasha.feature.diagnostics

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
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
        ).assertIsDisplayed()
    }
}
