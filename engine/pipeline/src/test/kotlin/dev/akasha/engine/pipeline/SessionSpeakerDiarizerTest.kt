package dev.akasha.engine.pipeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SessionSpeakerDiarizerTest {
    @Test fun `maps cloud ids to anonymous session labels only`() {
        val diarizer = SessionSpeakerDiarizer()
        assertEquals("Speaker A", diarizer.label("vendor-person-42"))
        assertEquals("Speaker B", diarizer.label("vendor-person-7"))
        assertEquals("Speaker A", diarizer.label("vendor-person-42"))
        assertNull(diarizer.label(null))
        diarizer.close()
        assertEquals("Speaker A", diarizer.label("vendor-person-7"))
    }
}
