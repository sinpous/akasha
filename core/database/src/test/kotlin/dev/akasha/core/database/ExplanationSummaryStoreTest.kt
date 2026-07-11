package dev.akasha.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExplanationSummaryStoreTest {
    @Test
    fun `retains only latest ten summaries without source text`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AkashaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val store = RoomExplanationSummaryStore.fromDao(database.explanationSummaries())

        repeat(12) { index ->
            store.remember(ExplanationSummary("u$index", "summary-$index", index.toLong()))
        }

        assertEquals((2..11).map { "summary-$it" }, store.recent().map { it.summary })
        database.close()
    }
}
