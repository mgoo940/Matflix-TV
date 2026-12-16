package org.imdtv.iptvtv.recording

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.source.DispatcharrDvr
import org.imdtv.iptvtv.data.source.ServerRecording

/** Where a Dispatcharr playlist's recordings are made: its server address and API key. */
data class DvrTarget(val providerId: Long, val base: String, val key: String)

/**
 * Recordings made by a Dispatcharr server (Settings › Recording › Save to: Dispatcharr server). The server records and keeps the files; the box
 * mirrors its list into `recording` rows ([RecordingEntity.serverId] set) so they show with the box's own in
 * Recordings, the guide and Home. The list is read when Recordings opens and after each action: nothing polls.
 */
class ServerRecordings(
    private val db: AppDatabase, private val api: DispatcharrDvr,
    /** This box's tag on its live pause recordings ([DispatcharrDvr.PAUSE_KEY]): another box's are never touched. */
    private val device: String = "",
    /** Settings › Recording › Save to is "Dispatcharr server". */
    private val toServer: suspend () -> Boolean,
) : org.imdtv.iptvtv.player.ServerPauseApi {
    private val dao = db.recordingDao()
    private val lock = Mutex()

    /** Recording on [providerId] goes to its server: Save to is Dispatcharr server and it's a Dispatcharr playlist with a key. */
    suspend fun target(providerId: Long): DvrTarget? = if (!toServer()) null else db.providerDao().get(providerId)?.let(::keyedOf)

    /** A server row's playlist (to play, stop or delete it): any Dispatcharr playlist with a key. */
    suspend fun keyed(providerId: Long): DvrTarget? = db.providerDao().get(providerId)?.let(::keyedOf)

    suspend fun schedule(t: DvrTarget, ch: ChannelEntity, title: String, desc: String?, start: Long, end: Long, programme: Boolean) {
        api.create(t.base, t.key, ch.remoteId.toLong(), start, end, title, desc, start.takeIf { programme }, end.takeIf { programme })
        refresh(t.providerId)
    }

    suspend fun recordSeries(t: DvrTarget, ch: ChannelEntity, title: String, newOnly: Boolean) {
        api.recordSeries(t.base, t.key, ch.remoteId.toLong(), title, newOnly)
        refresh(t.providerId)
    }

    /** Cancel (scheduled) or delete (finished, with its file on the server): the row goes once the server agrees. */
    suspend fun delete(r: RecordingEntity) {
        val id = r.serverId ?: return
        keyed(r.providerId)?.let { api.delete(it.base, it.key, id) }
        dao.delete(r.id)
    }

    suspend fun stop(r: RecordingEntity) {
        val id = r.serverId ?: return
        val t = keyed(r.providerId) ?: return
        api.stop(t.base, t.key, id)
        refresh(t.providerId)
    }

    /** (address, X-API-Key) to play server row [r]; null when its playlist or key is gone. */
    suspend fun playback(r: RecordingEntity): Pair<String, Map<String, String>>? {
        val id = r.serverId ?: return null
        val t = keyed(r.providerId) ?: return null
        return DispatcharrDvr.fileUrl(t.base, id) to mapOf("X-API-Key" to t.key)
    }

    /**
     * Reads the server list of every keyed Dispatcharr playlist (or just [only]) into rows. A server that can't be reached
     * keeps its rows as they were; a playlist whose key went keeps none. Throws the first failure after doing the rest.
     */
    suspend fun refresh(only: Long? = null) = lock.withLock {
        val providers = db.providerDao().all().filter { it.type == ProviderType.DISPATCHARR && (only == null || it.id == only) }
        var failure: Exception? = null
        for (p in providers) {
            val t = keyedOf(p)
            if (t == null) { dao.serverRows(p.id).forEach { dao.delete(it.id) }; continue }
            val list = try { api.list(t.base, t.key) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (failure == null) failure = e
                continue
            }
            val channels = db.channelDao().remoteIds(p.id).associate { it.remoteId to it.id }
            apply(p.id, list, dao.serverRows(p.id)) { remote -> channels[remote.toString()]?.let { db.channelDao().get(it) } }
        }
        // Rows of playlists that were removed: their recordings stay on the server.
        val ids = db.providerDao().ids().toSet()
        dao.allServerRows().filter { it.providerId !in ids }.forEach { dao.delete(it.id) }
        failure?.let { throw it }
    }

    // --- Live pause on the server (Settings › Recording › Save live pause to: Dispatcharr) ---

    /**
     * A recording to pause [t]'s channel into: one the server is already making of it (kept afterwards), else a new one from
     * now for [minutes], marked as this box's live pause.
     */
    override suspend fun beginPause(t: org.imdtv.iptvtv.player.ServerPauseTarget, minutes: Int): org.imdtv.iptvtv.player.ServerPauseRec {
        val now = System.currentTimeMillis()
        api.list(t.base, t.key).firstOrNull { it.channelId == t.serverChannel && it.pauseOf == null && it.status.equals("recording", true) && it.end > now + 60_000 }
            ?.let { return org.imdtv.iptvtv.player.ServerPauseRec(it.id, owned = false, end = it.end) }
        val end = now + minutes * 60_000L
        return org.imdtv.iptvtv.player.ServerPauseRec(api.createPause(t.base, t.key, t.serverChannel, end, device, now), owned = true, end = end)
    }

    override suspend fun extendPause(t: org.imdtv.iptvtv.player.ServerPauseTarget, r: org.imdtv.iptvtv.player.ServerPauseRec, minutes: Int) =
        api.extend(t.base, t.key, r.id, minutes)

    /** A live pause recording this box made goes (stopped and deleted with its files); a recording it only watched stays. */
    override suspend fun endPause(t: org.imdtv.iptvtv.player.ServerPauseTarget, r: org.imdtv.iptvtv.player.ServerPauseRec) {
        if (r.owned) api.delete(t.base, t.key, r.id)
    }

    /** At app start: this box's live pause recordings an earlier run left on any Dispatcharr server (killed app, no network). */
    suspend fun cleanPauses() {
        if (device.isBlank()) return
        for (p in db.providerDao().all()) {
            val t = keyedOf(p) ?: continue
            try {
                api.list(t.base, t.key).filter { it.pauseOf == device }.forEach { api.delete(t.base, t.key, it.id) }
            } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
        }
    }

    private suspend fun apply(providerId: Long, all: List<ServerRecording>, rows: List<RecordingEntity>, channel: suspend (Long) -> ChannelEntity?) {
        val bySrv = rows.associateBy { it.serverId }
        // Live pause recordings (any box's) are the player's, never Recordings'.
        val list = all.filter { it.pauseOf == null }
        for (s in list) {
            val old = bySrv[s.id]
            val row = rowOf(providerId, s, old, channel(s.channelId))
            if (old == null) dao.insert(row) else if (row != old) dao.update(row)
        }
        val keep = list.mapTo(HashSet()) { it.id }
        rows.filter { it.serverId !in keep }.forEach { dao.delete(it.id) }
    }

    companion object {
        fun keyedOf(p: ProviderEntity) =
            if (p.type == ProviderType.DISPATCHARR && p.dvrKey.isNotBlank()) DvrTarget(p.id, p.url.trimEnd('/'), p.dvrKey) else null

        /** The server's status as the box's. Interrupted keeps what was recorded, like Stopped. */
        fun statusOf(s: String): Pair<RecStatus, String?> = when (s.lowercase()) {
            "scheduled" -> RecStatus.SCHEDULED to null
            "recording" -> RecStatus.RECORDING to null
            "completed" -> RecStatus.DONE to null
            "stopped" -> RecStatus.STOPPED to null
            "interrupted" -> RecStatus.STOPPED to REASON_INTERRUPTED
            else -> RecStatus.FAILED to REASON_FAILED
        }

        /** [s] as a row (keeping [old]'s id and where it was left); the channel's name and logo from the playlist when it has it. */
        fun rowOf(providerId: Long, s: ServerRecording, old: RecordingEntity?, ch: ChannelEntity?, now: Long = System.currentTimeMillis()): RecordingEntity {
            val (listed, reason) = statusOf(s.status)
            // Record now: the server lists it as scheduled until its job starts, a moment later. Its time has come: recording.
            val status = if (listed == RecStatus.SCHEDULED && s.start <= now && now < s.end) RecStatus.RECORDING else listed
            val name = ch?.let { it.customName ?: it.name } ?: old?.channelName.orEmpty()
            val playable = status == RecStatus.DONE || status == RecStatus.STOPPED
            return RecordingEntity(
                id = old?.id ?: 0, providerId = providerId, channelId = ch?.id ?: old?.channelId, channelName = name,
                channelLogo = ch?.let { it.customLogo ?: it.logo } ?: old?.channelLogo,
                title = s.title ?: name, description = s.description,
                scheduledStart = s.start, scheduledEnd = s.end, programmeStart = s.programmeStart,
                actualStart = if (status == RecStatus.SCHEDULED) null else s.start,
                actualEnd = if (status == RecStatus.SCHEDULED || status == RecStatus.RECORDING) null else s.end,
                status = status, statusReason = reason,
                // The address is made when played (it needs the playlist's server and key); this marks it playable.
                location = if (playable) "server:${s.id}" else null,
                positionMs = old?.positionMs ?: 0, serverId = s.id,
            )
        }

        const val REASON_INTERRUPTED = "Interrupted on the server"
        const val REASON_FAILED = "Failed on the server"
    }
}
