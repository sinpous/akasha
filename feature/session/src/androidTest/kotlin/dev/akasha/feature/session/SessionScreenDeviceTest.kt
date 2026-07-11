package dev.akasha.feature.session

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.akasha.core.model.Utterance
import dev.akasha.engine.pipeline.AsrRoute
import dev.akasha.engine.pipeline.AsrUiState
import dev.akasha.engine.pipeline.ExplainUiState
import dev.akasha.engine.pipeline.MachineRoute
import dev.akasha.engine.pipeline.MtUiState
import dev.akasha.engine.pipeline.RouteDecision
import dev.akasha.engine.pipeline.RouteReason
import dev.akasha.engine.pipeline.SessionUiState
import dev.akasha.engine.pipeline.SessionUtterance
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SessionScreenDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun finalSentenceExposesManualExplanationAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var requested: String? = null
        compose.setContent {
            MaterialTheme {
                SessionScreen(
                    state = SessionUiState(
                        utterances = listOf(
                            SessionUtterance(
                                Utterance("utterance-device", "请解释这句", startMs = 1, endMs = 2),
                                AsrUiState.Final,
                                MtUiState.Pending,
                                ExplainUiState.Disabled,
                            ),
                        ),
                        route = RouteDecision(
                            AsrRoute.Cloud,
                            MachineRoute.Cloud,
                            MachineRoute.Cloud,
                            RouteReason.Normal,
                        ),
                    ),
                    microphoneMode = MicrophoneMode.Phone,
                    outputMode = SessionOutputMode.SubtitleOnly,
                    paused = false,
                    onMicrophoneMode = {},
                    onOutputMode = {},
                    onPaused = {},
                    onExplain = { requested = it },
                    onClarify = { _, _ -> },
                    onSettings = {},
                    onDiagnostics = {},
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.explain_sentence)).performClick()

        assertEquals("utterance-device", requested)
    }
}
