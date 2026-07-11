package dev.akasha.provider.openai

import okio.BufferedSource

/** One parsed Server-Sent Event payload. */
sealed interface SseEvent {
    data class Data(val value: String) : SseEvent
    data object Done : SseEvent
}

/** Incremental SSE parser independent of transport chunk boundaries. */
object SseParser {
    /** Reads events until `[DONE]` or EOF. */
    fun parse(source: BufferedSource, emit: (SseEvent) -> Unit): Boolean {
        val data = mutableListOf<String>()
        while (true) {
            val line = source.readUtf8Line()
            if (line == null) {
                emitData(data, emit)
                return false
            }
            if (line.isEmpty()) {
                if (emitData(data, emit)) return true
                continue
            }
            if (line.startsWith(':')) continue
            if (line == "data" || line.startsWith("data:")) {
                data += line.substringAfter(':', "").removePrefix(" ")
            }
        }
    }

    private fun emitData(data: MutableList<String>, emit: (SseEvent) -> Unit): Boolean {
        if (data.isEmpty()) return false
        val value = data.joinToString("\n")
        data.clear()
        if (value == "[DONE]") {
            emit(SseEvent.Done)
            return true
        }
        emit(SseEvent.Data(value))
        return false
    }
}
