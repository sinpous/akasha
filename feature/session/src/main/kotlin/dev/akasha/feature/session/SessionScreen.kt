package dev.akasha.feature.session

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.HeadsetMic
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Troubleshoot
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.akasha.engine.pipeline.AsrUiState
import dev.akasha.engine.pipeline.ExplainUiState
import dev.akasha.engine.pipeline.MachineRoute
import dev.akasha.engine.pipeline.MtUiState
import dev.akasha.engine.pipeline.SessionUiState
import dev.akasha.engine.pipeline.SessionUtterance

enum class MicrophoneMode { Phone, Headset, LeAudio, Meeting }
enum class SessionOutputMode { SubtitleOnly, TtsWithDuck, TtsWithPause }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(
    state: SessionUiState,
    microphoneMode: MicrophoneMode,
    outputMode: SessionOutputMode,
    paused: Boolean,
    onMicrophoneMode: (MicrophoneMode) -> Unit,
    onOutputMode: (SessionOutputMode) -> Unit,
    onPaused: (Boolean) -> Unit,
    onExplain: (String) -> Unit,
    onClarify: (String, String) -> Unit,
    onSettings: () -> Unit,
    onDiagnostics: () -> Unit,
    onPairing: () -> Unit = {},
    overlayEnabled: Boolean = false,
    onOverlayEnabledChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    leAudioEnhancedAvailable: Boolean = false,
    meetingCaptureAvailable: Boolean = false,
) {
    var confirmHeadset by remember { mutableStateOf(false) }
    var pendingMicrophoneMode by remember { mutableStateOf(MicrophoneMode.Headset) }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.session_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                    IconButton(onClick = onPairing) {
                        Icon(Icons.Default.Headphones, stringResource(R.string.open_pairing))
                    }
                    IconButton(onClick = onDiagnostics) {
                        Icon(Icons.Default.Troubleshoot, stringResource(R.string.open_diagnostics))
                    }
                    IconButton(onClick = { onOverlayEnabledChange(!overlayEnabled) }) {
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            stringResource(if (overlayEnabled) R.string.disable_overlay else R.string.enable_overlay),
                            tint = if (overlayEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Default.Settings, stringResource(R.string.open_settings))
                    }
                },
            )
        },
        bottomBar = {
            SessionControls(
                microphoneMode,
                outputMode,
                paused,
                onMicrophoneMode = { mode ->
                    if (mode == MicrophoneMode.Phone || mode == MicrophoneMode.Meeting) onMicrophoneMode(mode) else {
                        pendingMicrophoneMode = mode
                        confirmHeadset = true
                    }
                },
                onOutputMode,
                onPaused,
                leAudioEnhancedAvailable,
                meetingCaptureAvailable,
            )
        },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            if (maxWidth >= 840.dp) {
                Row(Modifier.fillMaxSize()) {
                    SubtitlePane(
                        title = stringResource(R.string.source_subtitles),
                        items = state.utterances,
                        source = true,
                        manualExplanationAvailable = state.route?.explanation == MachineRoute.Cloud,
                        onExplain = onExplain,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    VerticalDivider(Modifier.fillMaxHeight())
                    SubtitlePane(
                        title = stringResource(R.string.translation_subtitles),
                        items = state.utterances,
                        source = false,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    VerticalDivider(Modifier.fillMaxHeight())
                    ExplanationPane(state.utterances, onClarify, Modifier.weight(0.82f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    SubtitlePane(
                        stringResource(R.string.source_subtitles), state.utterances, source = true,
                        manualExplanationAvailable = state.route?.explanation == MachineRoute.Cloud,
                        onExplain = onExplain,
                        modifier = Modifier.weight(0.8f),
                    )
                    HorizontalDivider()
                    SubtitlePane(
                        stringResource(R.string.translation_subtitles), state.utterances, source = false,
                        modifier = Modifier.weight(1f),
                    )
                    HorizontalDivider()
                    ExplanationPane(state.utterances, onClarify, Modifier.weight(0.9f))
                }
            }
        }
    }

    if (confirmHeadset) {
        AlertDialog(
            onDismissRequest = { confirmHeadset = false },
            title = { Text(stringResource(R.string.headset_warning_title)) },
            text = { Text(stringResource(R.string.headset_warning_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmHeadset = false
                    onMicrophoneMode(pendingMicrophoneMode)
                }) { Text(stringResource(R.string.continue_action)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmHeadset = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun SubtitlePane(
    title: String,
    items: List<SessionUtterance>,
    source: Boolean,
    manualExplanationAvailable: Boolean = false,
    onExplain: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(6.dp))
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(if (source) SOURCE_LIST_TAG else TRANSLATION_LIST_TAG)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (items.isEmpty()) {
                item { Text(stringResource(if (source) R.string.waiting_for_speech else R.string.no_translation), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(items, key = { it.utterance.id }) { item ->
                val text = if (source) item.utterance.sourceText else item.utterance.translatedText.orEmpty()
                if (text.isNotEmpty()) {
                    val speakerLabel = item.utterance.speakerLabel
                    if (source && speakerLabel != null) {
                        Text(
                            speakerLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = text,
                            style = if (source) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                            color = subtitleColor(item, source),
                            fontStyle = if (!source && item.mtState == MtUiState.Draft) FontStyle.Italic else FontStyle.Normal,
                            fontWeight = if (source && item.asrState == AsrUiState.Final) FontWeight.Medium else FontWeight.Normal,
                            modifier = Modifier.weight(1f),
                        )
                        if (source) {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                when {
                                    item.explainState == ExplainUiState.Pending -> CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    manualExplanationAvailable &&
                                        item.asrState == AsrUiState.Final &&
                                        item.explainState != ExplainUiState.Final -> IconButton(
                                            onClick = { onExplain(item.utterance.id) },
                                        ) {
                                            Icon(
                                                Icons.Default.Lightbulb,
                                                contentDescription = stringResource(R.string.explain_sentence),
                                            )
                                        }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun subtitleColor(item: SessionUtterance, source: Boolean): Color = when {
    source && item.asrState == AsrUiState.Partial -> MaterialTheme.colorScheme.onSurfaceVariant
    !source && item.mtState == MtUiState.Draft -> MaterialTheme.colorScheme.secondary
    else -> MaterialTheme.colorScheme.onSurface
}

@Composable
private fun ExplanationPane(
    items: List<SessionUtterance>,
    onClarify: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val explanations = items.filter { it.explainState == ExplainUiState.Final && !it.utterance.explanation.isNullOrBlank() }
    Column(modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.explanations), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (explanations.isEmpty()) item {
                Text(stringResource(R.string.no_explanation), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(explanations, key = { it.utterance.id }) { item -> ExplanationCard(item, onClarify) }
        }
    }
}

@Composable
private fun ExplanationCard(item: SessionUtterance, onClarify: (String, String) -> Unit) {
    var expanded by rememberSaveable(item.utterance.id) { mutableStateOf(true) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.utterance.explanation.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { expanded = !expanded }) {
                    Text(stringResource(if (expanded) R.string.collapse else R.string.expand))
                }
            }
            if (expanded && item.explainedTerms.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item.explainedTerms.forEach { term ->
                        SuggestionChip(onClick = {}, label = { Text("${term.term}: ${term.explanationZh}") })
                    }
                }
            }
            if (expanded) item.clarifyQuestions.forEach { question ->
                TextButton(onClick = { onClarify(item.utterance.id, question) }) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.clarify, question), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionControls(
    microphoneMode: MicrophoneMode,
    outputMode: SessionOutputMode,
    paused: Boolean,
    onMicrophoneMode: (MicrophoneMode) -> Unit,
    onOutputMode: (SessionOutputMode) -> Unit,
    onPaused: (Boolean) -> Unit,
    leAudioEnhancedAvailable: Boolean,
    meetingCaptureAvailable: Boolean,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
                item {
                    FilterChip(
                        selected = microphoneMode == MicrophoneMode.Phone,
                        onClick = { onMicrophoneMode(MicrophoneMode.Phone) },
                        label = { Text(stringResource(R.string.phone_microphone)) },
                        leadingIcon = { Icon(Icons.Default.Mic, null) },
                    )
                }
                item {
                    FilterChip(
                        selected = microphoneMode == MicrophoneMode.Headset,
                        onClick = { onMicrophoneMode(MicrophoneMode.Headset) },
                        label = { Text(stringResource(R.string.headset_microphone)) },
                        leadingIcon = { Icon(Icons.Default.HeadsetMic, null) },
                    )
                }
                if (leAudioEnhancedAvailable) item {
                    FilterChip(
                        selected = microphoneMode == MicrophoneMode.LeAudio,
                        onClick = { onMicrophoneMode(MicrophoneMode.LeAudio) },
                        label = { Text(stringResource(R.string.le_audio_microphone)) },
                        leadingIcon = { Icon(Icons.Default.GraphicEq, null) },
                    )
                }
                if (meetingCaptureAvailable) item {
                    FilterChip(
                        selected = microphoneMode == MicrophoneMode.Meeting,
                        onClick = { onMicrophoneMode(MicrophoneMode.Meeting) },
                        label = { Text(stringResource(R.string.meeting_capture)) },
                        leadingIcon = { Icon(Icons.Default.GraphicEq, null) },
                    )
                }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                OutputModeControl(outputMode, onOutputMode)
            }
            IconButton(
                onClick = { onPaused(!paused) },
                modifier = Modifier.testTag(PAUSE_BUTTON_TAG),
            ) {
                Icon(
                    if (paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                    stringResource(if (paused) R.string.resume_session else R.string.pause_session),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OutputModeControl(value: SessionOutputMode, onValue: (SessionOutputMode) -> Unit) {
    val options = SessionOutputMode.entries
    SingleChoiceSegmentedButtonRow {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = value == option,
                onClick = { onValue(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = { if (value == option) Icon(Icons.Default.GraphicEq, null, Modifier.size(16.dp)) },
                label = { Text(stringResource(option.labelRes), maxLines = 1) },
            )
        }
    }
}

private val SessionOutputMode.labelRes: Int get() = when (this) {
    SessionOutputMode.SubtitleOnly -> R.string.subtitle_only
    SessionOutputMode.TtsWithDuck -> R.string.tts_duck
    SessionOutputMode.TtsWithPause -> R.string.tts_pause
}

const val SOURCE_LIST_TAG = "source-subtitles"
const val TRANSLATION_LIST_TAG = "translation-subtitles"
const val PAUSE_BUTTON_TAG = "pause-session"
