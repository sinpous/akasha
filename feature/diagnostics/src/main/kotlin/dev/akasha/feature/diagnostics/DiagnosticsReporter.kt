package dev.akasha.feature.diagnostics

import dev.akasha.core.common.TextRedactor
import java.io.File
import java.nio.charset.StandardCharsets

/** Local-only, bounded diagnostic log. This class has no upload capability. */
class DiagnosticsReporter(
    private val file: File,
    private val redactor: TextRedactor = TextRedactor(),
    private val maxBytes: Int = 2 * 1024 * 1024,
) {
    init { require(maxBytes > 0) }

    @Synchronized
    fun record(event: String) {
        file.parentFile?.mkdirs()
        val line = redactor.redact(event).replace('\n', ' ') + "\n"
        file.appendText(line, StandardCharsets.UTF_8)
        trim()
    }

    /** Reads and redacts again at the export boundary. */
    @Synchronized
    fun export(): String = if (file.exists()) redactor.redact(file.readText()) else ""

    private fun trim() {
        if (file.length() <= maxBytes) return
        val bytes = file.readBytes()
        val keep = bytes.copyOfRange(bytes.size - maxBytes, bytes.size)
        val firstNewline = keep.indexOf('\n'.code.toByte())
        file.writeBytes(if (firstNewline >= 0) keep.copyOfRange(firstNewline + 1, keep.size) else keep)
    }
}
