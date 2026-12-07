package dev.akasha.app

import android.Manifest
import android.os.Bundle
import android.os.Build
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.os.IBinder
import android.os.PowerManager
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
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
import dev.akasha.audio.route.AndroidCommunicationRoutePlatform
import dev.akasha.audio.route.AudioRouteState
import dev.akasha.audio.route.BluetoothRouteManager
import dev.akasha.audio.route.RouteDiagnostics
import dev.akasha.audio.route.RouteMode
import dev.akasha.audio.route.RouteNotifier
import dev.akasha.audio.capture.AudioCaptureService
import dev.akasha.audio.capture.CaptureSessionState
import dev.akasha.audio.capture.CaptureSourceMode
import dev.akasha.audio.capture.AudioEffectState
import dev.akasha.audio.player.AndroidAudioTrackBackend
import dev.akasha.audio.player.AndroidPlaybackFocus
import dev.akasha.audio.player.OutputMode
import dev.akasha.audio.player.TtsPlaybackController
import dev.akasha.audio.player.TtsPlaybackReporter
import dev.akasha.feature.settings.SettingsScreen
import dev.akasha.feature.settings.TerminologyUiEntry
import dev.akasha.feature.diagnostics.DiagnosticsReporter
import dev.akasha.feature.diagnostics.DiagnosticsScreen
import dev.akasha.feature.diagnostics.DiagnosticsSnapshot
import dev.akasha.feature.diagnostics.AnonymousErrorCode
import dev.akasha.feature.session.MicrophoneMode
import dev.akasha.feature.session.OverlayPermission
import dev.akasha.feature.session.SessionOutputMode
import dev.akasha.feature.session.SessionScreen
import dev.akasha.feature.session.SubtitleOverlayService
import dev.akasha.engine.pipeline.SessionUiState
import dev.akasha.engine.pipeline.MtUiState
import dev.akasha.engine.pipeline.PipelineFailureReporter
import dev.akasha.engine.translation.GlossaryEntry
import dev.akasha.engine.translation.TerminologyRepository
import dev.akasha.core.model.AudioProcessingMode
import dev.akasha.core.model.VoiceSpec
import dev.akasha.provider.systemtts.SystemTtsProvider
import dev.akasha.provider.localasr.LocalAsrModelController
import okhttp3.OkHttpClient
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

