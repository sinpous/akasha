package dev.akasha.audio.capture

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PlaybackCaptureHealthTest {
    @Test fun `explains blocked source after bounded empty reads`() {
        val health = PlaybackCaptureHealth(maxSilentReads = 3)
        val silence = ShortArray(320)
        health.onRead(silence, silence.size)
        health.onRead(silence, silence.size)
        assertThrows(PlaybackCaptureNotAllowedException::class.java) {
            health.onRead(silence, silence.size)
        }
    }

    @Test fun `audio resets the empty-read window`() {
        val health = PlaybackCaptureHealth(maxSilentReads = 2)
        val frame = ShortArray(320)
        health.onRead(frame, frame.size)
        frame[100] = 1
        health.onRead(frame, frame.size)
        frame[100] = 0
        health.onRead(frame, frame.size)
    }
}
