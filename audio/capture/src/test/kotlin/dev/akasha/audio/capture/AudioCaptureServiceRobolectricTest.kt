package dev.akasha.audio.capture

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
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
}
