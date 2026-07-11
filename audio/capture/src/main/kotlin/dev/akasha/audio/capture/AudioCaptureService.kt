package dev.akasha.audio.capture

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.AudioProcessingMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Foreground microphone service that owns the active [AudioCaptureSource]. */
class AudioCaptureService : Service(), AudioManager.OnAudioFocusChangeListener {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val controller = CaptureSessionController()
    private val mutableAudio = MutableSharedFlow<AudioChunk>(
        extraBufferCapacity = SHARED_BUFFER_CHUNKS,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val mutableSourceMode = MutableStateFlow(CaptureSourceMode.Microphone)
    private val mutableAudioProcessingMode = MutableStateFlow(AudioProcessingMode.Auto)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val binder = CaptureBinder()
    private var source: AudioCaptureSource? = null
    private var captureJob: kotlinx.coroutines.Job? = null
    private var latestSourceText = ""
    private var latestTranslationText = ""

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent.action ?: ACTION_START) {
            ACTION_START -> startInternal(intent.getBooleanExtra(EXTRA_FROM_FOREGROUND, false))
            ACTION_PAUSE -> pauseInternal(PauseReason.User)
            ACTION_RESUME -> resumeInternal()
            ACTION_REFRESH_NOTIFICATION -> updateNotification(
                paused = controller.state.value is CaptureSessionState.Paused,
            )
            ACTION_USE_MICROPHONE -> switchToMicrophone()
            ACTION_USE_PLAYBACK -> switchToPlayback(intent)
            ACTION_UPDATE_SUBTITLE -> updateSubtitle(intent, startId)
            ACTION_STOP -> stopCapture()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        stopCapture(stopService = false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onAudioFocusChange(focusChange: Int) {
        when (controller.onAudioFocusChanged(focusChange)) {
            FocusAction.Pause -> pauseSourceOnly()
            FocusAction.Resume -> resumeInternal()
            FocusAction.None -> Unit
        }
    }

    private fun startInternal(fromForeground: Boolean) {
        val permissionGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        controller.start(fromForeground, permissionGranted)
        if (!permissionGranted) {
            Toast.makeText(this, R.string.microphone_permission_required, Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        startForegroundFor(CaptureSourceMode.Microphone)
        beginCapture(newMicrophoneSource(), CaptureSourceMode.Microphone)
    }

    private fun beginCapture(captureSource: AudioCaptureSource, mode: CaptureSourceMode) {
        captureJob?.cancel()
        source?.close()
        source = captureSource
        mutableSourceMode.value = mode
        captureJob = serviceScope.launch {
            try {
                controller.onCaptureStarted()
                captureSource.audioChunks().collect { mutableAudio.emit(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: SecurityException) {
                handleCaptureFailure(mode, error)
            } catch (error: AudioCaptureException) {
                handleCaptureFailure(mode, error)
            }
        }
    }

    private fun switchToPlayback(intent: Intent) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            controller.permissionRevoked()
            stopSelf()
            return
        }
        val resultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Activity.RESULT_CANCELED)
        val data = intent.projectionData()
        if (resultCode != Activity.RESULT_OK || data == null) {
            fallbackFromPlayback()
            return
        }
        controller.start(fromForeground = true, permissionGranted = true)
        mutableSourceMode.value = CaptureSourceMode.Playback
        startForegroundFor(CaptureSourceMode.Playback)
        val captureSource = runCatching {
            val manager = getSystemService(MediaProjectionManager::class.java)
            PlaybackCaptureSource(manager.getMediaProjection(resultCode, data))
        }.getOrElse {
            fallbackFromPlayback()
            return
        }
        beginCapture(captureSource, CaptureSourceMode.Playback)
    }

    private fun switchToMicrophone() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            controller.permissionRevoked()
            stopSelf()
            return
        }
        controller.start(fromForeground = true, permissionGranted = true)
        startForegroundFor(CaptureSourceMode.Microphone)
        beginCapture(newMicrophoneSource(), CaptureSourceMode.Microphone)
    }

    private fun handleCaptureFailure(mode: CaptureSourceMode, error: Throwable) {
        if (mode == CaptureSourceMode.Playback) {
            serviceScope.launch { fallbackFromPlayback() }
        } else if (error is SecurityException) {
            controller.permissionRevoked()
            stopSelf()
        } else {
            controller.pause(PauseReason.CaptureFailure)
            updateNotification(paused = true)
        }
    }

    private fun fallbackFromPlayback() {
        mainHandler.post {
            Toast.makeText(this, R.string.playback_capture_unavailable, Toast.LENGTH_LONG).show()
        }
        switchToMicrophone()
    }

    private fun startForegroundFor(mode: CaptureSourceMode) {
        val serviceType = when (mode) {
            CaptureSourceMode.Microphone -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            CaptureSourceMode.Playback -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        startForeground(NOTIFICATION_ID, buildNotification(paused = false, mode = mode), serviceType)
    }

    private fun pauseInternal(reason: PauseReason) {
        controller.pause(reason)
        pauseSourceOnly()
    }

    private fun pauseSourceOnly() {
        captureJob?.cancel()
        captureJob = null
        source?.close()
        source = null
        updateNotification(paused = true)
    }

    private fun resumeInternal() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            controller.permissionRevoked()
            stopSelf()
            return
        }
        controller.start(fromForeground = true, permissionGranted = true)
        startForegroundFor(CaptureSourceMode.Microphone)
        beginCapture(newMicrophoneSource(), CaptureSourceMode.Microphone)
    }

