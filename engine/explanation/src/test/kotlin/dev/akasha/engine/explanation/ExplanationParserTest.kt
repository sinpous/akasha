package dev.akasha.engine.explanation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ExplanationParserTest {
    @Test
    fun `parses structured JSON with terms and clarify`() {
        val parsed = ExplanationParser.parse(
            """{"summary":"简述","terms":[{"term":"GPU","zh":"图形处理器"}],"clarify":["Which GPU?"]}""",
        )
        assertEquals("简述", parsed?.summary)
        assertEquals(ExplainedTerm("GPU", "图形处理器"), parsed?.terms?.single())
        assertEquals("Which GPU?", parsed?.clarify?.single())
    }

    @Test
    fun `extracts summary from malformed non JSON output`() {
        val parsed = ExplanationParser.parse("summary: 这是宽松提取的摘要, terms: GPU")
        assertEquals("这是宽松提取的摘要", parsed?.summary)
    }

    @Test
    fun `accepts fenced JSON and blank input remains absent`() {
        assertEquals("围栏", ExplanationParser.parse("```json\n{\"summary\":\"围栏\"}\n```")?.summary)
        assertNull(ExplanationParser.parse("   "))
    }
}
