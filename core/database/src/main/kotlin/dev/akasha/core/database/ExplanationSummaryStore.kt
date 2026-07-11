package dev.akasha.core.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.akasha.core.common.TextRedactor

/** Persisted explanation memory without original utterance text. */
data class ExplanationSummary(
    val utteranceId: String,
    val summary: String,
    val createdAtMs: Long,
)

/** Rolling explanation memory consumed by the T3 agent. */
interface ExplanationSummaryStore {
    /** Returns summaries oldest-to-newest, capped by [limit]. */
    suspend fun recent(limit: Int = 10): List<ExplanationSummary>

    /** Stores one summary and removes entries beyond the latest ten. */
    suspend fun remember(summary: ExplanationSummary)
}

@Entity(tableName = "explanation_summaries", primaryKeys = ["utteranceId"])
internal data class ExplanationSummaryEntity(
    val utteranceId: String,
    val summary: String,
    val createdAtMs: Long,
)

@Dao
internal interface ExplanationSummaryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ExplanationSummaryEntity)

    @Query("SELECT * FROM explanation_summaries ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<ExplanationSummaryEntity>

    @Query(
        "DELETE FROM explanation_summaries WHERE utteranceId NOT IN " +
            "(SELECT utteranceId FROM explanation_summaries ORDER BY createdAtMs DESC LIMIT :keep)",
    )
    suspend fun trimToLatest(keep: Int)
}

@Database(
    entities = [ExplanationSummaryEntity::class, SessionSnapshotEntity::class],
    version = 2,
    exportSchema = false,
)
internal abstract class AkashaDatabase : RoomDatabase() {
    abstract fun explanationSummaries(): ExplanationSummaryDao
    abstract fun sessionSnapshots(): SessionSnapshotDao
}

/** Room implementation retaining only compact explanation summaries. */
class RoomExplanationSummaryStore private constructor(
    private val dao: ExplanationSummaryDao,
    private val redactor: TextRedactor = TextRedactor(),
) : ExplanationSummaryStore {
    override suspend fun recent(limit: Int): List<ExplanationSummary> {
        require(limit > 0)
        return dao.recent(limit.coerceAtMost(MAX_SUMMARIES)).asReversed().map { entity ->
            ExplanationSummary(entity.utteranceId, entity.summary, entity.createdAtMs)
        }
    }

    override suspend fun remember(summary: ExplanationSummary) {
        dao.insert(ExplanationSummaryEntity(summary.utteranceId, redactor.redact(summary.summary), summary.createdAtMs))
        dao.trimToLatest(MAX_SUMMARIES)
    }

    companion object {
        private const val MAX_SUMMARIES = 10

        /** Opens the application summary database. */
        fun create(context: Context): RoomExplanationSummaryStore {
            val database = Room.databaseBuilder(
                context.applicationContext,
                AkashaDatabase::class.java,
                "akasha.db",
            ).addMigrations(MIGRATION_1_2).build()
            return RoomExplanationSummaryStore(database.explanationSummaries())
        }

        internal fun fromDao(dao: ExplanationSummaryDao) = RoomExplanationSummaryStore(dao)

        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS session_snapshots (" +
                        "snapshotAtMs INTEGER NOT NULL, utteranceId TEXT NOT NULL, " +
                        "sourceText TEXT NOT NULL, translatedText TEXT, explanation TEXT, " +
                        "startMs INTEGER NOT NULL, endMs INTEGER NOT NULL, " +
                        "asrState TEXT NOT NULL, mtState TEXT NOT NULL, explainState TEXT NOT NULL, " +
                        "PRIMARY KEY(snapshotAtMs, utteranceId))",
                )
            }
        }
    }
}
