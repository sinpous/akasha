package dev.akasha.provider.openai

import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SseParserTest {
    @Test
    fun `parses data and done frames`() {
        val events = mutableListOf<SseEvent>()
        val done = SseParser.parse(Buffer().writeUtf8("data: one\n\ndata: [DONE]\n\n"), events::add)
        assertEquals(listOf(SseEvent.Data("one"), SseEvent.Done), events)
        assertTrue(done)
    }

    @Test
    fun `ignores comments keep alive and unknown fields`() {
        val events = mutableListOf<SseEvent>()
        SseParser.parse(Buffer().writeUtf8(": ping\n\nevent: message\ndata: value\n\n"), events::add)
        assertEquals(listOf(SseEvent.Data("value")), events)
    }

    @Test
    fun `joins multiple data lines`() {
        val events = mutableListOf<SseEvent>()
        SseParser.parse(Buffer().writeUtf8("data: first\ndata: second\n\n"), events::add)
        assertEquals(listOf(SseEvent.Data("first\nsecond")), events)
    }

    @Test
    fun `flushes final event when done marker is missing`() {
        val events = mutableListOf<SseEvent>()
        val done = SseParser.parse(Buffer().writeUtf8("data: tail"), events::add)
        assertEquals(listOf(SseEvent.Data("tail")), events)
        assertFalse(done)
    }
}
