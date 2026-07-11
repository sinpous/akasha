package dev.akasha.app

import dev.akasha.engine.pipeline.AsrRoute
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AsrModelVersionTest {
    @Test
    fun `reports model selected by active asr route`() {
        assertEquals(
            "whisper-live",
            resolveAsrModelVersion(AsrRoute.Cloud, "whisper-live", "sherpa-local"),
        )
        assertEquals(
            "whisper-live",
            resolveAsrModelVersion(AsrRoute.CloudDegradedPartial, "whisper-live", "sherpa-local"),
        )
        assertEquals(
            "sherpa-local",
            resolveAsrModelVersion(AsrRoute.Local, "whisper-live", "sherpa-local"),
        )
        assertNull(resolveAsrModelVersion(AsrRoute.Stop, "whisper-live", "sherpa-local"))
        assertNull(resolveAsrModelVersion(null, "whisper-live", "sherpa-local"))
    }
}
