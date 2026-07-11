package dev.akasha.core.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.Transaction

data class SnapshotUtterance(
    val utteranceId: String,
    val sourceText: String,
    val translatedText: String?,
    val explanation: String?,
    val startMs: Long,
    val endMs: Long,
    val asrState: String,
    val mtState: String,
    val explainState: String,
)

data class SessionSnapshot(val snapshotAtMs: Long, val utterances: List<SnapshotUtterance>)

interface SessionSnapshotStore {
    suspend fun save(snapshot: SessionSnapshot)
    suspend fun latest(): SessionSnapshot?
}

@Entity(tableName = "session_snapshots", primaryKeys = ["snapshotAtMs", "utteranceId"])
internal data class SessionSnapshotEntity(
    val snapshotAtMs: Long,
    val utteranceId: String,
    val sourceText: String,
    val translatedText: String?,
    val explanation: String?,
    val startMs: Long,
    val endMs: Long,
    val asrState: String,
    val mtState: String,
    val explainState: String,
)

@Dao
internal interface SessionSnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rows: List<SessionSnapshotEntity>)

    @Query("DELETE FROM session_snapshots WHERE snapshotAtMs != :snapshotAtMs")
    suspend fun deleteOtherSnapshots(snapshotAtMs: Long)

    @Query("SELECT MAX(snapshotAtMs) FROM session_snapshots")
    suspend fun latestTimestamp(): Long?

    @Query("SELECT * FROM session_snapshots WHERE snapshotAtMs = :timestamp ORDER BY startMs")
    suspend fun rows(timestamp: Long): List<SessionSnapshotEntity>

    @Transaction
    suspend fun replace(rows: List<SessionSnapshotEntity>, snapshotAtMs: Long) {
        if (rows.isNotEmpty()) insert(rows)
        deleteOtherSnapshots(snapshotAtMs)
    }
}

class RoomSessionSnapshotStore private constructor(private val dao: SessionSnapshotDao) : SessionSnapshotStore {
    override suspend fun save(snapshot: SessionSnapshot) {
        dao.replace(snapshot.utterances.map { it.toEntity(snapshot.snapshotAtMs) }, snapshot.snapshotAtMs)
    }

    override suspend fun latest(): SessionSnapshot? {
        val timestamp = dao.latestTimestamp() ?: return null
        return SessionSnapshot(timestamp, dao.rows(timestamp).map(SessionSnapshotEntity::toModel))
    }

    companion object {
        fun create(context: Context): RoomSessionSnapshotStore {
            val database = Room.databaseBuilder(
                context.applicationContext,
                AkashaDatabase::class.java,
                "akasha.db",
            ).addMigrations(RoomExplanationSummaryStore.MIGRATION_1_2).build()
            return RoomSessionSnapshotStore(database.sessionSnapshots())
        }

        internal fun fromDao(dao: SessionSnapshotDao) = RoomSessionSnapshotStore(dao)
    }
}

private fun SnapshotUtterance.toEntity(snapshotAtMs: Long) = SessionSnapshotEntity(
    snapshotAtMs,
    utteranceId,
    sourceText,
    translatedText,
    explanation,
    startMs,
    endMs,
    asrState,
    mtState,
    explainState,
)

private fun SessionSnapshotEntity.toModel() = SnapshotUtterance(
    utteranceId,
    sourceText,
    translatedText,
    explanation,
    startMs,
    endMs,
    asrState,
    mtState,
    explainState,
)
