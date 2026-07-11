package dev.akasha.engine.translation

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val mutex = Mutex()

    suspend fun entries(): List<GlossaryEntry> = withContext(Dispatchers.IO) {
        mutex.withLock { normalize(read()) }
    }

    suspend fun replace(entries: List<GlossaryEntry>): List<GlossaryEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            normalize(entries).also(::write)
        }
    }

    suspend fun upsert(
        entry: GlossaryEntry,
        previousSource: String? = null,
    ): List<GlossaryEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            requireValid(entry)
            val previousKey = previousSource?.normalizedKey()
            val newKey = entry.source.normalizedKey()
            val updated = normalize(
                read().filterNot { existing ->
                    val key = existing.source.normalizedKey()
                    key == newKey || (previousKey != null && key == previousKey)
                } + entry,
            )
            updated.also(::write)
        }
    }

    suspend fun remove(source: String): List<GlossaryEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = source.normalizedKey()
            val updated = normalize(read().filterNot { it.source.normalizedKey() == key })
            updated.also(::write)
        }
    }

    suspend fun sync(source: GlossarySyncSource): List<GlossaryEntry> {
        val local = entries()
        val remote = source.exchange(local)
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                normalize(read() + remote).also(::write)
            }
        }
    }

    private fun normalize(entries: List<GlossaryEntry>): List<GlossaryEntry> = entries.asSequence()
        .mapNotNull(::normalizedOrNull)
        .groupBy { it.source.normalizedKey() }
        .values.map { versions -> versions.maxBy(GlossaryEntry::updatedAtMs) }
        .sortedByDescending(GlossaryEntry::updatedAtMs)
        .take(MAX_ENTRIES)
        .toList()

    private fun normalizedOrNull(entry: GlossaryEntry): GlossaryEntry? {
        val source = entry.source.trim()
        val target = entry.target.trim()
        if (source.isBlank() || target.isBlank() ||
            source.length > MAX_SOURCE_LENGTH || target.length > MAX_TARGET_LENGTH ||
            source.hasLineBreak() || target.hasLineBreak() || entry.updatedAtMs < 0
        ) {
            return null
        }
        return entry.copy(source = source, target = target)
    }

    private fun requireValid(entry: GlossaryEntry) {
        requireNotNull(normalizedOrNull(entry)) {
            "Glossary terms must be non-blank, single-line, within length limits, and have a valid timestamp"
        }
    }

    private fun read(): List<GlossaryEntry> = if (!file.isFile) emptyList() else runCatching {
        json.decodeFromString<List<GlossaryEntry>>(file.readText())
    }.getOrDefault(emptyList())

    private fun write(entries: List<GlossaryEntry>) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(json.encodeToString(entries))
        check(temporary.renameTo(file) || run { file.writeText(temporary.readText()); temporary.delete(); true })
    }

    companion object {
        const val MAX_ENTRIES = 5_000
        const val MAX_SOURCE_LENGTH = 120
        const val MAX_TARGET_LENGTH = 240
    }
}

private fun String.normalizedKey(): String = trim().lowercase()
private fun String.hasLineBreak(): Boolean = any { it == '\n' || it == '\r' }
