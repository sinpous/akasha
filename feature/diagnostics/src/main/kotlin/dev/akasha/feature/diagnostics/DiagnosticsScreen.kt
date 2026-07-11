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
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    snapshot: DiagnosticsSnapshot,
    onBack: () -> Unit,
    onExport: () -> Unit,
    anonymousTelemetryEnabled: Boolean = false,
    onAnonymousTelemetryChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val rows = listOf(
        "ASR first token P50 / P95" to "${snapshot.asrFirstTokenP50Ms.ms()} / ${snapshot.asrFirstTokenP95Ms.ms()}",
        "Translation P50 / P95" to "${snapshot.translationP50Ms.ms()} / ${snapshot.translationP95Ms.ms()}",
        "Dropped frames" to snapshot.droppedFrames.toString(),
        "AEC / NS" to "${snapshot.aecState} / ${snapshot.noiseSuppressionState}",
        "Audio route" to snapshot.route,
        "Bluetooth device" to (snapshot.bluetoothDevice ?: "None"),
        "Network state" to snapshot.networkState,
        "Network RTT" to snapshot.networkRttMs.ms(),
        "Thermal state" to snapshot.thermalState,
        "Model version" to snapshot.modelVersion,
    )
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Diagnostics") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { IconButton(onClick = onExport) { Icon(Icons.Default.Download, "Export diagnostics") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp)) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Anonymous telemetry")
                        Text("Aggregated latency and error counts only")
                    }
                    Switch(checked = anonymousTelemetryEnabled, onCheckedChange = onAnonymousTelemetryChanged)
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

private fun Long?.ms(): String = this?.let { "$it ms" } ?: "No samples"
