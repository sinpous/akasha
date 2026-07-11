package dev.akasha.engine.translation

import dev.akasha.provider.api.LlmProvider

/** One ordered cloud or local-chat translation backend. */
data class TranslationBackend(val provider: LlmProvider, val model: String)

/** Optional offline machine translation fallback. */
fun interface LocalMachineTranslator {
    /** Translates Chinese text, returning failure when the local model is unavailable. */
    suspend fun translate(text: String): Result<String>
}

/** Incremental state emitted for one stable subtitle item. */
sealed interface TranslationEvent {
    val key: String
    val sourceText: String
    val isDraft: Boolean

    data class Started(
        override val key: String,
        override val sourceText: String,
        override val isDraft: Boolean,
    ) : TranslationEvent

    data class Delta(
        override val key: String,
        override val sourceText: String,
        override val isDraft: Boolean,
        val translatedText: String,
    ) : TranslationEvent

    data class Completed(
        override val key: String,
        override val sourceText: String,
        override val isDraft: Boolean,
        val translatedText: String,
    ) : TranslationEvent

    data class Unavailable(
        override val key: String,
        override val sourceText: String,
        override val isDraft: Boolean,
    ) : TranslationEvent

    data class Dropped(
        override val key: String,
        override val sourceText: String,
        override val isDraft: Boolean,
    ) : TranslationEvent
}

/** A confirmed source/translation pair retained for pronoun and terminology consistency. */
data class TranslationContext(val source: String, val translation: String)
