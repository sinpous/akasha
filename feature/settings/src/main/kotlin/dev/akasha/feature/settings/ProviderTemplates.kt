package dev.akasha.feature.settings

import androidx.annotation.StringRes

internal data class ProviderTemplate(
    val id: String,
    @StringRes val nameRes: Int,
    val baseUrl: String,
)

internal val providerTemplates = listOf(
    ProviderTemplate("openai", R.string.template_openai, "https://api.openai.com/v1"),
    ProviderTemplate("deepseek", R.string.template_deepseek, "https://api.deepseek.com/v1"),
    ProviderTemplate("moonshot", R.string.template_moonshot, "https://api.moonshot.cn/v1"),
    ProviderTemplate("zhipu", R.string.template_zhipu, "https://open.bigmodel.cn/api/paas/v4"),
    ProviderTemplate("siliconflow", R.string.template_siliconflow, "https://api.siliconflow.cn/v1"),
    ProviderTemplate("openrouter", R.string.template_openrouter, "https://openrouter.ai/api/v1"),
    ProviderTemplate("groq", R.string.template_groq, "https://api.groq.com/openai/v1"),
    ProviderTemplate("ollama", R.string.template_ollama, "http://127.0.0.1:11434/v1"),
    ProviderTemplate("lm_studio", R.string.template_lm_studio, "http://127.0.0.1:1234/v1"),
    ProviderTemplate("custom", R.string.template_custom, ""),
)
