package dev.akasha.feature.settings

import androidx.annotation.StringRes
import dev.akasha.core.model.ProviderKind

internal data class ProviderTemplate(
    val id: String,
    @StringRes val nameRes: Int,
    val baseUrl: String,
    val kinds: Set<ProviderKind> = setOf(ProviderKind.CHAT),
    val chatModel: String = "",
    val asrModel: String = "",
    val ttsModel: String = "",
    val ttsVoice: String = "",
    val s2sModel: String = "",
    val realtimeWsUrl: String = "",
)

internal val providerTemplates = listOf(
    ProviderTemplate("openai", R.string.template_openai, "https://api.openai.com/v1"),
    ProviderTemplate("deepseek", R.string.template_deepseek, "https://api.deepseek.com/v1"),
    ProviderTemplate("moonshot", R.string.template_moonshot, "https://api.moonshot.cn/v1"),
    ProviderTemplate("zhipu", R.string.template_zhipu, "https://open.bigmodel.cn/api/paas/v4"),
    ProviderTemplate(
        id = "siliconflow",
        nameRes = R.string.template_siliconflow,
        baseUrl = "https://api.siliconflow.cn/v1",
        kinds = ProviderKind.entries.toSet(),
        chatModel = "Qwen/Qwen2.5-7B-Instruct",
        asrModel = "FunAudioLLM/SenseVoiceSmall",
        ttsModel = "FunAudioLLM/CosyVoice2-0.5B",
        ttsVoice = "FunAudioLLM/CosyVoice2-0.5B:anna",
    ),
    ProviderTemplate(
        id = "qwen_livetranslate",
        nameRes = R.string.template_qwen_livetranslate,
        baseUrl = "https://dashscope.aliyuncs.com/api-ws/v1",
        kinds = setOf(ProviderKind.S2S),
        s2sModel = "qwen3.8-livetranslate-flash-realtime",
        realtimeWsUrl = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime",
    ),
    ProviderTemplate("openrouter", R.string.template_openrouter, "https://openrouter.ai/api/v1"),
    ProviderTemplate("groq", R.string.template_groq, "https://api.groq.com/openai/v1"),
    ProviderTemplate("ollama", R.string.template_ollama, "http://127.0.0.1:11434/v1"),
    ProviderTemplate("lm_studio", R.string.template_lm_studio, "http://127.0.0.1:1234/v1"),
    ProviderTemplate("custom", R.string.template_custom, ""),
)
