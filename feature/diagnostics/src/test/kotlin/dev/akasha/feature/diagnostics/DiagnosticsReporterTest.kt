package dev.akasha.feature.diagnostics

import java.nio.file.Files
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagnosticsReporterTest {
    @Test fun `export is bounded and contains no recognized text`() {
        val file = Files.createTempFile("akasha-diagnostics", ".log").toFile().apply { delete() }
        val reporter = DiagnosticsReporter(file, maxBytes = 256)
        repeat(30) { reporter.record("event=$it email=person@example.com") }
        val export = reporter.export()
        assertTrue(export.toByteArray().size <= 256)
        assertFalse(export.contains("person@example.com"))
        assertTrue(export.contains("[EMAIL]"))
        file.delete()
    }

    @Test fun `anonymous payload cannot contain text`() {
        val payload = DiagnosticsSnapshot(droppedFrames = 2).toAnonymousPayload(
            mapOf(AnonymousErrorCode.AsrProvider to 1),
        )
        assertEqualsFields(payload)
        assertEquals(setOf(AnonymousErrorCode.AsrProvider), payload.errorCounts.keys)
    }

    @Test fun `anonymous payload rejects invalid aggregate values`() {
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticsSnapshot().toAnonymousPayload(mapOf(AnonymousErrorCode.AsrProvider to -1L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnonymousTelemetryPayload(-1, null, null, null, 0, emptyMap())
        }
    }

    private fun assertEqualsFields(payload: AnonymousTelemetryPayload) {
        assertFalse(payload::class.java.declaredFields.any { it.name.contains("text", ignoreCase = true) })
    }
}
