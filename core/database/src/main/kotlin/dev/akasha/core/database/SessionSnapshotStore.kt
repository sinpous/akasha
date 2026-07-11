package dev.akasha.core.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.Transaction
import dev.akasha.core.common.TextRedactor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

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
    suspend fun deleteAll() = Unit
    suspend fun exportJson(): String = "{\"snapshotAtMs\":null,\"utterances\":[]}"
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

    @Query("DELETE FROM session_snapshots")
    suspend fun deleteAll()

    @Transaction
    suspend fun replace(rows: List<SessionSnapshotEntity>, snapshotAtMs: Long) {
        if (rows.isNotEmpty()) insert(rows)
        deleteOtherSnapshots(snapshotAtMs)
    }
}

class RoomSessionSnapshotStore private constructor(
    private val dao: SessionSnapshotDao,
    private val redactor: TextRedactor = TextRedactor(),
) : SessionSnapshotStore {
    override suspend fun save(snapshot: SessionSnapshot) {
        dao.replace(snapshot.utterances.map { it.toEntity(snapshot.snapshotAtMs, redactor) }, snapshot.snapshotAtMs)
    }

    override suspend fun latest(): SessionSnapshot? {
        val timestamp = dao.latestTimestamp() ?: return null
        return SessionSnapshot(timestamp, dao.rows(timestamp).map(SessionSnapshotEntity::toModel))
    }

    override suspend fun deleteAll() = dao.deleteAll()

    override suspend fun exportJson(): String {
        val snapshot = latest()
        return buildJsonObject {
            put("snapshotAtMs", snapshot?.let { JsonPrimitive(it.snapshotAtMs) } ?: JsonNull)
            put("utterances", JsonArray(snapshot?.utterances.orEmpty().map { row ->
                buildJsonObject {
                    put("utteranceId", JsonPrimitive(row.utteranceId))
                    put("sourceText", JsonPrimitive(row.sourceText))
                    put("translatedText", row.translatedText?.let(::JsonPrimitive) ?: JsonNull)
                    put("explanation", row.explanation?.let(::JsonPrimitive) ?: JsonNull)
                    put("startMs", JsonPrimitive(row.startMs))
                    put("endMs", JsonPrimitive(row.endMs))
                }
            }))
        }.toString()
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

private fun SnapshotUtterance.toEntity(snapshotAtMs: Long, redactor: TextRedactor) = SessionSnapshotEntity(
    snapshotAtMs,
    utteranceId,
    redactor.redact(sourceText),
    translatedText?.let(redactor::redact),
    explanation?.let(redactor::redact),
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
