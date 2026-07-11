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
    val softwareApmBackend: String = "BYPASSED",
    val softwareApmProcessedFrames: Long = 0,
    val softwareApmBypassedFrames: Long = 0,
    val softwareApmFailedFrames: Long = 0,
    val softwareApmMeanProcessingMicros: Long? = null,
    val route: String = "Phone speaker",
    val bluetoothDevice: String? = null,
    val networkState: String = "Unknown",
    val networkRttMs: Long? = null,
    val thermalState: String = "Normal",
    val modelVersion: String = "Not loaded",
)

/** Fixed wire-safe failure categories; callers cannot attach provider IDs or message text. */
enum class AnonymousErrorCode(val wireName: String) {
    AsrProvider("asr_provider"),
    TranslationDropped("translation_dropped"),
    TranslationUnavailable("translation_unavailable"),
    Explanation("explanation"),
    TtsProvider("tts_provider"),
    TtsRequest("tts_request"),
    TtsPlayback("tts_playback"),
    AudioRoute("audio_route"),
}

/** Aggregated-only anonymous telemetry. No text fields are representable here. */
data class AnonymousTelemetryPayload(
    val asrFirstTokenP50Ms: Long?,
    val asrFirstTokenP95Ms: Long?,
    val translationP50Ms: Long?,
    val translationP95Ms: Long?,
    val droppedFrames: Long,
    val errorCounts: Map<AnonymousErrorCode, Long>,
) {
    init {
        require(
            listOfNotNull(
                asrFirstTokenP50Ms,
                asrFirstTokenP95Ms,
                translationP50Ms,
                translationP95Ms,
            ).all { it >= 0 },
        )
        require(droppedFrames >= 0)
        require(errorCounts.values.all { it >= 0 })
    }
}

fun DiagnosticsSnapshot.toAnonymousPayload(errorCounts: Map<AnonymousErrorCode, Long>) = AnonymousTelemetryPayload(
    asrFirstTokenP50Ms,
    asrFirstTokenP95Ms,
    translationP50Ms,
    translationP95Ms,
    droppedFrames,
    errorCounts.toMap(),
)
