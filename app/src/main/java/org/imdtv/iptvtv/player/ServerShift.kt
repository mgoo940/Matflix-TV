package org.imdtv.iptvtv.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** A Dispatcharr channel live pause can be kept for on its server: the playlist's server and API key, and the channel's id there. */
data class ServerPauseTarget(val base: String, val key: String, val serverChannel: Long)

/** The server recording a pause plays from: [owned] = made for the pause (deleted after), else one the user was already making. */
data class ServerPauseRec(val id: Long, val owned: Boolean, val end: Long)

/** What live pause asks of the server (the app's [org.imdtv.iptvtv.recording.ServerRecordings], one Dispatcharr client). */
interface ServerPauseApi {
    suspend fun beginPause(t: ServerPauseTarget, minutes: Int): ServerPauseRec
    suspend fun extendPause(t: ServerPauseTarget, r: ServerPauseRec, minutes: Int)
    suspend fun endPause(t: ServerPauseTarget, r: ServerPauseRec)
}

/**
 * Live pause kept by a Dispatcharr server (Save live pause to: Dispatcharr). Nothing is kept until Pause: then the server
 * records the channel from now, and play goes on from that recording (an HLS playlist that grows) behind live. Going back to
 * live, another channel or leaving the player closes this; a recording made for the pause is then deleted.
 */
class ServerShift(val target: ServerPauseTarget, private val api: ServerPauseApi, private val scope: CoroutineScope, private val minutes: Int) : LiveBuffer {
    override val broken = false

    /** When the frame held on screen was live (Pause on the live stream); null = never paused. */
    var pausedAt: Long? = null
    /** The player plays the recording (not the live stream). */
    var onRecording = false
    /** How far behind live to start the recording at, once its playlist is known; null = no seek pending. */
    var wantBehind: Long? = null
    /** Loads of the recording that failed while its first segments may not be there yet. */
    var reloads = 0
    /** When the recording was asked for. */
    var askedAt = 0L
    @Volatile var rec: ServerPauseRec? = null
        private set
    private var job: Deferred<ServerPauseRec>? = null
    @Volatile private var closed = false
    private var extending = false

    /** The pause's recording: asked for once (the first Pause), then the same answer. */
    fun recording(): Deferred<ServerPauseRec> = job ?: scope.async { api.beginPause(target, minutes).also { rec = it } }.also { job = it; askedAt = System.currentTimeMillis() }

    /** Keeps the recording going while it's watched: [minutes] more once it's within 5 min of its end. */
    fun keepGoing(now: Long = System.currentTimeMillis()) {
        val r = rec?.takeIf { it.owned } ?: return // the user's own recording keeps its own end
        if (extending || closed || r.end - now > 5 * 60_000L) return
        extending = true
        scope.launch {
            runCatching { api.extendPause(target, r, minutes) }.onSuccess { if (rec === r) rec = r.copy(end = r.end + minutes * 60_000L) }
            extending = false
        }
    }

    override fun close() {
        closed = true
        val j = job ?: return
        // Not cancelled with the player: a pause recording still being made is deleted once it exists.
        scope.launch { runCatching { api.endPause(target, j.await()) } }
    }
}
