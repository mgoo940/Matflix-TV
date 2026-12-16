package org.imdtv.iptvtv.recording

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

enum class RecStatus { SCHEDULED, RECORDING, DONE, STOPPED, FAILED, SKIPPED, MISSED }
/**
 * Save to. SERVER: a Dispatcharr playlist's recordings are made by its server (with its API key); other playlists'
 * channels, which have no server to ask, record on this box's internal storage.
 */
enum class RecStorage { INTERNAL, USB, SMB, SERVER }

/** One recording, scheduled or made. No foreign keys: rows (and their files) outlive deleted playlists and channels. */
@Entity(tableName = "recording", indices = [Index("status"), Index("scheduledStart")])
data class RecordingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val providerId: Long,
    val channelId: Long?,
    val channelName: String,
    val channelLogo: String?,
    val title: String,
    val description: String?,
    /** With padding. */
    val scheduledStart: Long,
    val scheduledEnd: Long,
    /** The guide programme's start (null for Record now): marks the programme as scheduled in menus and the guide. */
    val programmeStart: Long?,
    val actualStart: Long? = null,
    val actualEnd: Long? = null,
    val status: RecStatus = RecStatus.SCHEDULED,
    val statusReason: String? = null,
    /** Set when recording starts: Save to may change in between. */
    val storage: RecStorage? = null,
    /** A file path, or smb://server/share/path. */
    val location: String? = null,
    val bytes: Long = 0,
    val positionMs: Long = 0,
    /** "Keep watching" was picked at the 1-minute warning. */
    val skipAsked: Boolean = false,
    /** Scheduled by a series rule ([org.imdtv.iptvtv.data.db.SeriesRuleEntity]); null = one programme. */
    val seriesRuleId: Long? = null,
    /** Which episode this is ([Series.episodeKey]): New episodes only records each once. */
    val episodeKey: String? = null,
    /** A Dispatcharr server recording's id there: the row mirrors the server's list (never armed or recorded here). */
    val serverId: Long? = null,
)

@Dao
interface RecordingDao {
    @Insert suspend fun insert(r: RecordingEntity): Long
    @Update suspend fun update(r: RecordingEntity)
    @Query("SELECT * FROM recording WHERE id = :id") suspend fun get(id: Long): RecordingEntity?
    @Query("DELETE FROM recording WHERE id = :id") suspend fun delete(id: Long)

    /** Recording and scheduled first (soonest first), then the rest newest first. */
    @Query("""SELECT * FROM recording ORDER BY CASE WHEN status IN ('RECORDING','SCHEDULED') THEN 0 ELSE 1 END,
        CASE WHEN status IN ('RECORDING','SCHEDULED') THEN scheduledStart ELSE -COALESCE(actualStart, scheduledStart) END""")
    fun observeAll(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recording WHERE seriesRuleId = :rule") suspend fun ofRule(rule: Long): List<RecordingEntity>
    /** The box's own recordings only (server ones are made by the server). */
    @Query("SELECT * FROM recording WHERE status IN (:s) AND serverId IS NULL") suspend fun withStatus(vararg s: RecStatus): List<RecordingEntity>
    @Query("SELECT * FROM recording WHERE channelId = :channelId AND status IN (:statuses) AND serverId IS NULL ORDER BY scheduledStart")
    suspend fun onChannel(channelId: Long, statuses: List<RecStatus>): List<RecordingEntity>
    /** The box's and the Dispatcharr server's (the guide's Cancel / Stop recording). */
    @Query("SELECT * FROM recording WHERE channelId = :channelId AND status IN (:statuses) ORDER BY scheduledStart")
    suspend fun onChannelAny(channelId: Long, statuses: List<RecStatus>): List<RecordingEntity>
    @Query("SELECT * FROM recording WHERE providerId = :providerId AND serverId IS NOT NULL") suspend fun serverRows(providerId: Long): List<RecordingEntity>
    @Query("SELECT * FROM recording WHERE serverId IS NOT NULL") suspend fun allServerRows(): List<RecordingEntity>
    @Query("UPDATE recording SET positionMs = :ms WHERE id = :id") suspend fun setPosition(id: Long, ms: Long)
    @Query("UPDATE recording SET bytes = :bytes WHERE id = :id") suspend fun setBytes(id: Long, bytes: Long)
}

/** Saved from catch-up (#103): the programme had ended when the saving started. */
val RecordingEntity.fromCatchUp get() = actualStart?.let { scheduledEnd <= it } == true
