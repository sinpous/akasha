package dev.akasha.engine.translation

import dev.akasha.core.model.ChatRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TranslationPromptTest {
    @Test
    fun `keeps only latest three pairs and merges glossary`() {
        val context = (1..4).map { TranslationContext("源$it", "target$it") }
        val messages = TranslationPrompt("Only translate").messages(
            sourceText = "讨论 Akasha",
            context = context,
            hotWords = listOf("Akasha", "GPU"),
            userGlossary = mapOf("GPU" to "graphics processor", "吞吐" to "throughput"),
        )

        assertEquals(ChatRole.SYSTEM, messages.first().role)
        assertFalse(messages.any { it.content == "源1" })
        assertTrue(messages.any { it.content == "源2" })
        assertTrue(messages.last().content.endsWith(
            "Glossary: Akasha=Akasha; GPU=graphics processor; 吞吐=throughput",
        ))
    }
}
