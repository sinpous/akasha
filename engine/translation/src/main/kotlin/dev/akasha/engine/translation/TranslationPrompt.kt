package dev.akasha.engine.translation

import android.content.Context
import dev.akasha.core.model.ChatMessage
import dev.akasha.core.model.ChatRole

/** Builds provider-neutral translation chat messages. */
class TranslationPrompt(private val systemPrompt: String) {
    /** Builds a request with three confirmed pairs and merged glossary entries. */
    fun messages(
        sourceText: String,
        context: List<TranslationContext>,
        hotWords: List<String>,
        userGlossary: Map<String, String>,
    ): List<ChatMessage> = buildList {
        add(ChatMessage(ChatRole.SYSTEM, systemPrompt.trim()))
        context.takeLast(CONTEXT_SIZE).forEach { pair ->
            add(ChatMessage(ChatRole.USER, pair.source))
            add(ChatMessage(ChatRole.ASSISTANT, pair.translation))
        }
        val glossary = linkedMapOf<String, String>().apply {
            hotWords.filter(String::isNotBlank).forEach { put(it, it) }
            putAll(userGlossary.filterKeys(String::isNotBlank))
        }.entries.take(ContextGlossarySelector.MAX_INJECTED)
        val suffix = if (glossary.isEmpty()) "" else glossary.joinToString(
            prefix = "\n\nGlossary: ",
            separator = "; ",
        ) { (source, target) -> "$source=$target" }
        add(ChatMessage(ChatRole.USER, sourceText + suffix))
    }

    companion object {
        private const val CONTEXT_SIZE = 3

        /** Loads the default prompt shipped in this module. */
        fun fromAssets(context: Context): TranslationPrompt = TranslationPrompt(
            context.assets.open("prompts/translate_zh_en.md").bufferedReader().use { it.readText() },
        )
    }
}
