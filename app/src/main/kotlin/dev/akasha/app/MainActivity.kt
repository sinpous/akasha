package dev.akasha.app

import android.os.Bundle
import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.lifecycle.lifecycleScope
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import dev.akasha.core.common.NetworkAccessPolicy
import dev.akasha.core.common.SafeLog
import dev.akasha.core.datastore.DataStoreSettingsRepository
import dev.akasha.core.datastore.EncryptedApiKeyStore
import dev.akasha.core.datastore.ProviderProbe
import dev.akasha.core.database.RoomSessionSnapshotStore
import dev.akasha.audio.route.LeAudioCapabilityDetector
import dev.akasha.audio.capture.PlaybackCaptureSource
import dev.akasha.feature.settings.SettingsScreen
import dev.akasha.feature.diagnostics.DiagnosticsReporter
import dev.akasha.feature.diagnostics.DiagnosticsScreen
import dev.akasha.feature.diagnostics.DiagnosticsSnapshot
import dev.akasha.feature.session.MicrophoneMode
import dev.akasha.feature.session.SessionOutputMode
import dev.akasha.feature.session.SessionScreen
import dev.akasha.engine.pipeline.SessionUiState
import okhttp3.OkHttpClient
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val apiKeyStore by lazy { EncryptedApiKeyStore.create(applicationContext) }
    private val settingsRepository by lazy {
        DataStoreSettingsRepository.create(applicationContext, apiKeyStore)
    }
    private val providerProbe by lazy { ProviderProbe(OkHttpClient(), apiKeyStore) }
    private val sessionStore by lazy { RoomSessionSnapshotStore.create(applicationContext) }
    private val leAudioDetector by lazy { LeAudioCapabilityDetector(applicationContext) }
    private var meetingCaptureSource: PlaybackCaptureSource? = null
    private val diagnosticsReporter by lazy {
        DiagnosticsReporter(java.io.File(filesDir, "diagnostics/events.log"))
    }
    private var pendingExport: String? = null
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val content = pendingExport
        pendingExport = null
        if (uri != null && content != null) contentResolver.openOutputStream(uri)?.use {
            it.write(content.toByteArray())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SafeLog.initialize(!BuildConfig.DEBUG)
        setContent {
            MaterialTheme {
                Surface {
                    var settingsVisible by remember { mutableStateOf(false) }
                    var diagnosticsVisible by remember { mutableStateOf(false) }
                    var microphone by remember { mutableStateOf(MicrophoneMode.Phone) }
                    val projectionManager = remember { getSystemService(MediaProjectionManager::class.java) }
                    val meetingLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                        val data = result.data
                        if (result.resultCode == Activity.RESULT_OK && data != null) {
                            meetingCaptureSource?.close()
                            meetingCaptureSource = PlaybackCaptureSource(
                                projectionManager.getMediaProjection(result.resultCode, data),
                            )
                            microphone = MicrophoneMode.Meeting
                        } else {
                            microphone = MicrophoneMode.Phone
                            Toast.makeText(this@MainActivity, dev.akasha.feature.session.R.string.meeting_capture_denied, Toast.LENGTH_LONG).show()
                        }
                    }
                    val routing by settingsRepository.observeRoutingPolicy().collectAsState(initial = null)
                    LaunchedEffect(routing?.offlineOnly) {
                        NetworkAccessPolicy.offlineOnly = routing?.offlineOnly ?: false
                    }
                    val privacyPrefs = remember { getSharedPreferences("privacy", MODE_PRIVATE) }
                    var anonymousTelemetry by remember {
                        mutableStateOf(privacyPrefs.getBoolean("anonymous_telemetry", false))
                    }
                    var showPrivacyNotice by remember {
                        mutableStateOf(!privacyPrefs.getBoolean("third_party_notice_acknowledged", false))
                    }
                    if (diagnosticsVisible) {
                        BackHandler { diagnosticsVisible = false }
                        DiagnosticsScreen(
                            snapshot = DiagnosticsSnapshot(),
                            onBack = { diagnosticsVisible = false },
                            onExport = {
                                pendingExport = diagnosticsReporter.export()
                                exportLauncher.launch("akasha-diagnostics.log")
                            },
                            anonymousTelemetryEnabled = anonymousTelemetry,
                            onAnonymousTelemetryChanged = {
                                anonymousTelemetry = it
                                privacyPrefs.edit().putBoolean("anonymous_telemetry", it).apply()
                            },
                        )
                    } else if (settingsVisible) {
                        BackHandler { settingsVisible = false }
                        SettingsScreen(
                            repository = settingsRepository,
                            probe = providerProbe,
                            onDeleteSessions = { sessionStore.deleteAll() },
                            onExportSessions = {
                                lifecycleScope.launch {
                                    pendingExport = sessionStore.exportJson()
                                    exportLauncher.launch("akasha-session.json")
                                }
                            },
                        )
                    } else {
                        var output by remember { mutableStateOf(SessionOutputMode.SubtitleOnly) }
                        var paused by remember { mutableStateOf(false) }
                        SessionScreen(
                            state = SessionUiState(),
                            microphoneMode = microphone,
                            outputMode = output,
                            paused = paused,
                            onMicrophoneMode = {
                                if (it == MicrophoneMode.Meeting) {
                                    meetingLauncher.launch(projectionManager.createScreenCaptureIntent())
                                } else {
                                    if (microphone == MicrophoneMode.Meeting) meetingCaptureSource?.close()
                                    microphone = it
                                }
                            },
                            onOutputMode = { output = it },
                            onPaused = { paused = it },
                            onClarify = { _, _ -> Unit },
                            onSettings = { settingsVisible = true },
                            onDiagnostics = {
                                diagnosticsReporter.record("diagnostics_opened")
                                diagnosticsVisible = true
                            },
                            leAudioEnhancedAvailable = leAudioDetector.isSupported(),
                            meetingCaptureAvailable = true,
                        )
                    }
                    if (showPrivacyNotice) {
                        AlertDialog(
                            onDismissRequest = {},
                            title = { Text("数据处理说明") },
                            text = { Text("使用在线服务时，脱敏后的文本会发送到你配置的第三方服务商。Akasha 不控制第三方如何保存或处理这些数据；如需完全离线，请在路由设置中启用‘仅离线’。原始音频不会保存。") },
                            confirmButton = {
                                TextButton(onClick = {
                                    privacyPrefs.edit().putBoolean("third_party_notice_acknowledged", true).apply()
                                    showPrivacyNotice = false
                                }) { Text("我已了解") }
                            },
                        )
                    }
                }
            }
        }
    }
}
