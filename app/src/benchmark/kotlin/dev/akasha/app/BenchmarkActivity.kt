package dev.akasha.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import dev.akasha.core.model.Utterance
import dev.akasha.engine.pipeline.AsrUiState
import dev.akasha.engine.pipeline.ExplainUiState
import dev.akasha.engine.pipeline.MtUiState
import dev.akasha.engine.pipeline.SessionUiState
import dev.akasha.engine.pipeline.SessionUtterance
import dev.akasha.feature.session.MicrophoneMode
import dev.akasha.feature.session.SessionOutputMode
import dev.akasha.feature.session.SessionScreen

/** Minified-only fixture used to measure real Compose scrolling with a bounded long session. */
@OptIn(ExperimentalComposeUiApi::class)
class BenchmarkActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface {
                    SessionScreen(
                        state = BENCHMARK_STATE,
                        microphoneMode = MicrophoneMode.Phone,
                        outputMode = SessionOutputMode.SubtitleOnly,
                        paused = false,
                        onMicrophoneMode = {},
                        onOutputMode = {},
                        onPaused = {},
                        onExplain = {},
                        onClarify = { _, _ -> },
                        onSettings = {},
                        onDiagnostics = {},
                        modifier = Modifier
                            .fillMaxSize()
                            .semantics { testTagsAsResourceId = true },
                    )
                }
            }
        }
    }

    private companion object {
        val BENCHMARK_STATE = SessionUiState(
            utterances = List(500) { index ->
                val number = index + 1
                SessionUtterance(
                    utterance = Utterance(
                        id = "benchmark-$number",
                        sourceText = "第 $number 句用于验证长会话字幕滚动性能与列表复用。",
                        translatedText = "Sentence $number measures long-session subtitle scrolling and list reuse.",
                        startMs = index * 2_000L,
                        endMs = index * 2_000L + 1_500L,
                    ),
                    asrState = AsrUiState.Final,
                    mtState = MtUiState.Final,
                    explainState = ExplainUiState.Disabled,
                )
            },
        )
    }
}
