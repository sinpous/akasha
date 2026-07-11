package dev.akasha.engine.translation

import kotlin.math.ln

data class SelectedGlossary(val hotWords: List<String>, val translations: Map<String, String>)

fun interface GlossarySelector {
    fun select(context: String): SelectedGlossary

    companion object {
        val Empty = GlossarySelector { SelectedGlossary(emptyList(), emptyMap()) }
    }
}

/** Selects at most 30 context-relevant terms using deterministic TF-IDF scoring. */
object ContextGlossarySelector {
    fun select(context: String, entries: List<GlossaryEntry>, limit: Int = MAX_INJECTED): SelectedGlossary {
        require(limit in 1..MAX_INJECTED)
        val documents = context.split(SENTENCE_BOUNDARY).filter(String::isNotBlank).ifEmpty { listOf(context) }
        val normalized = context.lowercase()
        val scored = entries.asSequence().mapNotNull { entry ->
            val term = entry.source.trim().lowercase()
            if (term.isEmpty()) return@mapNotNull null
            val frequency = normalized.windowed(term.length, 1).count { it == term }
            if (frequency == 0) return@mapNotNull null
            val documentFrequency = documents.count { it.lowercase().contains(term) }.coerceAtLeast(1)
            val inverseDocumentFrequency = ln((documents.size + 1.0) / documentFrequency) + 1.0
            entry to frequency * inverseDocumentFrequency
        }.sortedWith(compareByDescending<Pair<GlossaryEntry, Double>> { it.second }
            .thenByDescending { it.first.updatedAtMs }
            .thenBy { it.first.source })
            .take(limit).map(Pair<GlossaryEntry, Double>::first).toList()
        return SelectedGlossary(scored.map(GlossaryEntry::source), scored.associate { it.source to it.target })
    }

    const val MAX_INJECTED = 30
    private val SENTENCE_BOUNDARY = Regex("[。！？!?\\n]+")
}
