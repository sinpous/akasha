package dev.akasha.feature.diagnostics

/** Immutable values rendered by the local diagnostics page. */
data class DiagnosticsSnapshot(
    val asrFirstTokenP50Ms: Long? = null,
    val asrFirstTokenP95Ms: Long? = null,
    val translationP50Ms: Long? = null,
    val translationP95Ms: Long? = null,
    val droppedFrames: Long = 0,
    val aecState: String = "Unknown",
    val noiseSuppressionState: String = "Unknown",
    val route: String = "Phone speaker",
    val bluetoothDevice: String? = null,
    val networkState: String = "Unknown",
    val networkRttMs: Long? = null,
    val thermalState: String = "Normal",
    val modelVersion: String = "Not loaded",
)

/** Aggregated-only anonymous telemetry. No text fields are representable here. */
data class AnonymousTelemetryPayload(
    val asrFirstTokenP50Ms: Long?,
    val asrFirstTokenP95Ms: Long?,
    val translationP50Ms: Long?,
    val translationP95Ms: Long?,
    val droppedFrames: Long,
    val errorCounts: Map<String, Long>,
)

fun DiagnosticsSnapshot.toAnonymousPayload(errorCounts: Map<String, Long>) = AnonymousTelemetryPayload(
    asrFirstTokenP50Ms,
    asrFirstTokenP95Ms,
    translationP50Ms,
    translationP95Ms,
    droppedFrames,
    errorCounts.toMap(),
)
