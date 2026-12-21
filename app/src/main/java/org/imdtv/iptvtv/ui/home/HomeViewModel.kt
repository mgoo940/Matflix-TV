package org.imdtv.iptvtv.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.ProgressEntity
import org.imdtv.iptvtv.data.db.ReminderEntity
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.repo.GuideRepository
import org.imdtv.iptvtv.data.settings.HomeRow
import org.imdtv.iptvtv.data.settings.HomeRows
import org.imdtv.iptvtv.recording.RecStatus
import org.imdtv.iptvtv.recording.RecordingEntity
import org.imdtv.iptvtv.ui.vod.VodItem
import org.imdtv.iptvtv.ui.vod.VodViewModel
import org.imdtv.iptvtv.ui.vod.item

/** A card on a Home row. [key] is unique on its row and stable (Lazy keys, remembered positions). */
sealed interface HomeCard { val key: String }

/**
 * A movie or series. [resumeMs]: where Continue watching carries on (0 = the start); [leftMs] and [progress] for its
 * info line and bar; [label] "S9:E8"; [nextEpisode]: the last one watched has finished, the next is due.
 */
data class VodCard(
    override val key: String, val item: VodItem, val landscape: Boolean, val resumeMs: Long = 0, val leftMs: Long? = null,
    val progress: Float? = null, val label: String? = null, val nextEpisode: Boolean = false, val continueRow: Boolean = false,
) : HomeCard

/** A channel with what's on now (null: no guide). [logoOnly]: Favourite channels' logo cards. */
data class ChannelCard(override val key: String, val ch: ChannelEntity, val now: GuideProgramme?, val logoOnly: Boolean = false) : HomeCard

/** A programme on a channel (Coming up, Sport on now); [reminder]: one is set for it. */
data class ProgrammeCard(override val key: String, val ch: ChannelEntity, val p: GuideProgramme, val reminder: Boolean = false,
    /** [org.imdtv.iptvtv.ui.live.GuideMark]s: recording, series recording, reminder. */ val marks: Int = 0,
    /** A reminder whose programme the guide no longer has (it may have moved or been dropped). */ val mayHaveChanged: Boolean = false) : HomeCard

data class RecordingCard(override val key: String, val r: RecordingEntity) : HomeCard

/** Navigation tile opening the Live TV guide (first item in On now, not counted toward [org.imdtv.iptvtv.data.settings.AppSettings.homeRowItems]). */
data object GuideTileCard : HomeCard { override val key: String = "on/guide" }

/** [HomeViewModel.lead]: the rows still loading, the first card, or every row empty. */
sealed interface HomeLead {
    data object Loading : HomeLead
    data class Card(val card: HomeCard) : HomeLead
    data object Empty : HomeLead
}

/** One row as laid out: [key] unique; [addon] for an add-on catalog row ("Cinemeta – Popular"). */
data class RowSpec(val key: String, val row: HomeRow, val addon: VodViewModel.AddonRow? = null)

