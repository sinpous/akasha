package dev.akasha.audio.capture

import android.Manifest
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
import android.os.Binder
import android.os.IBinder
import android.widget.Toast
import dev.akasha.core.model.AudioChunk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    private val binder = CaptureBinder()
    private var source: AudioCaptureSource? = null
    private var captureJob: kotlinx.coroutines.Job? = null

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
        startForeground(
            NOTIFICATION_ID,
            buildNotification(paused = false),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        beginCapture()
    }

    private fun beginCapture() {
        captureJob?.cancel()
        source?.close()
        val captureSource = MicCaptureSource(this).also { source = it }
        captureJob = serviceScope.launch {
            try {
                controller.onCaptureStarted()
                captureSource.audioChunks().collect { mutableAudio.emit(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                controller.permissionRevoked()
                stopSelf()
            } catch (_: AudioCaptureException) {
                controller.pause(PauseReason.CaptureFailure)
                updateNotification(paused = true)
            }
        }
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
        updateNotification(paused = false)
        beginCapture()
    }

    private fun stopCapture(stopService: Boolean = true) {
        captureJob?.cancel()
        captureJob = null
        source?.close()
        source = null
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

    private fun buildNotification(paused: Boolean): Notification {
        val toggleAction = if (paused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = if (paused) R.string.resume else R.string.pause
        val toggleIcon = if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.capture_notification_title))
            .setContentText(getString(if (paused) R.string.capture_notification_paused else R.string.capture_notification_active))
            .setOngoing(!paused)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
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
        val droppedChunks get() = source?.droppedChunks
        val effectState get() = source?.effectState
        val lowVolume get() = source?.lowVolume
    }

    companion object {
        const val ACTION_START = "dev.akasha.audio.capture.START"
        const val ACTION_PAUSE = "dev.akasha.audio.capture.PAUSE"
        const val ACTION_RESUME = "dev.akasha.audio.capture.RESUME"
        const val ACTION_REFRESH_NOTIFICATION = "dev.akasha.audio.capture.REFRESH_NOTIFICATION"
        const val ACTION_STOP = "dev.akasha.audio.capture.STOP"
        private const val EXTRA_FROM_FOREGROUND = "from_foreground"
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

        /** Stops capture and removes the foreground notification. */
        fun stop(context: Context) {
            context.startService(Intent(context, AudioCaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}
