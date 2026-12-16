package org.imdtv.iptvtv.recording

import kotlinx.coroutines.CoroutineScope
import org.imdtv.iptvtv.R
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.logos.shownLogo
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.dayDate

/**
 * Recording actions for the UI, the alarms and the player. The service does the recording; this decides whether a
 * recording may start (connection limit, decisions 8–10) and keeps the rows.
 */
class RecordingRepository(
    private val db: AppDatabase,
    private val settings: suspend () -> AppSettings,
    private val arm: (RecordingEntity) -> Unit,
    private val disarm: (Long) -> Unit,
    /** The login's stream limit, refreshed from the provider when it can be; null = unknown. */
    private val limitOf: suspend (providerId: Long) -> Int?,
    /** The last known limit, without a network call (the player guard runs on every play). */
    private val storedLimit: (providerId: Long) -> Int?,
    private val activeProviderId: () -> Long?,
    private val startService: (Long) -> Unit,
    private val stopService: (Long) -> Unit,
    private val stopPlayer: () -> Unit,
    /** The player is showing a provider stream (not a recording). */
    private val watching: () -> Boolean,
    private val scope: CoroutineScope,
    /** [ch]'s programmes in [from, to), offset-corrected as the guide shows them (series recording). */
    private val programmes: suspend (ChannelEntity, Long, Long) -> List<GuideProgramme> = { _, _, _ -> emptyList() },
    /** The app is in front (a series clash found after a guide update is then also told in a notice). */
    private val inFront: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
    /** Dispatcharr playlists set to Record to: Dispatcharr server (null: none, as in tests). */
    val server: ServerRecordings? = null,
) {
    private val dao = db.recordingDao()
    val prompt = MutableStateFlow<Prompt?>(null)
    /** Recordings the service is running now, by id (set by the service). */
    val running = MutableStateFlow<Map<Long, RecordingEntity>>(emptyMap())
    /** "Keep recording" was picked: further plays are refused with a notice, not asked again, until recordings end. */
    private var declined = false

    fun observe(): Flow<List<RecordingEntity>> = dao.observeAll()

    /** (channelId, programmeStart) of programmes scheduled or recording: the guide's red dot and the menus' mark. */
    fun marks(): Flow<Set<Pair<Long, Long>>> = dao.observeAll().map { l ->
        l.filter { it.status == RecStatus.SCHEDULED || it.status == RecStatus.RECORDING }
            .mapNotNullTo(HashSet()) { r -> r.channelId?.let { c -> r.programmeStart?.let { c to it } } }
    }

    /** Programme starts of series recordings scheduled or recording: the guide's double dot. */
    fun seriesMarks(): Flow<Set<Pair<Long, Long>>> = dao.observeAll().map { l ->
        l.filter { (it.status == RecStatus.SCHEDULED || it.status == RecStatus.RECORDING) && it.seriesRuleId != null }
            .mapNotNullTo(HashSet()) { r -> r.channelId?.let { c -> r.programmeStart?.let { c to it } } }
    }

    fun rules(): Flow<List<org.imdtv.iptvtv.data.db.SeriesRuleEntity>> = db.seriesRuleDao().observeAll()

    private fun row(ch: ChannelEntity, name: String, s: AppSettings, title: String, desc: String?, start: Long, end: Long, programmeStart: Long?) =
        RecordingEntity(providerId = ch.providerId, channelId = ch.id, channelName = name, channelLogo = shownLogo(ch, s.logoOrder),
            title = title, description = desc, scheduledStart = start, scheduledEnd = end, programmeStart = programmeStart)

    /** Scheduled and running recordings on [providerId] (they share its connections). */
    private suspend fun busyOn(providerId: Long) = dao.withStatus(RecStatus.SCHEDULED, RecStatus.RECORDING).filter { it.providerId == providerId }

    /** [p]'s recording window with padding (Start early / End late), starting no earlier than now. */
    private fun window(p: GuideProgramme, s: AppSettings) = maxOf(p.start - s.startEarlyMin * MIN, now()) to p.stop + s.endLateMin * MIN

    /** From now to the end of [current] (plus End late), or 4 hours without a guide. */
    suspend fun recordNow(ch: ChannelEntity, displayName: String, current: GuideProgramme?) {
        server?.target(ch.providerId)?.let { srv ->
            // Already recording this channel on the server (a second press before the button changed): not a second recording.
            val t0 = now()
            dao.onChannelAny(ch.id, listOf(RecStatus.SCHEDULED, RecStatus.RECORDING))
                .firstOrNull { it.serverId != null && it.scheduledStart <= t0 && t0 < it.scheduledEnd }
                ?.let { prompt.value = Prompt.Notice("Recording ${it.title}", res = R.string.vod_rec_srv_recording, args = listOf(it.title)); return }
            val title = current?.title ?: displayName
            // The server starts a start already passed now, and adds its own End late.
            return onServer(Prompt.Notice("Recording $title", res = R.string.vod_rec_srv_recording, args = listOf(title))) {
                server.schedule(srv, ch, title, current?.desc, current?.start ?: now(), current?.stop ?: (now() + NO_GUIDE_CAP), programme = current != null)
            }
        }
        val s = settings()
        val t = now()
        val r = row(ch, displayName, s, current?.title ?: "Live recording", current?.desc, t,
            current?.let { it.stop + s.endLateMin * MIN } ?: (t + NO_GUIDE_CAP), null)
        startNow(r, displayName)
    }

    /** A programme already shown, saved from catch-up now (#103). Uses a connection like Record now. */
    suspend fun recordCatchUp(ch: ChannelEntity, displayName: String, p: GuideProgramme) {
        val r = row(ch, displayName, settings(), p.title, p.desc, p.start, p.stop, null)
        startNow(r, displayName)
    }

    /** Starts [r] at once, if the login has a connection for it (asks before stopping what's playing). */
    private suspend fun startNow(r: RecordingEntity, displayName: String) {
        val others = runningOn(r.providerId)
        val w = watchingOn(r.providerId)
        suspend fun go() { val id = if (r.id == 0L) dao.insert(r) else r.id.also { dao.update(r.copy(statusReason = null)) }; if (started(r.copy(id = id))) prompt.value = Prompt.Notice("Recording ${r.title}", res = R.string.vod_rec_notice_recording, args = listOf(r.title)) }
        when (gate(limitFor(r.providerId), others.size + w, w)) {
            Gate.GO -> go()
            Gate.ASK -> prompt.value = Prompt.RecordNowStopsWatching(displayName) { stopPlayer(); scope.launch { go() } }
            Gate.NO_FREE -> prompt.value = Prompt.Notice("No free connection: ${others.first().title} is recording", res = R.string.vod_rec_notice_no_free, args = listOf(others.first().title))
        }
    }

    /** An interrupted catch-up download (#103): goes on from where it stopped, into the same file. */
    suspend fun resumeDownload(id: Long) {
        val r = dao.get(id)?.takeIf { it.fromCatchUp && it.status != RecStatus.RECORDING && it.location != null } ?: return
        startNow(r, r.channelName)
    }

    /**
     * Records [p] (padded by Start early / End late). When it would need more connections than the playlist allows
     * alongside other recordings, the user is asked first (Record anyway / Cancel): never a silent failure at the start.
     */
    suspend fun schedule(ch: ChannelEntity, displayName: String, p: GuideProgramme) {
        server?.target(ch.providerId)?.let { srv ->
            return onServer(Prompt.Notice("Scheduled ${p.title} on the server", res = R.string.vod_rec_srv_scheduled, args = listOf(p.title, dayDate(p.start), clockTime(p.start)))) {
                server.schedule(srv, ch, p.title, p.desc, p.start, p.stop, programme = true)
            }
        }
        val s = settings()
        val (start, end) = window(p, s)
        val clash = clashesWith(start, end, ch.id, busyOn(ch.providerId), limitFor(ch.providerId))
        suspend fun go() {
            insertScheduled(ch, displayName, s, p, null)
            prompt.value = Prompt.Notice("Scheduled ${p.title}, ${dayDate(p.start)} ${clockTime(p.start)}", res = R.string.vod_rec_notice_scheduled, args = listOf(p.title, dayDate(p.start), clockTime(p.start)))
        }
        if (clash.isEmpty()) go()
        else prompt.value = Prompt.Clash(p.title, clash, limitFor(ch.providerId)) { scope.launch { go() } }
    }

    private suspend fun insertScheduled(ch: ChannelEntity, displayName: String, s: AppSettings, p: GuideProgramme, rule: Long?): Long {
        val (start, end) = window(p, s)
        val new = row(ch, displayName, s, p.title, p.desc, start, end, p.start).copy(seriesRuleId = rule, episodeKey = Series.episodeKey(p))
        val (r, changed) = trimBackToBack(new, dao.onChannel(ch.id, listOf(RecStatus.SCHEDULED, RecStatus.RECORDING)))
        changed.forEach { dao.update(it) }
        val id = dao.insert(r)
        arm(r.copy(id = id))
        return id
    }

    /** A scheduled recording: forgotten (row and alarms). One of a series is kept as Skipped, so the series doesn't schedule it again. */
    suspend fun cancel(id: Long) {
        val r = dao.get(id)
        if (r?.serverId != null) return onServer(null) { server?.delete(r) }
        disarm(id)
        if (r?.seriesRuleId != null && r.status == RecStatus.SCHEDULED && db.seriesRuleDao().get(r.seriesRuleId) != null)
            dao.update(r.copy(status = RecStatus.SKIPPED, statusReason = "Cancelled"))
        else dao.delete(id)
    }

    // --- Series ---

    /**
     * Record series on [ch] from [p]: the rule is kept (later guide updates add new showings) and its upcoming showings are
     * scheduled now. Showings that clash with other recordings are asked about once: record anyway, or skip them.
     */
    suspend fun recordSeries(ch: ChannelEntity, displayName: String, p: GuideProgramme, newOnly: Boolean) {
        server?.target(ch.providerId)?.let { srv ->
            val title = Series.shownTitle(p.title)
            return onServer(Prompt.Notice("Series recording set on the server", res = R.string.vod_rec_srv_series, args = listOf(title))) {
                // The server matches the guide's own title (Dispatcharr's guide is the one the app shows).
                server.recordSeries(srv, ch, p.title, newOnly)
            }
        }
        val key = Series.keyOf(p) ?: return
        val rule = org.imdtv.iptvtv.data.db.SeriesRuleEntity(providerId = ch.providerId, channelId = ch.id, channelName = displayName,
            seriesKey = key, title = Series.shownTitle(p.title), newOnly = newOnly, created = now())
        val id = db.seriesRuleDao().insert(rule)
        val (planned, clashing) = planRule(rule.copy(id = id), ch)
        val s = settings()
        planned.forEach { insertScheduled(ch, displayName, s, it, id) }
        if (clashing.isEmpty()) {
            prompt.value = Prompt.Notice("Series recording set: ${planned.size} scheduled", res = R.string.live_fut_series_set, args = listOf(rule.title, planned.size))
            return
        }
        prompt.value = Prompt.SeriesClash(rule.title, clashing.size, clashing.flatMap { it.second }.distinct(), limitFor(ch.providerId),
            onRecord = { scope.launch { clashing.forEach { (q, _) -> insertScheduled(ch, displayName, s, q, id) } } },
            onSkip = { scope.launch { clashing.forEach { (q, with) -> skipRow(ch, displayName, s, q, id, with) } } })
    }

    /** Cancel series recording: the rule goes, with its showings still to come; what it recorded stays. */
    suspend fun cancelSeries(ruleId: Long) {
        db.seriesRuleDao().delete(ruleId)
        dao.ofRule(ruleId).filter { it.status == RecStatus.SCHEDULED || it.status == RecStatus.SKIPPED && it.actualStart == null && it.scheduledStart > now() }
            .forEach { disarm(it.id); dao.delete(it.id) }
    }

    /** After a guide update (and at app start): each series schedules its new showings. Clashing ones are kept as Skipped with the reason. */
    suspend fun refreshSeries() {
        if (!settings().recordingOn) return
        val s = settings()
        var skipped = 0
        for (rule in db.seriesRuleDao().all()) {
            val ch = db.channelDao().get(rule.channelId) ?: continue
            val (planned, clashing) = planRule(rule, ch)
            planned.forEach { insertScheduled(ch, rule.channelName, s, it, rule.id) }
            clashing.forEach { (q, with) -> skipRow(ch, rule.channelName, s, q, rule.id, with) }
            skipped += clashing.size
        }
        if (skipped > 0 && inFront()) prompt.value = Prompt.Notice("$skipped series showings clash with other recordings: see Recordings", res = R.string.live_fut_series_skipped, args = listOf(skipped))
    }

    /** [rule]'s showings to schedule: (fit, clashing with whom). */
    private suspend fun planRule(rule: org.imdtv.iptvtv.data.db.SeriesRuleEntity, ch: ChannelEntity): Pair<List<GuideProgramme>, List<Pair<GuideProgramme, List<String>>>> {
        val s = settings()
        val t = now()
        val upcoming = programmes(ch, t, t + s.epgDaysToKeep.coerceAtLeast(1) * 24 * 60 * MIN)
        val onChannel = dao.onChannel(ch.id, RecStatus.entries)
        val taken = onChannel.mapNotNullTo(HashSet()) { it.programmeStart }
        val recorded = dao.ofRule(rule.id).filter { it.status in Series.HAVE }.mapNotNullTo(HashSet()) { it.episodeKey } +
            onChannel.filter { it.status in Series.HAVE }.mapNotNull { it.episodeKey }
        val plan = Series.plan(rule, upcoming, taken, if (rule.newOnly) recorded else emptySet(), t)
        val limit = limitFor(ch.providerId)
        val busy = busyOn(ch.providerId).toMutableList()
        val fit = ArrayList<GuideProgramme>()
        val clashing = ArrayList<Pair<GuideProgramme, List<String>>>()
        for (p in plan) {
            val (start, end) = window(p, s)
            val c = clashesWith(start, end, ch.id, busy, limit)
            if (c.isEmpty()) { fit += p; busy += row(ch, rule.channelName, s, p.title, null, start, end, p.start) } else clashing += p to c
        }
        return fit to clashing
    }

    private suspend fun skipRow(ch: ChannelEntity, name: String, s: AppSettings, p: GuideProgramme, rule: Long, with: List<String>) {
        val (start, end) = window(p, s)
        dao.insert(row(ch, name, s, p.title, p.desc, start, end, p.start).copy(status = RecStatus.SKIPPED, seriesRuleId = rule,
            episodeKey = Series.episodeKey(p), statusReason = "Skipped — clashes with ${with.joinToString()}"))
    }

    /** A running recording: the service (or the Dispatcharr server) stops it and keeps what was saved. */
    fun stop(id: Long) {
        if (id in running.value) return stopService(id)
        scope.launch {
            val r = dao.get(id)
            if (r?.serverId != null) onServer(null) { server?.stop(r) } else stopService(id)
        }
    }

    /** A finished one: its file (via [deleteFile]) and row. Running ones are stopped first by the UI (Stop recording). */
    suspend fun delete(id: Long, deleteFile: suspend (RecordingEntity) -> Unit) {
        val r = dao.get(id) ?: return
        if (r.serverId != null) return onServer(null) { server?.delete(r) } // the server deletes its file
        if (r.status == RecStatus.SCHEDULED) return cancel(id)
        if (r.location != null) runCatching { deleteFile(r) }
        dao.delete(id)
    }

    suspend fun setPosition(id: Long, ms: Long) = dao.setPosition(id, ms)

    // Connection limits are per login, so only recordings and the player on the same playlist count.
    private fun runningOn(providerId: Long) = running.value.values.filter { it.providerId == providerId }
    private fun watchingOn(providerId: Long) = if (watching() && activeProviderId() == providerId) 1 else 0

    /** The provider's limit, or the last known one when it doesn't answer in time (an alarm must start promptly). */
    private suspend fun limitFor(providerId: Long) = withTimeoutOrNull(LIMIT_WAIT) { limitOf(providerId) } ?: storedLimit(providerId)

    private fun inUseFor(r: RecordingEntity): Pair<Int, Int> {
        // A back-to-back recording on the same channel hands its connection over at this start.
        val others = runningOn(r.providerId).count { it.channelId != r.channelId && it.id != r.id }
        val w = watchingOn(r.providerId)
        return others + w to w
    }

    /** One minute before a scheduled start (decision 8). */
    suspend fun onWarn(id: Long) {
        val r = dao.get(id)?.takeIf { it.status == RecStatus.SCHEDULED } ?: return
        if (!settings().recordingOn) return
        val (inUse, canFree) = inUseFor(r)
        if (gate(limitFor(r.providerId), inUse, canFree) == Gate.ASK) prompt.value = Prompt.StartsSoon(id, r.title, r.channelName, r.scheduledStart)
    }

    fun keepWatching(id: Long) {
        scope.launch { dao.get(id)?.let { dao.update(it.copy(skipAsked = true)) } }
        if ((prompt.value as? Prompt.StartsSoon)?.id == id) prompt.value = null
    }

    /** A scheduled start: record, skip or fail, by the answer at the warning and the connection limit. */
    suspend fun onStart(id: Long) {
        if (id in running.value) return // the alarm and the app's start-up re-arm can both start it
        val r = dao.get(id)?.takeIf { it.status == RecStatus.SCHEDULED } ?: return
        if ((prompt.value as? Prompt.StartsSoon)?.id == id) prompt.value = null
        fun end(status: RecStatus, reason: String) = scope.launch { dao.update(r.copy(status = status, statusReason = reason)) }
        if (r.skipAsked) { dao.update(r.copy(status = RecStatus.SKIPPED, statusReason = "Skipped — you were watching")); return }
        if (r.channelId == null || db.channelDao().get(r.channelId) == null) {
            dao.update(r.copy(status = RecStatus.FAILED, statusReason = "Channel no longer in the playlist")); return
        }
        val (inUse, canFree) = inUseFor(r)
        when (gate(limitFor(r.providerId), inUse, canFree)) {
            Gate.NO_FREE -> { dao.update(r.copy(status = RecStatus.FAILED, statusReason = "No free connection")); return }
            Gate.ASK -> { stopPlayer(); prompt.value = Prompt.Notice("Recording ${r.title} — watching stopped", leavePlayer = true, res = R.string.vod_rec_notice_watching_stopped, args = listOf(r.title)) }
            Gate.GO -> Unit
        }
        running.value.values.filter { it.channelId == r.channelId && it.id != r.id }.forEach { stopService(it.id) }
        started(r)
    }

    /** Counted as running at once, so a second start in the same moment sees the connection taken. False = it couldn't start. */
    private suspend fun started(r: RecordingEntity): Boolean {
        running.update { it + (r.id to r.copy(status = RecStatus.RECORDING, actualStart = now())) }
        return try { startService(r.id); true } catch (e: Exception) { // e.g. Android refusing a foreground service start
            running.update { it - r.id }
            dao.update(r.copy(status = RecStatus.FAILED, statusReason = "Failed — the recording couldn't start"))
            false
        }
    }

    /** The player's guard (decision 9): true = don't start this stream now. */
    fun blocksWatching(retry: () -> Unit): Boolean {
        if (running.value.isEmpty()) declined = false
        val rec = activeProviderId()?.let(::runningOn).orEmpty()
        if (rec.isEmpty()) return false
        if (gate(activeProviderId()?.let(storedLimit), rec.size, rec.size) == Gate.GO) return false
        val newest = rec.maxBy { it.actualStart ?: it.scheduledStart }
        prompt.value = if (declined) Prompt.Notice("Recording ${newest.title} is using your only connection", res = R.string.vod_rec_notice_only_connection, args = listOf(newest.title))
            else Prompt.StopRecordingToWatch(newest.title) {
                stop(newest.id)
                // Retry once the recording has let go of the connection (or after a while, if it hangs).
                scope.launch { withTimeoutOrNull(RELEASE_WAIT) { running.first { newest.id !in it } }; retry() }
            }
        return true
    }

    fun keepRecording() { declined = true; prompt.value = null }

    /** Recording switched off: scheduled ones are forgotten, running ones stop and keep what they saved. */
    suspend fun turnOff() {
        db.seriesRuleDao().deleteAll()
        dao.withStatus(RecStatus.SCHEDULED).forEach { cancel(it.id) }
        running.value.keys.forEach(stopService)
    }

    // --- Dispatcharr server ---

    /** Reads the servers' recordings (Recordings opening): a failure is told once, the rows stay as they were. */
    suspend fun refreshServer() { server?.let { srv -> onServer(null) { srv.refresh() } } }

    /** [block] on the server; then [done] is told, or why the server refused (wrong key, no permission, unreachable…). */
    private suspend fun onServer(done: Prompt.Notice?, block: suspend () -> Unit) {
        try {
            block()
            done?.let { prompt.value = it }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("IptvRecording", "Dispatcharr server: ${e::class.simpleName}: ${e.message}")
            val m = e as? org.imdtv.iptvtv.data.source.UiMessage
            prompt.value = if (m?.resId != null) Prompt.Notice(e.message.orEmpty(), res = m.resId!!, args = m.args)
                else Prompt.Notice(e.message.orEmpty(), res = R.string.vod_rec_srv_unreachable)
        }
    }

    private companion object {
        const val MIN = 60_000L
        const val NO_GUIDE_CAP = 4 * 60 * MIN
        const val LIMIT_WAIT = 3_000L
        const val RELEASE_WAIT = 5_000L
    }
}
