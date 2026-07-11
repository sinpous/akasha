package dev.akasha.feature.settings

import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProviderEditorTest {
    @Test
    fun `editor round trips multi capability profile`() {
        val profile = ProviderProfile(
            uuid = "id",
            displayName = "Multi",
            baseUrl = "https://example.com/v1",
            apiKeyRef = "ref",
            kind = ProviderKind.CHAT,
            chatModel = "chat",
            asrModel = "asr",
            ttsModel = "tts",
            ttsVoice = "voice",
            extraHeaders = mapOf("X-Test" to "value"),
            enabled = false,
            kinds = ProviderKind.entries.toSet(),
        )

        assertEquals(profile, ProviderEditor.from(profile).toProfile())
    }

    @Test
    fun `editor trims values drops blank models and header names`() {
        val editor = ProviderEditor(
            displayName = "  Name  ",
            baseUrl = "  https://example.com/v1  ",
            chatModel = "  ",
            headers = listOf(
                HeaderField(key = " X-Test ", value = " value "),
                HeaderField(key = " ", value = "ignored"),
            ),
        )

        val profile = editor.toProfile(timeoutMs = 1_500)

        assertEquals("Name", profile.displayName)
        assertEquals("https://example.com/v1", profile.baseUrl)
        assertNull(profile.chatModel)
        assertEquals(mapOf("X-Test" to "value"), profile.extraHeaders)
        assertEquals(1_500, profile.timeoutMs)
    }

    @Test
    fun `all required templates are present without embedded keys`() {
        val ids = providerTemplates.map { it.id }.toSet()
        assertEquals(
            setOf("openai", "deepseek", "moonshot", "zhipu", "siliconflow", "openrouter", "groq", "ollama", "lm_studio", "custom"),
            ids,
        )
        assertTrue(providerTemplates.first { it.id == "ollama" }.baseUrl.startsWith("http://127.0.0.1"))
        assertTrue(providerTemplates.first { it.id == "custom" }.baseUrl.isEmpty())
        assertFalse(providerTemplates.any { it.baseUrl.contains("key", ignoreCase = true) })
    }
}