/**
 * The Home screen's data. Each row is its own flow, collected only while the row is on screen (plus the one after it),
 * so a slow add-on never holds up the others; rows keep their last list for a quick return. Rows that depend on the
 * time follow a once-a-minute clock that runs only while one of them is shown.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    private val guide = GuideRepository(c.db)

    private val active: Flow<Long> = c.providerRepository.activeProviderId.filterNotNull().distinctUntilChanged()
    private val limit: Flow<Int> = c.settings.settings.map { it.homeRowItems }.distinctUntilChanged()

    /** The minute, while a row needing it is shown (no subscriber, no wake-ups). */
    private val minute: Flow<Long> = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(60_000 - System.currentTimeMillis() % 60_000)
        }
    }

    /** The rows in their order (Settings › Home), add-on catalogs expanded to one row each, as Settings › Addons orders them. */
    val rows: StateFlow<List<RowSpec>> = combine(c.settings.settings.map { HomeRows.shown(it.homeRows) }.distinctUntilChanged(), c.addons.enabled) { shown, addons ->
        shown.flatMap { r ->
            if (r != HomeRow.ADDON_CATALOGS) listOf(RowSpec(r.name, r))
            else addons.flatMapIndexed { i, a ->
                a.catalogs.filter { it.kind == Kind.MOVIE || it.kind == Kind.SERIES }.map { cat ->
                    RowSpec("addon/$i/${cat.key}", r, VodViewModel.AddonRow("$i/${cat.key}", "${a.name} – ${cat.name}", a, cat))
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val cache = HashMap<String, StateFlow<List<HomeCard>?>>()

    /**
     * The first card of the first row that has any: the hero's card while nothing on Home is focused, and where focus
     * goes when Home opens. Rows are walked in order, each loaded only until one has cards (no row below starts loading).
     */
    val lead: StateFlow<HomeLead> = rows.flatMapLatest { leadOf(it, 0) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeLead.Loading)

    private fun leadOf(specs: List<RowSpec>, i: Int): Flow<HomeLead> = if (i >= specs.size) flowOf(HomeLead.Empty)
        else cards(specs[i]).flatMapLatest { l -> when { l == null -> flowOf(HomeLead.Loading); l.isNotEmpty() -> flowOf(HomeLead.Card(l.first())); else -> leadOf(specs, i + 1) } }

    /** A card on a row loaded so far (focus goes back to the card left only if it's still there). */
    fun cardByKey(key: String?): HomeCard? = key?.let { k -> cache.values.firstNotNullOfOrNull { f -> f.value?.firstOrNull { it.key == k } } }

    // Where Home was left (kept across full screen and back): the rows' scroll, each row's, the card focused.
    var columnPos: Pair<Int, Int> = 0 to 0
    val rowPos = HashMap<String, Pair<Int, Int>>()
    var lastFocusKey: String? = null
    /** Each row's last focused card (row key → card key). */
    val rowFocus = HashMap<String, String>()

    /** [spec]'s cards: null while loading. Shared and kept per row key. */
    fun cards(spec: RowSpec): StateFlow<List<HomeCard>?> = cache.getOrPut(spec.key) {
        source(spec).flowOn(Dispatchers.IO)
            // Stops 5 s after the row leaves the screen; its last list stays for the way back.
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, Long.MAX_VALUE), null)
    }

    private fun source(spec: RowSpec): Flow<List<HomeCard>> = when (spec.row) {
        HomeRow.CONTINUE -> continueWatching()
        HomeRow.RECENT_CHANNELS -> combine(active.flatMapLatest { c.db.recentDao().observe(it) }, limit, minute) { chs, n, t -> Triple(chs.take(minOf(n, 10)), t, 0) }
            .mapLatest { (chs, t, _) -> withNow(chs, t).map { (ch, p) -> ChannelCard("rc/${ch.id}", ch, p) } }
        HomeRow.ON_NOW -> combine(liveSet(), minute) { chs, t -> chs to t }
            .mapLatest { (chs, t) -> listOf(GuideTileCard) + withNow(chs, t).map { (ch, p) -> ChannelCard("on/${ch.id}", ch, p) } }
        HomeRow.COMING_UP -> combine(liveSet(), c.db.reminderDao().observeAll(), c.db.recordingDao().observeAll(), minute, limit) { chs, rem, recs, t, n -> ComingUpIn(chs, rem, recs, t, n) }
            .mapLatest { comingUp(it.chs, it.reminders, it.recs, it.t, it.n) }
        // Scheduled (and recording) first, soonest first; then what was recorded, newest first.
        HomeRow.RECORDINGS -> combine(c.db.recordingDao().observeAll(), limit) { list, n ->
            val ahead = list.filter { it.status == RecStatus.SCHEDULED || it.status == RecStatus.RECORDING }.sortedBy { it.scheduledStart }
            val made = list.filter { (it.status == RecStatus.DONE || it.status == RecStatus.STOPPED) && it.location != null }
                .sortedByDescending { it.actualStart ?: it.scheduledStart }
            (ahead + made).take(n).map { RecordingCard("rec/${it.id}", it) }
        }
        HomeRow.FAVOURITE_CHANNELS -> combine(active.flatMapLatest { c.db.channelDao().observeFavourites(it) }, limit) { chs, n ->
            chs.filter { !it.parentalLock }.take(n).map { ChannelCard("fav/${it.id}", it, null, logoOnly = true) }
        }
        HomeRow.NEW_MOVIES -> combine(active, limit) { p, n -> p to n }.flatMapLatest { (p, n) -> c.db.movieDao().observeNewest(p, n) }
            .map { l -> l.map { VodCard("nm/${it.id}", it.item(), landscape = false) } }
        HomeRow.NEW_SERIES -> combine(active, limit) { p, n -> p to n }.flatMapLatest { (p, n) -> c.db.seriesDao().observeNewest(p, n) }
            .map { l -> l.map { VodCard("ns/${it.id}", it.item(), landscape = false) } }
        HomeRow.ADDON_CATALOGS -> spec.addon?.let { addonRow(it) } ?: flowOf(emptyList())
        HomeRow.SPORT_ON_NOW -> combine(active, minute, limit) { p, t, n -> Triple(p, t, n) }.mapLatest { (p, t, n) ->
            val chs = c.db.channelDao().sportChannels(p, 300)
            withNow(chs, t).mapNotNull { (ch, prog) -> prog?.let { ProgrammeCard("sp/${ch.id}/${it.start}", ch, it) } }.take(n)
        }
    }

    // --- Continue watching ---

    private fun continueWatching(): Flow<List<HomeCard>> = combine(active, limit) { p, n -> p to n }
        .flatMapLatest { (p, n) -> c.db.progressDao().observeHome(p, VodViewModel.ADDONS_PROVIDER, 400).map { it to n } }
        .mapLatest { (rows, n) ->
            val picked = continueRows(rows, System.currentTimeMillis()).take(n)
            // Playlist titles from their rows (a title gone from its playlist drops out); add-on titles from what was saved.
            val movies = picked.filter { it.kind == Kind.MOVIE && it.providerId != VodViewModel.ADDONS_PROVIDER }.map { it.itemId }
                .chunked(500).flatMap { c.db.movieDao().byIds(it) }.associateBy { it.id }
            val series = picked.filter { it.kind == Kind.SERIES && it.providerId != VodViewModel.ADDONS_PROVIDER }.map { it.itemId }
                .chunked(500).flatMap { c.db.seriesDao().byIds(it) }.associateBy { it.id }
            picked.mapNotNull { r ->
                val item = when {
                    r.providerId == VodViewModel.ADDONS_PROVIDER -> addonItem(r) ?: return@mapNotNull null
                    r.kind == Kind.MOVIE -> movies[r.itemId]?.item() ?: return@mapNotNull null
                    else -> series[r.itemId]?.item() ?: return@mapNotNull null
                }
                val next = r.completed
                VodCard("cw/${r.providerId}/${r.kind}/${r.itemId}", item, landscape = true, resumeMs = if (next) 0 else r.positionMs,
                    leftMs = if (next || r.durationMs <= 0) null else (r.durationMs - r.positionMs).coerceAtLeast(0),
                    progress = if (next || r.durationMs <= 0) null else (r.positionMs.toFloat() / r.durationMs).coerceIn(0f, 1f),
                    label = r.label, nextEpisode = next, continueRow = true)
            }
        }

    private fun addonItem(r: ProgressEntity): VodItem? {
        val id = r.remoteId ?: return null
        return VodItem(r.itemId, r.kind, id, r.title ?: return null, r.poster, null, null, null,
            if (r.kind == Kind.MOVIE) "${org.imdtv.iptvtv.data.source.STREMIO_PLAY}movie/$id" else null, VodViewModel.ADDONS_PROVIDER)
    }

    /** Hold OK › Remove from Continue watching. */
    fun removeContinue(card: VodCard) { viewModelScope.launch { c.db.progressDao().deleteItem(card.item.providerId, card.item.kind, card.item.id) } }

    /** The episode Continue watching plays for a series: the one in progress, or the one after the last finished. */
    suspend fun episodeFor(card: VodCard, vod: VodViewModel): Pair<org.imdtv.iptvtv.data.model.Episode, Long>? {
        val d = vod.detailNow(card.item) ?: return null
        val rows = c.db.progressDao().forItem(card.item.providerId, card.item.kind, card.item.id)
        return org.imdtv.iptvtv.player.nextEpisode(d.episodes, rows)?.let { it.episode to it.startMs }
    }

    // --- Live rows ---

    /** Favourite channels, or (none) the category the recent channels come from most. */
    private fun liveSet(): Flow<List<ChannelEntity>> = combine(active, limit) { p, n -> p to n }.flatMapLatest { (p, n) ->
        combine(c.db.channelDao().observeFavourites(p), c.db.recentDao().observe(p)) { fav, recent -> Triple(fav, recent, n) }
    }.mapLatest { (fav, recent, n) ->
        fav.filter { !it.parentalLock }.take(n).ifEmpty {
            recent.mapNotNull { it.categoryId }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                ?.let { c.db.channelDao().firstInCategory(it, n) }.orEmpty()
        }
    }

    /** [chs] with the programme on at [t] (offset-corrected, as the guide), in order. */
    private suspend fun withNow(chs: List<ChannelEntity>, t: Long): List<Pair<ChannelEntity, GuideProgramme?>> {
        if (chs.isEmpty()) return emptyList()
        val progs = chs.groupBy { it.providerId }.map { (p, l) -> guide.programmes(p, l, t, t + 60_000) }.fold(emptyMap<Long, List<GuideProgramme>>()) { a, b -> a + b }
        return chs.map { ch -> ch to progs[ch.id].orEmpty().firstOrNull { it.start <= t && t < it.stop } }
    }

    private class ComingUpIn(val chs: List<ChannelEntity>, val reminders: List<ReminderEntity>, val recs: List<org.imdtv.iptvtv.recording.RecordingEntity>, val t: Long, val n: Int)

    private suspend fun comingUp(chs: List<ChannelEntity>, reminders: List<ReminderEntity>, recs: List<org.imdtv.iptvtv.recording.RecordingEntity>, t: Long, n: Int): List<HomeCard> {
        val soon = if (chs.isEmpty()) emptyList() else chs.groupBy { it.providerId }
            .map { (p, l) -> guide.programmes(p, l, t, t + COMING_UP_MS) }.fold(emptyMap<Long, List<GuideProgramme>>()) { a, b -> a + b }
            .flatMap { (id, progs) -> val ch = chs.first { it.id == id }; progs.filter { it.start > t }.map { ch to it } }
        // Reminders on any channel, up to a day ahead (their programme as the guide has it now, else as saved).
        val set = reminders.filter { it.programmeStart + 60_000 > t }.toMutableList()
        val remChannels = set.map { it.channelId }.distinct().chunked(500).flatMap { c.db.channelDao().byIds(it) }.associateBy { it.id }
        val remCards = set.mapNotNull { r ->
            val ch = remChannels[r.channelId] ?: return@mapNotNull null
            ch to (guide.programmes(ch.providerId, listOf(ch), r.programmeStart, r.programmeStart + 60_000)[ch.id]?.firstOrNull { it.start == r.programmeStart }
                ?: GuideProgramme(r.title, null, null, r.programmeStart, r.programmeStart + 30 * 60_000))
        }
        val reminded = set.map { it.channelId to it.programmeStart }.toSet()
        val changed = set.filter { it.mayHaveChanged }.map { it.channelId to it.programmeStart }.toSet()
        // Scheduled recordings on any channel (their programme as the guide has it now, else as saved).
        val ahead = recs.filter { it.status == RecStatus.SCHEDULED && it.channelId != null && it.programmeStart != null && it.programmeStart > t }
        val recChannels = ahead.mapNotNull { it.channelId }.distinct().filter { id -> remChannels[id] == null }.chunked(500).flatMap { c.db.channelDao().byIds(it) }
            .associateBy { it.id } + remChannels
        val recCards = ahead.mapNotNull { r ->
            val ch = recChannels[r.channelId] ?: return@mapNotNull null
            val start = r.programmeStart!!
            ch to (guide.programmes(ch.providerId, listOf(ch), start, start + 60_000)[ch.id]?.firstOrNull { it.start == start }
                ?: GuideProgramme(r.title, r.description, null, start, r.scheduledEnd))
        }
        val recSet = ahead.mapNotNullTo(HashSet()) { r -> r.channelId?.let { it to r.programmeStart!! } }
        val seriesSet = ahead.filter { it.seriesRuleId != null }.mapNotNullTo(HashSet()) { r -> r.channelId?.let { it to r.programmeStart!! } }
        return (remCards + recCards + soon).distinctBy { (ch, p) -> ch.id to p.start }.sortedBy { it.second.start }.take(n)
            .map { (ch, p) -> ProgrammeCard("up/${ch.id}/${p.start}", ch, p, reminder = (ch.id to p.start) in reminded,
                marks = org.imdtv.iptvtv.ui.live.GuideMark.of(ch.id, p.start, recSet, seriesSet, reminded, false), mayHaveChanged = (ch.id to p.start) in changed) }
    }

    /** Coming up: OK on a programme not started yet sets or removes its reminder. */
    fun toggleReminder(card: ProgrammeCard, channelName: String) {
        viewModelScope.launch {
            if (card.reminder) c.reminders.remove(card.ch.id, card.p.start)
            else c.reminders.add(card.ch, channelName, card.p)
        }
    }

    /** OK on a scheduled recording's card › Cancel recording. */
    fun cancelRecording(r: org.imdtv.iptvtv.recording.RecordingEntity) { viewModelScope.launch { c.recordings.cancel(r.id) } }

    // --- Add-on catalogs ---

    private fun addonRow(row: VodViewModel.AddonRow): Flow<List<HomeCard>> = flow {
        val k = row.catalog.kind ?: Kind.MOVIE
        val list = withTimeoutOrNull(ADDON_ROW_MS) {
            runCatching { c.addonClient.catalog(row.addon, row.catalog, 0) }.getOrDefault(emptyList())
        }.orEmpty()
        val n = limit.first()
        emit(list.mapNotNull { m ->
            c.addonSource.card(m)?.let { card ->
                VodItem(VodViewModel.addonItemId(k, card.id), k, card.id, card.name, card.poster, card.year, card.rating, null,
                    if (k == Kind.MOVIE) "${org.imdtv.iptvtv.data.source.STREMIO_PLAY}movie/${card.id}" else null, VodViewModel.ADDONS_PROVIDER)
            }
        }.distinctBy { it.remoteId }.take(n).map { VodCard("ad/${row.key}/${it.kind}/${it.remoteId}", it, landscape = false) })
    }

    // --- Settings › Home ---

    fun clearContinue() { viewModelScope.launch { c.db.progressDao().clearUnfinished() } }
    fun clearRecents() { viewModelScope.launch { c.db.recentDao().clearAll() } }

    companion object {
        /** Coming up: programmes starting within this. */
        const val COMING_UP_MS = 60 * 60_000L
        /** An add-on catalog row gives up after this (its row then hides). */
        const val ADDON_ROW_MS = 15_000L
    }
}

/**
 * Continue watching's rows from every progress row ([rows] newest first): the newest per movie or series; a movie
 * part-way through, a series with an episode part-way through or (last 30 days) one just finished: its next is due.
 */
fun continueRows(rows: List<ProgressEntity>, now: Long): List<ProgressEntity> {
    val recent = now - 30L * 24 * 3_600_000
    return rows.distinctBy { Triple(it.providerId, it.kind, it.itemId) }
        .filter { if (it.kind == Kind.SERIES) !it.completed || it.updatedAt > recent else !it.completed }
}
