package dev.akasha.feature.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.akasha.core.model.AudioProcessingMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    snapshot: DiagnosticsSnapshot,
    onBack: () -> Unit,
    onExport: () -> Unit,
    anonymousTelemetryEnabled: Boolean = false,
    anonymousTelemetryAvailable: Boolean = true,
    onAnonymousTelemetryChanged: (Boolean) -> Unit = {},
    audioProcessingMode: AudioProcessingMode = AudioProcessingMode.Auto,
    onAudioProcessingModeChanged: (AudioProcessingMode) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val rows = listOf(
        stringResource(R.string.asr_first_token_latency) to
            "${snapshot.asrFirstTokenP50Ms.ms()} / ${snapshot.asrFirstTokenP95Ms.ms()}",
        stringResource(R.string.translation_latency) to
            "${snapshot.translationP50Ms.ms()} / ${snapshot.translationP95Ms.ms()}",
        stringResource(R.string.dropped_frames) to snapshot.droppedFrames.toString(),
        stringResource(R.string.aec_ns) to "${snapshot.aecState} / ${snapshot.noiseSuppressionState}",
        stringResource(R.string.software_apm) to snapshot.softwareApmBackend.localizedBackend(),
        stringResource(R.string.software_apm_frames) to
            "${snapshot.softwareApmProcessedFrames} / ${snapshot.softwareApmBypassedFrames} / " +
            snapshot.softwareApmFailedFrames,
        stringResource(R.string.software_apm_latency) to
            snapshot.softwareApmMeanProcessingMicros.microseconds(),
        stringResource(R.string.audio_route) to snapshot.route,
        stringResource(R.string.bluetooth_device) to (snapshot.bluetoothDevice ?: stringResource(R.string.none)),
        stringResource(R.string.network_state) to snapshot.networkState,
        stringResource(R.string.network_rtt) to snapshot.networkRttMs.ms(),
        stringResource(R.string.thermal_state) to snapshot.thermalState,
        stringResource(R.string.model_version) to snapshot.modelVersion,
    )
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.diagnostics_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = onExport) {
                        Icon(Icons.Default.Download, stringResource(R.string.export_diagnostics))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp)) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.audio_processing_mode))
                    val modes = AudioProcessingMode.entries
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        modes.forEachIndexed { index, mode ->
                            SegmentedButton(
                                selected = audioProcessingMode == mode,
                                onClick = { onAudioProcessingModeChanged(mode) },
                                shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                            ) {
                                Text(mode.label())
                            }
                        }
                    }
                }
                HorizontalDivider()
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.anonymous_telemetry))
                        Text(
                            stringResource(
                                if (anonymousTelemetryAvailable) R.string.anonymous_telemetry_summary
                                else R.string.anonymous_telemetry_unavailable,
                            ),
                        )
                    }
                    Switch(
                        checked = anonymousTelemetryEnabled && anonymousTelemetryAvailable,
                        onCheckedChange = onAnonymousTelemetryChanged,
                        enabled = anonymousTelemetryAvailable,
                    )
                }
                HorizontalDivider()
            }
            items(rows) { (label, value) ->
                Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(label)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { Text(value) }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun Long?.ms(): String = this?.let { stringResource(R.string.milliseconds, it) }
    ?: stringResource(R.string.no_samples)

@Composable
private fun Long?.microseconds(): String = this?.let { stringResource(R.string.microseconds, it) }
    ?: stringResource(R.string.no_samples)

@Composable
private fun AudioProcessingMode.label(): String = stringResource(
    when (this) {
        AudioProcessingMode.Auto -> R.string.audio_processing_auto
        AudioProcessingMode.System -> R.string.audio_processing_system
        AudioProcessingMode.Rnnoise -> R.string.audio_processing_rnnoise
    },
)

@Composable
private fun String.localizedBackend(): String = stringResource(
    when (this) {
        "RNNOISE" -> R.string.software_apm_rnnoise
        "UNAVAILABLE" -> R.string.software_apm_unavailable
        else -> R.string.software_apm_bypassed
    },
)
