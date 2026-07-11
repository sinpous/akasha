package dev.akasha.feature.session

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import dev.akasha.core.model.Utterance
import dev.akasha.engine.pipeline.AsrUiState
import dev.akasha.engine.pipeline.AsrRoute
import dev.akasha.engine.pipeline.ExplainUiState
import dev.akasha.engine.pipeline.MachineRoute
import dev.akasha.engine.pipeline.MtUiState
import dev.akasha.engine.pipeline.RouteDecision
import dev.akasha.engine.pipeline.RouteReason
import dev.akasha.engine.pipeline.SessionUiState
import dev.akasha.engine.pipeline.SessionUtterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SessionScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `lazy subtitle list reaches sentence five hundred`() {
        val state = SessionUiState(
            utterances = List(500) { index ->
                SessionUtterance(
                    Utterance("id-$index", "source-$index", "translation-$index", startMs = index.toLong(), endMs = index + 1L),
                    AsrUiState.Final,
                    MtUiState.Final,
                    ExplainUiState.Disabled,
                )
            },
        )
        compose.setContent {
            MaterialTheme {
                SessionScreen(
                    state,
                    MicrophoneMode.Phone,
                    SessionOutputMode.SubtitleOnly,
                    paused = false,
                    onMicrophoneMode = {},
                    onOutputMode = {},
                    onPaused = {},
                    onExplain = {},
                    onClarify = { _, _ -> },
                    onSettings = {},
                    onDiagnostics = {},
                )
            }
        }

        compose.onNodeWithTag(SOURCE_LIST_TAG).performScrollToIndex(499)
        compose.onNodeWithText("source-499").assertIsDisplayed()
    }

    @Test
    fun `overlay refusal returns false without requiring service`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(OverlayPermission.canDraw(context))
        assertFalse(SubtitleOverlayService.show(context, "translation"))
    }

    @Test
    fun `overlay toolbar action requests persistent enablement`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var requested = false
        compose.setContent {
            MaterialTheme {
                SessionScreen(
                    SessionUiState(),
                    MicrophoneMode.Phone,
                    SessionOutputMode.SubtitleOnly,
                    paused = false,
                    onMicrophoneMode = {},
                    onOutputMode = {},
                    onPaused = {},
                    onExplain = {},
                    onClarify = { _, _ -> },
                    onSettings = {},
                    onDiagnostics = {},
                    overlayEnabled = false,
                    onOverlayEnabledChange = { requested = it },
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.enable_overlay)).performClick()

        assertTrue(requested)
    }

    @Test
    fun `manual explain action forwards the final utterance id`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var requested: String? = null
        val state = SessionUiState(
            utterances = listOf(
                SessionUtterance(
                    utterance = Utterance("utterance-7", "请解释这个指标", startMs = 7, endMs = 8),
                    asrState = AsrUiState.Final,
                    mtState = MtUiState.Pending,
                    explainState = ExplainUiState.Disabled,
                ),
            ),
            route = RouteDecision(
                AsrRoute.Cloud,
                MachineRoute.Cloud,
                MachineRoute.Cloud,
                RouteReason.Normal,
            ),
        )
        compose.setContent {
            MaterialTheme {
                SessionScreen(
                    state,
                    MicrophoneMode.Phone,
                    SessionOutputMode.SubtitleOnly,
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

        assertEquals("utterance-7", requested)
    }

    @Test
    fun `clarify action forwards the English question for speech`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val question = "Could you clarify the target latency?"
        var requested: Pair<String, String>? = null
        val state = SessionUiState(
            utterances = listOf(
                SessionUtterance(
                    utterance = Utterance(
                        id = "utterance-1",
                        sourceText = "请说明延迟目标",
                        translatedText = "Please explain the latency target",
                        explanation = "需要确认目标范围",
                        startMs = 0,
                        endMs = 1,
                    ),
                    asrState = AsrUiState.Final,
                    mtState = MtUiState.Final,
                    explainState = ExplainUiState.Final,
                    clarifyQuestions = listOf(question),
                ),
            ),
        )
        compose.setContent {
            MaterialTheme {
                SessionScreen(
                    state,
                    MicrophoneMode.Phone,
                    SessionOutputMode.SubtitleOnly,
                    paused = false,
                    onMicrophoneMode = {},
                    onOutputMode = {},
                    onPaused = {},
                    onExplain = {},
                    onClarify = { id, text -> requested = id to text },
                    onSettings = {},
                    onDiagnostics = {},
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.clarify, question)).performScrollTo().performClick()

        assertTrue(requested == ("utterance-1" to question))
    }

    @Test
    fun `controls remain available at two hundred percent font scale`() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2f)) {
                MaterialTheme {
                    SessionScreen(
                        SessionUiState(),
                        MicrophoneMode.Phone,
                        SessionOutputMode.SubtitleOnly,
                        paused = false,
                        onMicrophoneMode = {},
                        onOutputMode = {},
                        onPaused = {},
                        onExplain = {},
                        onClarify = { _, _ -> },
                        onSettings = {},
                        onDiagnostics = {},
                    )
                }
            }
        }
        compose.onNodeWithTag(PAUSE_BUTTON_TAG).assertIsDisplayed()
    }
}
