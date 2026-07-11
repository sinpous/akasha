package dev.akasha.audio.capture

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PlaybackCaptureHealthTest {
    @Test fun `explains blocked source after bounded empty reads`() {
        val health = PlaybackCaptureHealth(maxSilentReads = 3)
        health.onRead(0)
        health.onRead(0)
        assertThrows(PlaybackCaptureNotAllowedException::class.java) { health.onRead(0) }
    }

    @Test fun `audio resets the empty-read window`() {
        val health = PlaybackCaptureHealth(maxSilentReads = 2)
        health.onRead(0)
        health.onRead(320)
        health.onRead(0)
    }
}
