package dev.akasha.audio.capture

import android.media.AudioManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CaptureSessionControllerTest {
    @Test
    fun `capture can only start from foreground`() {
        val controller = CaptureSessionController()
        assertThrows(IllegalArgumentException::class.java) { controller.start(false, true) }
        assertEquals(CaptureSessionState.Idle, controller.state.value)
    }

    @Test
    fun `permission denial converges to paused`() {
        val controller = CaptureSessionController()
        controller.start(true, false)
        assertEquals(
            CaptureSessionState.Paused(PauseReason.PermissionDenied, resumeOnFocusGain = false),
            controller.state.value,
        )
    }

    @Test
    fun `transient focus loss pauses and gain prepares resume`() {
        val controller = CaptureSessionController()
        controller.start(true, true)
        controller.onCaptureStarted()
        assertEquals(CaptureSessionState.Listening, controller.state.value)

        assertEquals(FocusAction.Pause, controller.onAudioFocusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertEquals(
            CaptureSessionState.Paused(PauseReason.AudioFocus, resumeOnFocusGain = true),
            controller.state.value,
        )
        assertEquals(FocusAction.Resume, controller.onAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN))
        assertEquals(CaptureSessionState.Preparing, controller.state.value)
    }

    @Test
    fun `permanent focus loss does not auto resume`() {
        val controller = CaptureSessionController()
        controller.start(true, true)
        controller.onCaptureStarted()
        controller.onAudioFocusChanged(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(FocusAction.None, controller.onAudioFocusChanged(AudioManager.AUDIOFOCUS_GAIN))
        controller.permissionRevoked()
        controller.stop()
        assertEquals(CaptureSessionState.Idle, controller.state.value)
    }
}