class MainActivity : ComponentActivity() {
    private val apiKeyStore by lazy { EncryptedApiKeyStore.create(applicationContext) }
    private val settingsRepository by lazy {
        DataStoreSettingsRepository.create(applicationContext, apiKeyStore)
    }
    private val debugCleartextHosts: Set<String>
        get() = if (BuildConfig.DEBUG) setOf(DEBUG_TEST_API_HOST) else emptySet()
    private val connectivityManager by lazy { getSystemService(ConnectivityManager::class.java) }
    private val providerProbe by lazy {
        ProviderProbe(
            OkHttpClient(),
            apiKeyStore,
            debugCleartextHosts,
            networkAvailable = { connectivityManager.activeNetwork != null },
            s2sWarmUp = { url, key, model -> bidirectionalRuntime.warmUpS2s(url, key, model) },
        )
    }
    private val sessionStore by lazy { RoomSessionSnapshotStore.create(applicationContext) }
    private val localTranslator by lazy { AndroidLocalMachineTranslator(applicationContext) }
    private val localAsrModels by lazy { LocalAsrModelController.create(applicationContext) }
    private val terminologyRepository by lazy {
        TerminologyRepository(File(noBackupFilesDir, "terminology/glossary.json"))
    }
    private val terminologyEntries = MutableStateFlow<List<GlossaryEntry>>(emptyList())
    private val glossarySyncCredentialConfigured = MutableStateFlow(false)
    private val glossarySyncSource by lazy {
        PinnedGlossarySyncSource.createOrNull(
            BuildConfig.GLOSSARY_SYNC_ENDPOINT,
            BuildConfig.GLOSSARY_SYNC_CERTIFICATE_PIN,
            credentialProvider = { apiKeyStore.get(GLOSSARY_SYNC_CREDENTIAL_REF) },
        )
    }
    private val telemetryController by lazy {
        AnonymousTelemetryController(
            AnonymousTelemetryUploader.createOrNull(
                BuildConfig.ANONYMOUS_TELEMETRY_ENDPOINT,
                BuildConfig.ANONYMOUS_TELEMETRY_CERTIFICATE_PIN,
            ),
        )
    }
    private val sessionRuntime by lazy {
        AppSessionRuntime(
            applicationContext,
            settingsRepository,
            sessionStore,
            localTranslator,
            failureReporter = PipelineFailureReporter {
                telemetryController.record(it.toAnonymousErrorCode())
            },
            terminologyEntries = terminologyEntries,
            localAsrInstaller = localAsrModels,
            allowedCleartextHosts = debugCleartextHosts,
        )
    }
    private val systemTts by lazy { SystemTtsProvider(applicationContext) }
    private val playbackController by lazy {
        TtsPlaybackController(
            systemTts,
            AndroidAudioTrackBackend(),
            AndroidPlaybackFocus(applicationContext),
            reporter = object : TtsPlaybackReporter {
                override fun onProviderFailure(providerId: String, error: Throwable) {
                    diagnosticsReporter.record("tts_provider_failure:$providerId:${error.javaClass.simpleName}")
                    telemetryController.record(AnonymousErrorCode.TtsProvider)
                }

                override fun onRequestFailure(forced: Boolean) {
                    diagnosticsReporter.record("tts_request_failure")
                    telemetryController.record(AnonymousErrorCode.TtsRequest)
                    if (forced) showTtsUnavailable()
                }

                override fun onPlaybackFailure(forced: Boolean, error: Throwable?) {
                    diagnosticsReporter.record(
                        "tts_playback_failure:${error?.javaClass?.simpleName ?: "focus_denied"}",
                    )
                    telemetryController.record(AnonymousErrorCode.TtsPlayback)
                    if (forced) showTtsUnavailable()
                }
            },
        )
    }
    private val ttsRouter by lazy {
        AppTtsRouter(
            applicationContext,
            settingsRepository,
            playbackController,
            systemTts,
            allowedCleartextHosts = debugCleartextHosts,
        )
    }
    private val handledTranslations = mutableSetOf<String>()
    private val bidirectionalRuntimeLazy = lazy {
        AppBidirectionalRuntime(
            settingsRepository,
            deviceId = android.provider.Settings.Secure
                .getString(contentResolver, android.provider.Settings.Secure.ANDROID_ID).orEmpty(),
            allowedCleartextHosts = debugCleartextHosts,
        )
    }
    private val bidirectionalRuntime by bidirectionalRuntimeLazy
    private val leAudioDetector by lazy { LeAudioCapabilityDetector(applicationContext) }
    private val bluetoothRouteManager by lazy {
        BluetoothRouteManager(
            AndroidCommunicationRoutePlatform(applicationContext),
            diagnostics = RouteDiagnostics { event ->
                diagnosticsReporter.record("audio_route:${event.operation}:${event.reason}")
                telemetryController.record(AnonymousErrorCode.AudioRoute)
            },
            notifier = RouteNotifier {
                runOnUiThread {
                    Toast.makeText(this, R.string.headset_microphone_fallback, Toast.LENGTH_LONG).show()
                }
            },
        )
    }
    private val captureState = MutableStateFlow<CaptureSessionState>(CaptureSessionState.Idle)
    private val captureSourceMode = MutableStateFlow(CaptureSourceMode.Microphone)
    private val audioProcessingMode = MutableStateFlow(AudioProcessingMode.Auto)
    private var captureStateJob: Job? = null
    private var captureSourceModeJob: Job? = null
    private var audioProcessingModeJob: Job? = null
    private var captureBinder: AudioCaptureService.CaptureBinder? = null
    private var captureBound = false
    private val captureConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? AudioCaptureService.CaptureBinder ?: return
            captureBinder = binder
            captureBound = true
            captureStateJob?.cancel()
            captureStateJob = lifecycleScope.launch { binder.state.collect { captureState.value = it } }
            captureSourceModeJob?.cancel()
            captureSourceModeJob = lifecycleScope.launch {
                binder.sourceMode.collect { captureSourceMode.value = it }
            }
            audioProcessingModeJob?.cancel()
            audioProcessingModeJob = lifecycleScope.launch {
                binder.audioProcessingMode.collect { audioProcessingMode.value = it }
            }
            sessionRuntime.attach(binder.audio)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            captureBound = false
            captureStateJob?.cancel()
            captureStateJob = null
            captureSourceModeJob?.cancel()
            captureSourceModeJob = null
            audioProcessingModeJob?.cancel()
            audioProcessingModeJob = null
            captureState.value = CaptureSessionState.Idle
            captureBinder = null
        }
    }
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
        ttsRouter.start()
        lifecycleScope.launch { terminologyEntries.value = terminologyRepository.entries() }
        glossarySyncCredentialConfigured.value = apiKeyStore.get(GLOSSARY_SYNC_CREDENTIAL_REF) != null
        setContent {
            MaterialTheme {
                Surface {
                    var settingsVisible by remember { mutableStateOf(false) }
                    var diagnosticsVisible by remember { mutableStateOf(false) }
                    var pairingVisible by remember { mutableStateOf(false) }
                    var pairingPage by remember { mutableStateOf(dev.akasha.feature.pairing.PairingMode.PICK) }
                    var diagnosticsSnapshot by remember { mutableStateOf(DiagnosticsSnapshot()) }
                    var microphone by remember { mutableStateOf(MicrophoneMode.Phone) }
                    var pendingBluetoothMode by remember { mutableStateOf(MicrophoneMode.Headset) }
                    var overlayEnabled by rememberSaveable { mutableStateOf(false) }
                    val audioRouteState by bluetoothRouteManager.state.collectAsState()
                    val activeCaptureState by captureState.collectAsState()
                    val activeCaptureSource by captureSourceMode.collectAsState()
                    val activeAudioProcessingMode by audioProcessingMode.collectAsState()
                    val sessionState by sessionRuntime.state.collectAsState()
                    val runtimeDiagnostics by sessionRuntime.diagnostics.collectAsState()
                    val localAsrModelState by localAsrModels.state.collectAsState()
                    val localTranslationModelState by localTranslator.modelState.collectAsState()
                    val notificationPermission = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        if (granted) AudioCaptureService.refreshNotification(this@MainActivity)
                    }
                    val microphonePermission = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        if (granted) {
                            AudioCaptureService.startCapture(this@MainActivity, fromForeground = true)
                            bindCaptureService()
                            if (Build.VERSION.SDK_INT >= 33 &&
                                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        } else {
                            Toast.makeText(
                                this@MainActivity,
                                dev.akasha.audio.capture.R.string.microphone_permission_required,
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                    val bluetoothPermission = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        if (granted) {
                            microphone = pendingBluetoothMode
                            bluetoothRouteManager.select(RouteMode.HeadsetMic)
                        } else {
                            microphone = MicrophoneMode.Phone
                            bluetoothRouteManager.select(RouteMode.PhoneMic)
                        }
                    }
                    val projectionManager = remember { getSystemService(MediaProjectionManager::class.java) }
                    val meetingLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                        val data = result.data
                        if (result.resultCode == Activity.RESULT_OK && data != null) {
                            AudioCaptureService.usePlaybackCapture(this@MainActivity, result.resultCode, data)
                            microphone = MicrophoneMode.Meeting
                        } else {
                            microphone = MicrophoneMode.Phone
                            Toast.makeText(this@MainActivity, dev.akasha.feature.session.R.string.meeting_capture_denied, Toast.LENGTH_LONG).show()
                        }
                    }
                    val overlayPermissionLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.StartActivityForResult(),
                    ) {
                        overlayEnabled = OverlayPermission.canDraw(this@MainActivity)
                    }
                    val routing by settingsRepository.observeRoutingPolicy().collectAsState(initial = null)
                    val activeTerminology by terminologyEntries.collectAsState()
                    val syncCredentialConfigured by glossarySyncCredentialConfigured.collectAsState()
                    LaunchedEffect(routing?.offlineOnly) {
                        NetworkAccessPolicy.offlineOnly = routing?.offlineOnly ?: false
                    }
                    val privacyPrefs = remember { getSharedPreferences("privacy", MODE_PRIVATE) }
                    val telemetryAvailable = telemetryController.available
                    var anonymousTelemetry by remember {
                        mutableStateOf(
                            telemetryAvailable && privacyPrefs.getBoolean("anonymous_telemetry", false),
                        )
                    }
                    val latestRuntimeDiagnostics = rememberUpdatedState(runtimeDiagnostics)
                    LaunchedEffect(anonymousTelemetry, telemetryAvailable, routing?.offlineOnly) {
                        val canUpload = canUploadAnonymousTelemetry(
                            anonymousTelemetry,
                            telemetryAvailable,
                            routing?.offlineOnly,
                        )
                        if (!canUpload) return@LaunchedEffect
                        while (true) {
                            val current = latestRuntimeDiagnostics.value
                            telemetryController.uploadIfEnabled(
                                enabled = true,
                                snapshot = DiagnosticsSnapshot(
                                    asrFirstTokenP50Ms = current.asrFirstResultP50Ms,
                                    asrFirstTokenP95Ms = current.asrFirstResultP95Ms,
                                    translationP50Ms = current.translationP50Ms,
                                    translationP95Ms = current.translationP95Ms,
                                    droppedFrames = captureBinder?.droppedChunks?.value ?: 0,
                                ),
                            )
                            delay(TELEMETRY_INTERVAL_MS)
                        }
                    }
                    var showPrivacyNotice by remember {
                        mutableStateOf(!privacyPrefs.getBoolean(PRIVACY_NOTICE_ACK_V2, false))
                    }
                    LaunchedEffect(showPrivacyNotice) {
                        if (!showPrivacyNotice && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                        } else if (!showPrivacyNotice && activeCaptureState == CaptureSessionState.Idle) {
                            AudioCaptureService.startCapture(this@MainActivity, fromForeground = true)
                            if (Build.VERSION.SDK_INT >= 33 &&
                                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                    }
                    LaunchedEffect(audioRouteState, activeCaptureSource) {
                        if (activeCaptureSource != CaptureSourceMode.Playback) {
                            when (audioRouteState) {
                                AudioRouteState.PhoneMic, is AudioRouteState.Fallback -> microphone = MicrophoneMode.Phone
                                is AudioRouteState.HeadsetMicActive -> if (microphone == MicrophoneMode.Phone) {
                                    microphone = MicrophoneMode.Headset
                                }
                                is AudioRouteState.HeadsetMicRequested, is AudioRouteState.Paused -> Unit
                            }
                        }
                    }
                    LaunchedEffect(activeCaptureSource) {
                        if (activeCaptureSource == CaptureSourceMode.Playback) {
                            microphone = MicrophoneMode.Meeting
                        } else if (microphone == MicrophoneMode.Meeting) {
                            microphone = when (audioRouteState) {
                                is AudioRouteState.HeadsetMicActive -> MicrophoneMode.Headset
                                else -> MicrophoneMode.Phone
                            }
                        }
                    }
                    val latestOverlayText = sessionState.utterances
                        .lastOrNull { !it.utterance.translatedText.isNullOrBlank() }
                        ?.utterance?.translatedText.orEmpty()
                    LaunchedEffect(overlayEnabled, latestOverlayText) {
                        if (overlayEnabled && latestOverlayText.isNotBlank()) {
                            if (OverlayPermission.canDraw(this@MainActivity)) {
                                SubtitleOverlayService.show(this@MainActivity, latestOverlayText)
                            } else {
                                overlayEnabled = false
                            }
                        }
                    }
                    val latestCompleted = sessionState.utterances.lastOrNull {
                        it.mtState == MtUiState.Final && !it.utterance.translatedText.isNullOrBlank()
                    }
                    LaunchedEffect(latestCompleted?.utterance?.id, latestCompleted?.utterance?.translatedText) {
                        latestCompleted?.utterance?.let { utterance ->
                            AudioCaptureService.updateSubtitle(
                                this@MainActivity,
                                utterance.sourceText,
                                utterance.translatedText.orEmpty(),
                            )
                        }
                    }
                    LaunchedEffect(diagnosticsVisible, audioRouteState, runtimeDiagnostics) {
                        while (diagnosticsVisible) {
                            val effects = captureBinder?.effectState?.value ?: AudioEffectState()
                            val softwareApm = captureBinder?.softwareApmDiagnostics
                            val routeName = when (audioRouteState) {
                                AudioRouteState.PhoneMic -> getString(R.string.diagnostics_route_phone)
                                is AudioRouteState.HeadsetMicRequested -> getString(R.string.diagnostics_route_switching)
                                is AudioRouteState.HeadsetMicActive -> getString(R.string.diagnostics_route_headset)
                                is AudioRouteState.Fallback -> getString(R.string.diagnostics_route_fallback)
                                is AudioRouteState.Paused -> getString(R.string.diagnostics_route_paused)
                            }
                            diagnosticsSnapshot = DiagnosticsSnapshot(
                                asrFirstTokenP50Ms = runtimeDiagnostics.asrFirstResultP50Ms,
                                asrFirstTokenP95Ms = runtimeDiagnostics.asrFirstResultP95Ms,
                                translationP50Ms = runtimeDiagnostics.translationP50Ms,
                                translationP95Ms = runtimeDiagnostics.translationP95Ms,
                                droppedFrames = captureBinder?.droppedChunks?.value ?: 0,
                                aecState = effects.aec.name,
                                noiseSuppressionState = effects.noiseSuppressor.name,
                                softwareApmBackend = softwareApm?.backend?.name ?: "BYPASSED",
                                softwareApmProcessedFrames = softwareApm?.processedFrames ?: 0,
                                softwareApmBypassedFrames = softwareApm?.bypassedFrames ?: 0,
                                softwareApmFailedFrames = softwareApm?.failedFrames ?: 0,
                                softwareApmMeanProcessingMicros = softwareApm
                                    ?.takeIf { it.processedFrames > 0 }
                                    ?.meanProcessingNanos
                                    ?.div(1_000),
                                route = routeName,
                                bluetoothDevice = (audioRouteState as? AudioRouteState.HeadsetMicActive)?.deviceName,
                                networkState = networkQualityLabel(runtimeDiagnostics.networkQuality),
                                networkRttMs = runtimeDiagnostics.networkRttMs,
                                thermalState = thermalStateLabel(),
                                modelVersion = runtimeDiagnostics.asrModelVersion
                                    ?: getString(R.string.diagnostics_model_not_configured),
                            )
                            delay(1_000)
                        }
                    }
                    if (diagnosticsVisible) {
                        BackHandler { diagnosticsVisible = false }
                        DiagnosticsScreen(
                            snapshot = diagnosticsSnapshot,
                            onBack = { diagnosticsVisible = false },
                            onExport = {
                                pendingExport = diagnosticsReporter.export()
                                exportLauncher.launch("akasha-diagnostics.log")
                            },
                            anonymousTelemetryEnabled = anonymousTelemetry,
                            anonymousTelemetryAvailable = telemetryAvailable,
                            audioProcessingMode = activeAudioProcessingMode,
                            onAudioProcessingModeChanged = { mode ->
                                captureBinder?.setAudioProcessingMode(mode)
                            },
                            onAnonymousTelemetryChanged = {
                                val enabled = it && telemetryAvailable
                                anonymousTelemetry = enabled
                                privacyPrefs.edit().putBoolean("anonymous_telemetry", enabled).apply()
                            },
                        )
                    } else if (pairingVisible) {
                        val bidirectional by bidirectionalRuntime.state.collectAsState()
                        BackHandler {
                            bidirectionalRuntime.stop()
                            pairingVisible = false
                        }
                        val pairingMode = when (bidirectional.phase) {
                            BidirectionalRuntimePhase.Hosting ->
                                dev.akasha.feature.pairing.PairingMode.HOST
                            BidirectionalRuntimePhase.Joining ->
                                dev.akasha.feature.pairing.PairingMode.CONNECTING
                            BidirectionalRuntimePhase.InSession ->
                                dev.akasha.feature.pairing.PairingMode.CONNECTED
                            BidirectionalRuntimePhase.Failed ->
                                dev.akasha.feature.pairing.PairingMode.FAILED
                            BidirectionalRuntimePhase.Idle -> pairingPage
                        }
                        dev.akasha.feature.pairing.PairingScreen(
                            state = dev.akasha.feature.pairing.PairingUiState(
                                mode = pairingMode,
                                hostQr = bidirectional.qrBitmap,
                                hostUri = bidirectional.qrUri,
                                message = bidirectional.error?.let {
                                    getString(
                                        when (it) {
                                            BidirectionalError.NoConfig -> R.string.pairing_error_no_config
                                            BidirectionalError.InvalidToken -> R.string.pairing_error_invalid_token
                                            BidirectionalError.NoAddress -> R.string.pairing_error_no_address
                                            BidirectionalError.Link -> R.string.pairing_error_link
                                        },
                                    )
                                },
                            ),
                            session = bidirectional.session,
                            onHostRequested = {
                                val audio = captureBinder?.audio
                                if (audio == null) {
                                    Toast.makeText(
                                        this,
                                        R.string.pairing_error_no_capture,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    pairingPage = dev.akasha.feature.pairing.PairingMode.HOST
                                    bidirectionalRuntime.startHost(audio)
                                }
                            },
                            onJoinRequested = { uri ->
                                captureBinder?.audio?.let { bidirectionalRuntime.startJoin(it, uri) }
                            },
                            onJoinModeRequested = {
                                pairingPage = dev.akasha.feature.pairing.PairingMode.JOIN
                            },
                            onTurnRequest = bidirectionalRuntime::requestTurn,
                            onTurnRelease = bidirectionalRuntime::releaseTurn,
                            onCancel = {
                                if (bidirectional.phase == BidirectionalRuntimePhase.Idle &&
                                    pairingPage == dev.akasha.feature.pairing.PairingMode.PICK
                                ) {
                                    pairingVisible = false
                                } else {
                                    bidirectionalRuntime.stop()
                                    pairingPage = dev.akasha.feature.pairing.PairingMode.PICK
                                }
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
                            allowedCleartextHosts = debugCleartextHosts,
                            localAsrModelState = localAsrModelState,
                            localTranslationModelState = localTranslationModelState,
                            terminologyEntries = activeTerminology.map { entry ->
                                TerminologyUiEntry(entry.source, entry.target)
                            },
                            terminologySyncAvailable = glossarySyncSource != null,
                            terminologySyncAllowed = routing?.offlineOnly == false,
                            terminologySyncCredentialConfigured = syncCredentialConfigured,
                            onSaveTerminology = ::saveTerminology,
                            onDeleteTerminology = ::deleteTerminology,
                            onSyncTerminology = ::syncTerminology,
                            onSaveTerminologySyncCredential = ::saveTerminologySyncCredential,
                            onPrepareLocalAsrModel = { localAsrModels.prepare() },
                            onManageLocalTranslationModel = {
                                if (!localTranslator.openModelSettings()) {
                                    Toast.makeText(
                                        this@MainActivity,
                                        R.string.local_translation_settings_unavailable,
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            },
                        )
                    } else {
                        var output by remember { mutableStateOf(SessionOutputMode.SubtitleOnly) }
                        LaunchedEffect(output, sessionState.utterances) {
                            playbackController.setMode(output.toPlaybackMode())
                            sessionState.utterances
                                .filter { it.mtState == MtUiState.Final && !it.utterance.translatedText.isNullOrBlank() }
                                .forEach { item ->
                                    if (handledTranslations.add(item.utterance.id) && output != SessionOutputMode.SubtitleOnly) {
                                        playbackController.speak(
                                            checkNotNull(item.utterance.translatedText),
                                            DEFAULT_ENGLISH_VOICE,
                                        )
                                    }
                                }
                        }
                        SessionScreen(
                            state = sessionState,
                            microphoneMode = microphone,
                            outputMode = output,
                            paused = activeCaptureState is CaptureSessionState.Paused,
                            onMicrophoneMode = {
                                if (it == MicrophoneMode.Meeting) {
                                    bluetoothRouteManager.select(RouteMode.PhoneMic)
                                    meetingLauncher.launch(projectionManager.createScreenCaptureIntent())
                                } else if (it == MicrophoneMode.Phone) {
                                    if (microphone == MicrophoneMode.Meeting) {
                                        AudioCaptureService.useMicrophone(this@MainActivity)
                                    }
                                    bluetoothRouteManager.select(RouteMode.PhoneMic)
                                    microphone = MicrophoneMode.Phone
                                } else {
                                    if (microphone == MicrophoneMode.Meeting) {
                                        AudioCaptureService.useMicrophone(this@MainActivity)
                                    }
                                    pendingBluetoothMode = it
                                    if (Build.VERSION.SDK_INT >= 31 &&
                                        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                                    } else {
                                        microphone = it
                                        bluetoothRouteManager.select(RouteMode.HeadsetMic)
                                    }
                                }
                            },
                            onOutputMode = { output = it },
                            onPaused = { paused ->
                                if (paused) AudioCaptureService.pause(this@MainActivity)
                                else AudioCaptureService.resume(this@MainActivity)
                            },
                            onExplain = { utteranceId ->
                                if (sessionRuntime.requestExplanation(utteranceId)) {
                                    diagnosticsReporter.record("manual_explanation_requested")
                                }
                            },
                            onClarify = { _, question ->
                                if (playbackController.speak(question, DEFAULT_ENGLISH_VOICE, force = true)) {
                                    diagnosticsReporter.record("clarify_tts_requested")
                                }
                            },
                            onSettings = { settingsVisible = true },
                            onPairing = {
                                pairingPage = dev.akasha.feature.pairing.PairingMode.PICK
                                pairingVisible = true
                            },
                            onDiagnostics = {
                                diagnosticsReporter.record("diagnostics_opened")
                                diagnosticsVisible = true
                            },
                            overlayEnabled = overlayEnabled,
                            onOverlayEnabledChange = { enabled ->
                                if (!enabled) {
                                    overlayEnabled = false
                                    SubtitleOverlayService.hide(this@MainActivity)
                                } else if (OverlayPermission.canDraw(this@MainActivity)) {
                                    overlayEnabled = true
                                } else {
                                    overlayPermissionLauncher.launch(
                                        OverlayPermission.settingsIntent(this@MainActivity),
                                    )
                                }
                            },
                            leAudioEnhancedAvailable = leAudioDetector.isSupported(),
                            meetingCaptureAvailable = true,
                        )
                    }
                    if (showPrivacyNotice) {
                        AlertDialog(
                            onDismissRequest = {},
                            title = { Text(getString(R.string.privacy_notice_title)) },
                            text = { Text(getString(R.string.privacy_notice_message)) },
                            confirmButton = {
                                TextButton(onClick = {
                                    privacyPrefs.edit().putBoolean(PRIVACY_NOTICE_ACK_V2, true).apply()
                                    showPrivacyNotice = false
                                }) { Text(getString(R.string.privacy_notice_acknowledge)) }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch { localTranslator.refresh() }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            bindCaptureService()
        }
    }

    private fun bindCaptureService() {
        if (captureBound) return
        captureBound = bindService(
            Intent(this, AudioCaptureService::class.java),
            captureConnection,
            Context.BIND_AUTO_CREATE,
        )
    }

    override fun onStop() {
        captureStateJob?.cancel()
        captureStateJob = null
        captureSourceModeJob?.cancel()
        captureSourceModeJob = null
        audioProcessingModeJob?.cancel()
        audioProcessingModeJob = null
        captureBinder = null
        if (captureBound) unbindService(captureConnection)
        captureBound = false
        super.onStop()
    }

    override fun onDestroy() {
        sessionRuntime.close()
        if (bidirectionalRuntimeLazy.isInitialized()) bidirectionalRuntime.close()
        localTranslator.close()
        bluetoothRouteManager.close()
        playbackController.close()
        ttsRouter.close()
        systemTts.close()
        super.onDestroy()
    }

    private fun SessionOutputMode.toPlaybackMode(): OutputMode = when (this) {
        SessionOutputMode.SubtitleOnly -> OutputMode.SubtitleOnly
        SessionOutputMode.TtsWithDuck -> OutputMode.TtsWithDuck
        SessionOutputMode.TtsWithPause -> OutputMode.TtsWithPause
    }

    private fun thermalStateLabel(): String = when (
        getSystemService(PowerManager::class.java).currentThermalStatus
    ) {
        PowerManager.THERMAL_STATUS_NONE -> getString(R.string.thermal_none)
        PowerManager.THERMAL_STATUS_LIGHT -> getString(R.string.thermal_light)
        PowerManager.THERMAL_STATUS_MODERATE -> getString(R.string.thermal_moderate)
        PowerManager.THERMAL_STATUS_SEVERE -> getString(R.string.thermal_severe)
        PowerManager.THERMAL_STATUS_CRITICAL -> getString(R.string.thermal_critical)
        PowerManager.THERMAL_STATUS_EMERGENCY -> getString(R.string.thermal_emergency)
        PowerManager.THERMAL_STATUS_SHUTDOWN -> getString(R.string.thermal_shutdown)
        else -> getString(R.string.unknown)
    }

    private fun showTtsUnavailable() {
        runOnUiThread {
            if (!isDestroyed) Toast.makeText(this, R.string.tts_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private suspend fun saveTerminology(
        previousSource: String?,
        source: String,
        target: String,
    ): Result<Unit> = runCatching {
        terminologyEntries.value = terminologyRepository.upsert(
            GlossaryEntry(source, target, System.currentTimeMillis()),
            previousSource,
        )
    }

    private suspend fun deleteTerminology(source: String): Result<Unit> = runCatching {
        terminologyEntries.value = terminologyRepository.remove(source)
    }

    private suspend fun syncTerminology(): Result<Unit> = runCatching {
        check(!NetworkAccessPolicy.offlineOnly) { "Glossary sync is disabled in offline-only mode" }
        val source = checkNotNull(glossarySyncSource) { "Glossary sync is not configured" }
        terminologyEntries.value = terminologyRepository.sync(source)
    }

    private suspend fun saveTerminologySyncCredential(credential: String?): Result<Unit> = runCatching {
        if (credential == null) {
            apiKeyStore.delete(GLOSSARY_SYNC_CREDENTIAL_REF)
            glossarySyncCredentialConfigured.value = false
        } else {
            apiKeyStore.store(credential, GLOSSARY_SYNC_CREDENTIAL_REF)
            glossarySyncCredentialConfigured.value = true
        }
    }

    private fun networkQualityLabel(quality: dev.akasha.engine.pipeline.NetworkQuality): String = when (quality) {
        dev.akasha.engine.pipeline.NetworkQuality.Good -> getString(R.string.network_good)
        dev.akasha.engine.pipeline.NetworkQuality.Weak -> getString(R.string.network_weak)
        dev.akasha.engine.pipeline.NetworkQuality.Offline -> getString(R.string.network_offline)
    }

    private companion object {
        const val DEBUG_TEST_API_HOST = "ag.chaoxi.online"
        const val GLOSSARY_SYNC_CREDENTIAL_REF = "glossary-sync-credential"
        const val PRIVACY_NOTICE_ACK_V2 = "third_party_notice_acknowledged_v2"
        const val TELEMETRY_INTERVAL_MS = 15 * 60 * 1_000L
        val DEFAULT_ENGLISH_VOICE = VoiceSpec("system-en", "System English", "en-US")
    }
}
