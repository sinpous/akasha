package dev.akasha.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SessionSnapshotStoreTest {
    private lateinit var database: AkashaDatabase
    private lateinit var store: RoomSessionSnapshotStore

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AkashaDatabase::class.java,
        ).allowMainThreadQueries().build()
        store = RoomSessionSnapshotStore.fromDao(database.sessionSnapshots())
    }

    @After fun tearDown() = database.close()

    @Test
    fun `save atomically replaces the previous snapshot`() = runTest {
        store.save(SessionSnapshot(1, listOf(row("old", 0))))
        store.save(SessionSnapshot(2, listOf(row("new", 10), row("newer", 20))))
        val latest = requireNotNull(store.latest())
        assertEquals(2, latest.snapshotAtMs)
        assertEquals(listOf("new", "newer"), latest.utterances.map(SnapshotUtterance::utteranceId))
    }

    @Test
    fun `redacts source text before persistence`() = runTest {
        store.save(SessionSnapshot(1, listOf(row("person@example.com", 0))))

        assertEquals("[EMAIL]", store.latest()?.utterances?.single()?.sourceText)
    }

    private fun row(id: String, start: Long) = SnapshotUtterance(
        id, id, null, null, start, start + 5, "Final", "Pending", "Disabled",
    )
}