    private fun newMicrophoneSource(): MicCaptureSource = MicCaptureSource(
        context = this,
        processingMode = mutableAudioProcessingMode.value,
    )

    private fun setAudioProcessingMode(mode: AudioProcessingMode) {
        if (mutableAudioProcessingMode.value == mode) return
        mutableAudioProcessingMode.value = mode
        if (mutableSourceMode.value == CaptureSourceMode.Microphone && source != null) {
            beginCapture(newMicrophoneSource(), CaptureSourceMode.Microphone)
        }
    }

    private fun stopCapture(stopService: Boolean = true) {
        captureJob?.cancel()
        captureJob = null
        source?.close()
        source = null
        latestSourceText = ""
        latestTranslationText = ""
        controller.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (stopService) stopSelf()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.capture_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.capture_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun updateNotification(paused: Boolean) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(paused))
    }

    private fun updateSubtitle(intent: Intent, startId: Int) {
        if (controller.state.value == CaptureSessionState.Idle) {
            stopSelf(startId)
            return
        }
        latestSourceText = intent.getStringExtra(EXTRA_SOURCE_TEXT).orEmpty()
        latestTranslationText = intent.getStringExtra(EXTRA_TRANSLATION_TEXT).orEmpty()
        updateNotification(paused = controller.state.value is CaptureSessionState.Paused)
    }

    private fun buildNotification(
        paused: Boolean,
        mode: CaptureSourceMode = mutableSourceMode.value,
    ): Notification {
        val toggleAction = if (paused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = if (paused) R.string.resume else R.string.pause
        val toggleIcon = if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
        val activeText = getString(
            when {
                paused -> R.string.capture_notification_paused
                mode == CaptureSourceMode.Playback -> R.string.capture_notification_playback_active
                else -> R.string.capture_notification_active
            },
        )
        val expandedText = listOf(latestSourceText, latestTranslationText)
            .filter(String::isNotBlank)
            .joinToString("\n")
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.capture_notification_title))
            .setContentText(latestTranslationText.ifBlank { activeText })
            .setStyle(Notification.BigTextStyle().bigText(expandedText.ifBlank { activeText }))
            .setOngoing(!paused)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(openAppIntent())
            .addAction(notificationAction(toggleIcon, toggleLabel, serviceAction(toggleAction, 1)))
            .addAction(
                notificationAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    R.string.stop,
                    serviceAction(ACTION_STOP, 2),
                ),
            )
            .addAction(notificationAction(android.R.drawable.ic_menu_view, R.string.open_app, openAppIntent()))
            .build()
    }

    private fun notificationAction(iconRes: Int, titleRes: Int, intent: PendingIntent): Notification.Action =
        Notification.Action.Builder(Icon.createWithResource(this, iconRes), getString(titleRes), intent).build()

    private fun serviceAction(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        Intent(this, AudioCaptureService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openAppIntent(): PendingIntent {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: Intent()
        return PendingIntent.getActivity(
            this,
            3,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    inner class CaptureBinder : Binder() {
        val audio: SharedFlow<AudioChunk> get() = mutableAudio.asSharedFlow()
        val state get() = controller.state
        val sourceMode: StateFlow<CaptureSourceMode> get() = mutableSourceMode.asStateFlow()
        val audioProcessingMode: StateFlow<AudioProcessingMode>
            get() = mutableAudioProcessingMode.asStateFlow()
        val droppedChunks get() = source?.droppedChunks
        val effectState get() = source?.effectState
        val lowVolume get() = source?.lowVolume
        val softwareApmDiagnostics get() = source?.softwareApmDiagnostics

        fun setAudioProcessingMode(mode: AudioProcessingMode) {
            this@AudioCaptureService.setAudioProcessingMode(mode)
        }
    }

    companion object {
        const val ACTION_START = "dev.akasha.audio.capture.START"
        const val ACTION_PAUSE = "dev.akasha.audio.capture.PAUSE"
        const val ACTION_RESUME = "dev.akasha.audio.capture.RESUME"
        const val ACTION_REFRESH_NOTIFICATION = "dev.akasha.audio.capture.REFRESH_NOTIFICATION"
        const val ACTION_USE_MICROPHONE = "dev.akasha.audio.capture.USE_MICROPHONE"
        const val ACTION_USE_PLAYBACK = "dev.akasha.audio.capture.USE_PLAYBACK"
        const val ACTION_UPDATE_SUBTITLE = "dev.akasha.audio.capture.UPDATE_SUBTITLE"
        const val ACTION_STOP = "dev.akasha.audio.capture.STOP"
        private const val EXTRA_FROM_FOREGROUND = "from_foreground"
        private const val EXTRA_PROJECTION_RESULT_CODE = "projection_result_code"
        private const val EXTRA_PROJECTION_DATA = "projection_data"
        private const val EXTRA_SOURCE_TEXT = "source_text"
        private const val EXTRA_TRANSLATION_TEXT = "translation_text"
        private const val CHANNEL_ID = "audio_capture"
        private const val NOTIFICATION_ID = 1001
        private const val SHARED_BUFFER_CHUNKS = 100

        /** Starts capture and rejects callers that are not a visible activity workflow. */
        fun startCapture(context: Context, fromForeground: Boolean) {
            require(fromForeground) { "Capture must be started from a foreground activity" }
            val intent = Intent(context, AudioCaptureService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_FROM_FOREGROUND, true)
            context.startForegroundService(intent)
        }

        /** Sends a pause action to an already running service. */
        fun pause(context: Context) {
            context.startService(Intent(context, AudioCaptureService::class.java).setAction(ACTION_PAUSE))
        }

        /** Resumes an existing foreground capture session. */
        fun resume(context: Context) {
            context.startService(Intent(context, AudioCaptureService::class.java).setAction(ACTION_RESUME))
        }

        /** Reposts the current foreground notification after notification permission changes. */
        fun refreshNotification(context: Context) {
            context.startService(
                Intent(context, AudioCaptureService::class.java).setAction(ACTION_REFRESH_NOTIFICATION),
            )
        }

        /** Switches an active capture session back to the physical microphone. */
        fun useMicrophone(context: Context) {
            context.startService(Intent(context, AudioCaptureService::class.java).setAction(ACTION_USE_MICROPHONE))
        }

        /** Transfers a user-approved MediaProjection token to the foreground capture service. */
        fun usePlaybackCapture(context: Context, resultCode: Int, data: Intent) {
            context.startService(
                Intent(context, AudioCaptureService::class.java)
                    .setAction(ACTION_USE_PLAYBACK)
                    .putExtra(EXTRA_PROJECTION_RESULT_CODE, resultCode)
                    .putExtra(EXTRA_PROJECTION_DATA, data),
            )
        }

        /** Updates the foreground notification with the latest completed bilingual sentence. */
        fun updateSubtitle(context: Context, sourceText: String, translationText: String) {
            context.startService(
                Intent(context, AudioCaptureService::class.java)
                    .setAction(ACTION_UPDATE_SUBTITLE)
                    .putExtra(EXTRA_SOURCE_TEXT, sourceText)
                    .putExtra(EXTRA_TRANSLATION_TEXT, translationText),
            )
        }

        /** Stops capture and removes the foreground notification. */
        fun stop(context: Context) {
            context.startService(Intent(context, AudioCaptureService::class.java).setAction(ACTION_STOP))
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.projectionData(): Intent? = if (Build.VERSION.SDK_INT >= 33) {
        getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
    } else {
        getParcelableExtra(EXTRA_PROJECTION_DATA)
    }
}
