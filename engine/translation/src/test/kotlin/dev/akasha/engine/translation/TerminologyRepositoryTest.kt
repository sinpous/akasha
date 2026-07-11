package dev.akasha.engine.translation

import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TerminologyRepositoryTest {
    @Test fun `local glossary is capped at five thousand entries`() = runTest {
        val file = Files.createTempFile("glossary", ".json").toFile().apply { delete() }
        val repository = TerminologyRepository(file)
        repository.replace((0..5_100).map { GlossaryEntry("term$it", "value$it", it.toLong()) })
        assertEquals(5_000, repository.entries().size)
        file.delete()
    }

    @Test fun `sync keeps latest version`() = runTest {
        val file = Files.createTempFile("glossary", ".json").toFile().apply { delete() }
        val repository = TerminologyRepository(file)
        repository.replace(listOf(GlossaryEntry("Akasha", "old", 1)))
        val result = repository.sync { listOf(GlossaryEntry("akasha", "new", 2)) }
        assertEquals("new", result.single().target)
        file.delete()
    }

    @Test fun `sync response does not overwrite an entry added while exchange is in flight`() = runTest {
        val file = Files.createTempFile("glossary", ".json").toFile().apply { delete() }
        val repository = TerminologyRepository(file)
        repository.replace(listOf(GlossaryEntry("Akasha", "old", 1)))
        val exchangeStarted = CompletableDeferred<Unit>()
        val releaseExchange = CompletableDeferred<Unit>()
        val sync = async {
            repository.sync {
                exchangeStarted.complete(Unit)
                releaseExchange.await()
                listOf(GlossaryEntry("akasha", "new", 2))
            }
        }

        exchangeStarted.await()
        repository.upsert(GlossaryEntry("GPU", "图形处理器", 3))
        releaseExchange.complete(Unit)

        assertEquals(listOf("GPU", "akasha"), sync.await().map(GlossaryEntry::source))
        file.delete()
    }

    @Test fun `upsert rename and remove are case insensitive and trim persisted values`() = runTest {
        val file = Files.createTempFile("glossary", ".json").toFile().apply { delete() }
        val repository = TerminologyRepository(file)

        repository.upsert(GlossaryEntry("  Akasha  ", "  阿卡夏  ", 1))
        repository.upsert(GlossaryEntry("Tensor", "张量", 2), previousSource = "AKASHA")

        assertEquals(listOf(GlossaryEntry("Tensor", "张量", 2)), repository.entries())
        assertTrue(repository.remove(" tensor ").isEmpty())
        file.delete()
    }

    @Test fun `newest duplicate wins and invalid editor input is rejected`() = runTest {
        val file = Files.createTempFile("glossary", ".json").toFile().apply { delete() }
        val repository = TerminologyRepository(file)

        val replaced = repository.replace(
            listOf(
                GlossaryEntry("GPU", "old", 1),
                GlossaryEntry(" gpu ", "new", 2),
                GlossaryEntry("bad\nterm", "ignored", 3),
            ),
        )

        assertEquals(listOf(GlossaryEntry("gpu", "new", 2)), replaced)
        assertTrue(repository.runCatching {
            upsert(GlossaryEntry("bad\nterm", "value", 4))
        }.exceptionOrNull() is IllegalArgumentException)
        file.delete()
    }

    @Test fun `selector injects no more than thirty relevant terms`() {
        val entries = (1..50).map { GlossaryEntry("term$it", "target$it", it.toLong()) }
        val selected = ContextGlossarySelector.select(entries.joinToString(" ") { it.source }, entries)
        assertEquals(30, selected.hotWords.size)
        assertTrue(selected.translations.keys.containsAll(selected.hotWords))
    }
}
