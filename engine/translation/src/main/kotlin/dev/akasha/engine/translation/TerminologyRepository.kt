package dev.akasha.engine.translation

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class GlossaryEntry(
    val source: String,
    val target: String,
    val updatedAtMs: Long,
)

/** Explicit opt-in sync boundary; implementations may call a user-controlled backend. */
fun interface GlossarySyncSource {
    suspend fun exchange(local: List<GlossaryEntry>): List<GlossaryEntry>
}

/** File-backed glossary capped at 5,000 entries. No background network work is performed. */
class TerminologyRepository(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    suspend fun entries(): List<GlossaryEntry> = withContext(Dispatchers.IO) { read() }

    suspend fun replace(entries: List<GlossaryEntry>) = withContext(Dispatchers.IO) {
        write(normalize(entries))
    }

    suspend fun sync(source: GlossarySyncSource): List<GlossaryEntry> {
        val merged = (entries() + source.exchange(entries()))
            .groupBy { it.source.trim().lowercase() }
            .values.map { versions -> versions.maxBy(GlossaryEntry::updatedAtMs) }
        replace(merged)
        return entries()
    }

    private fun normalize(entries: List<GlossaryEntry>): List<GlossaryEntry> = entries
        .filter { it.source.isNotBlank() && it.target.isNotBlank() }
        .distinctBy { it.source.trim().lowercase() }
        .sortedByDescending(GlossaryEntry::updatedAtMs)
        .take(MAX_ENTRIES)

    private fun read(): List<GlossaryEntry> = if (!file.isFile) emptyList() else runCatching {
        json.decodeFromString<List<GlossaryEntry>>(file.readText())
    }.getOrDefault(emptyList())

    private fun write(entries: List<GlossaryEntry>) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(json.encodeToString(entries))
        check(temporary.renameTo(file) || run { file.writeText(temporary.readText()); temporary.delete(); true })
    }

    companion object { const val MAX_ENTRIES = 5_000 }
}
