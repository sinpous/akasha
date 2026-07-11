package dev.akasha.engine.translation

import java.nio.file.Files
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

    @Test fun `selector injects no more than thirty relevant terms`() {
        val entries = (1..50).map { GlossaryEntry("term$it", "target$it", it.toLong()) }
        val selected = ContextGlossarySelector.select(entries.joinToString(" ") { it.source }, entries)
        assertEquals(30, selected.hotWords.size)
        assertTrue(selected.translations.keys.containsAll(selected.hotWords))
    }
}
