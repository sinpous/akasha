package dev.akasha.feature.settings

import dev.akasha.core.datastore.BaseUrlValidation
import dev.akasha.core.datastore.BaseUrlValidator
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
            realtimeWsUrl = "wss://example.com/v1/realtime",
            ttsModel = "tts",
            ttsVoice = "voice",
            s2sModel = "qwen3.8-livetranslate-flash-realtime",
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
            realtimeWsUrl = "  wss://example.com/v1/realtime  ",
            kinds = setOf(ProviderKind.CHAT, ProviderKind.ASR),
            headers = listOf(
                HeaderField(key = " X-Test ", value = " value "),
                HeaderField(key = " ", value = "ignored"),
            ),
        )

        val profile = editor.toProfile(timeoutMs = 1_500)

        assertEquals("Name", profile.displayName)
        assertEquals("https://example.com/v1", profile.baseUrl)
        assertNull(profile.chatModel)
        assertEquals("wss://example.com/v1/realtime", profile.realtimeWsUrl)
        assertEquals(mapOf("X-Test" to "value"), profile.extraHeaders)
        assertEquals(1_500, profile.timeoutMs)
    }

    @Test
    fun `all required templates are present without embedded keys`() {
        val ids = providerTemplates.map { it.id }.toSet()
        assertEquals(
            setOf(
                "openai", "deepseek", "moonshot", "zhipu", "siliconflow", "qwen_livetranslate",
                "openrouter", "groq", "ollama", "lm_studio", "custom",
            ),
            ids,
        )
        assertTrue(providerTemplates.first { it.id == "ollama" }.baseUrl.startsWith("http://127.0.0.1"))
        assertTrue(providerTemplates.first { it.id == "custom" }.baseUrl.isEmpty())
        assertFalse(providerTemplates.any { it.baseUrl.contains("key", ignoreCase = true) })
        providerTemplates.filterNot { it.id == "custom" }.forEach { template ->
            assertTrue(
                BaseUrlValidator.validate(template.baseUrl) is BaseUrlValidation.Valid,
                "${template.id} has an invalid base URL: ${template.baseUrl}",
            )
        }
        val siliconFlow = providerTemplates.first { it.id == "siliconflow" }
        assertEquals(ProviderKind.entries.toSet(), siliconFlow.kinds)
        assertEquals("Qwen/Qwen2.5-7B-Instruct", siliconFlow.chatModel)
        assertEquals("FunAudioLLM/SenseVoiceSmall", siliconFlow.asrModel)
        assertEquals("FunAudioLLM/CosyVoice2-0.5B", siliconFlow.ttsModel)
        assertTrue(siliconFlow.ttsVoice.startsWith("FunAudioLLM/CosyVoice2-0.5B:"))
        assertEquals("https://open.bigmodel.cn/api/paas/v4", providerTemplates.first { it.id == "zhipu" }.baseUrl)
    }

    @Test
    fun `validation requires a model for every selected capability`() {
        val base = ProviderEditor(
            displayName = "Provider",
            baseUrl = "https://example.com/v1",
            kinds = setOf(ProviderKind.CHAT, ProviderKind.ASR, ProviderKind.TTS),
        )

        assertEquals(R.string.chat_model_required, validateEditor(base, emptySet()))
        assertEquals(
            R.string.asr_model_required,
            validateEditor(base.copy(chatModel = "chat"), emptySet()),
        )
        assertEquals(
            R.string.tts_model_required,
            validateEditor(base.copy(chatModel = "chat", asrModel = "asr"), emptySet()),
        )
        assertEquals(
            R.string.tts_voice_required,
            validateEditor(base.copy(chatModel = "chat", asrModel = "asr", ttsModel = "tts"), emptySet()),
        )
        assertEquals(
            null,
            validateEditor(
                base.copy(chatModel = "chat", asrModel = "asr", ttsModel = "tts", ttsVoice = "voice"),
                emptySet(),
            ),
        )
    }

    @Test
    fun `connection validation permits model discovery before save validation`() {
        val editor = ProviderEditor(
            displayName = "Ollama",
            baseUrl = "http://127.0.0.1:11434/v1",
            kinds = setOf(ProviderKind.CHAT),
        )

        assertNull(validateConnectionEditor(editor, emptySet()))
        assertEquals(R.string.chat_model_required, validateEditor(editor, emptySet()))
    }

    @Test
    fun `connection and save validation reject unsafe extra headers`() {
        val base = ProviderEditor(
            displayName = "Provider",
            baseUrl = "https://example.com/v1",
            chatModel = "chat",
        )
        val cases = listOf(
            listOf(HeaderField(key = " authorization ", value = "Bearer shadow")) to
                R.string.authorization_header_reserved,
            listOf(HeaderField(key = "X-Tenant", value = "a"), HeaderField(key = "x-tenant", value = "b")) to
                R.string.duplicate_header_name,
            listOf(HeaderField(key = "Bad Header", value = "value")) to R.string.invalid_extra_header,
            listOf(HeaderField(key = "X-Test", value = "first\nsecond")) to R.string.invalid_extra_header,
        )

        cases.forEach { (headers, expected) ->
            val editor = base.copy(headers = headers)
            assertEquals(expected, validateConnectionEditor(editor, emptySet()))
            assertEquals(expected, validateEditor(editor, emptySet()))
        }
    }

    @Test
    fun `realtime asr validation requires secure public or local cleartext websocket`() {
        val editor = ProviderEditor(
            displayName = "Realtime ASR",
            baseUrl = "https://example.com/v1",
            kinds = setOf(ProviderKind.ASR),
            asrModel = "asr",
        )

        assertEquals(
            R.string.invalid_realtime_asr_url,
            validateEditor(editor.copy(realtimeWsUrl = "ws://example.com/realtime"), emptySet()),
        )
        assertNull(validateEditor(editor.copy(realtimeWsUrl = "wss://example.com/realtime"), emptySet()))
        assertNull(validateEditor(editor.copy(realtimeWsUrl = "ws://127.0.0.1:9000/realtime"), emptySet()))
    }

    @Test
    fun `realtime url is dropped when asr capability is disabled`() {
        val profile = ProviderEditor(
            kinds = setOf(ProviderKind.CHAT),
            realtimeWsUrl = "wss://stale.example/realtime",
        ).toProfile()

        assertNull(profile.realtimeWsUrl)
    }

    @Test
    fun `s2s provider requires model and realtime url`() {
        val base = ProviderEditor(
            displayName = "qwen-s2s",
            baseUrl = "https://dashscope.aliyuncs.com/api-ws/v1",
            kinds = setOf(ProviderKind.S2S),
        )
        assertEquals(R.string.s2s_model_required, validateEditor(base, emptySet()))
        assertEquals(
            R.string.realtime_s2s_url_required,
            validateEditor(base.copy(s2sModel = "m"), emptySet()),
        )
        assertEquals(
            R.string.invalid_realtime_s2s_url,
            validateEditor(
                base.copy(s2sModel = "m", realtimeWsUrl = "https://example.com/v1/realtime"),
                emptySet(),
            ),
        )
        assertNull(
            validateEditor(
                base.copy(
                    s2sModel = "m",
                    realtimeWsUrl = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime",
                ),
                emptySet(),
            ),
        )
    }
}
