package dev.akasha.audio.capture

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import dev.akasha.core.model.AudioProcessingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioCaptureServiceRobolectricTest {
    @Test
    fun `binder changes session audio processing mode without starting capture`() {
        val service = Robolectric.buildService(AudioCaptureService::class.java).create().get()
        val binder = service.onBind(null) as AudioCaptureService.CaptureBinder

        binder.setAudioProcessingMode(AudioProcessingMode.Rnnoise)

        assertEquals(AudioProcessingMode.Rnnoise, binder.audioProcessingMode.value)
    }

    @Test
    fun `non foreground caller is rejected before service start`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertThrows(IllegalArgumentException::class.java) {
            AudioCaptureService.startCapture(context, fromForeground = false)
        }
    }

    @Test
    fun `permission denial pauses and stops without crash`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        shadowOf(context as android.app.Application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val service = Robolectric.buildService(AudioCaptureService::class.java).create().get()
        val intent = Intent(service, AudioCaptureService::class.java)
            .setAction(AudioCaptureService.ACTION_START)
            .putExtra("from_foreground", true)

        service.onStartCommand(intent, 0, 1)

        val binder = service.onBind(null) as AudioCaptureService.CaptureBinder
        assertEquals(
            CaptureSessionState.Paused(PauseReason.PermissionDenied, resumeOnFocusGain = false),
            binder.state.value,
        )
        assertEquals(service.getString(R.string.microphone_permission_required), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `service creates low importance notification channel`() {
        val service = Robolectric.buildService(AudioCaptureService::class.java).create().get()
        val manager = service.getSystemService(NotificationManager::class.java)
        assertNotNull(manager.getNotificationChannel("audio_capture"))
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel("audio_capture").importance)
    }

    @Test
    fun `manifest allows microphone and media projection foreground modes`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        @Suppress("DEPRECATION")
        val info = context.packageManager.getServiceInfo(
            ComponentName(context, AudioCaptureService::class.java),
            0,
        )
        val required = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION

        assertEquals(required, info.foregroundServiceType and required)
    }

    @Test
    fun `playback grant is transferred to capture service action`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val grantData = Intent("projection-grant")

        AudioCaptureService.usePlaybackCapture(context, Activity.RESULT_OK, grantData)

        val started = shadowOf(context as android.app.Application).nextStartedService
        assertEquals(AudioCaptureService.ACTION_USE_PLAYBACK, started.action)
        assertEquals(Activity.RESULT_OK, started.getIntExtra("projection_result_code", Activity.RESULT_CANCELED))
        assertTrue(started.hasExtra("projection_data"))
    }

    @Test
    fun `microphone selection is delegated to capture service`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        AudioCaptureService.useMicrophone(context)

        assertEquals(
            AudioCaptureService.ACTION_USE_MICROPHONE,
            shadowOf(context as android.app.Application).nextStartedService.action,
        )
    }

    @Test
    fun `completed subtitle is delegated to foreground notification`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        AudioCaptureService.updateSubtitle(context, "source", "translation")

        val started = shadowOf(context as android.app.Application).nextStartedService
        assertEquals(AudioCaptureService.ACTION_UPDATE_SUBTITLE, started.action)
        assertEquals("source", started.getStringExtra("source_text"))
        assertEquals("translation", started.getStringExtra("translation_text"))
    }
}
