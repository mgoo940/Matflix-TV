package org.imdtv.iptvtv.ui.vod

import org.imdtv.iptvtv.data.db.login
import org.imdtv.iptvtv.R

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import org.imdtv.iptvtv.data.parental.parentalLocked
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.MutableStateFlow
import org.imdtv.iptvtv.data.catalogue.cleaned
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.db.FavouriteEntity
import org.imdtv.iptvtv.data.db.MovieEntity
import org.imdtv.iptvtv.data.db.ProgressEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.db.SeriesEntity
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.source.PlaylistSource
import org.imdtv.iptvtv.ui.live.RailCategory

/** A movie or a series, as shown on posters and in the hero. */
data class VodItem(
    val id: Long, val kind: Kind, val remoteId: String, val name: String, val poster: String?,
    val year: Int?, val rating: Double?, val categoryId: Long?, val streamUrl: String?,
    /** Its playlist: Continue watching and Favourites show every playlist's. */
    val providerId: Long,
)

/** Movies and series have their own tables, so ids repeat across the two kinds: key per-item caches by both. */
val VodItem.detailKey get() = kind to id

/** Fetched on demand from the provider (Xtream get_vod_info / get_series_info). */
data class VodDetail(
    val backdrop: String?, val plot: String?, val genre: String?, val director: String?, val cast: String?,
    val durationSecs: Int?, val episodes: List<Episode> = emptyList(), val height: Int? = null,
)

/** A title from a Stremio add-on on the Addons page (not in any playlist). */
val VodItem.isAddon get() = providerId == VodViewModel.ADDONS_PROVIDER

fun MovieEntity.item() = VodItem(id, Kind.MOVIE, remoteId, name, poster, year, rating, categoryId, streamUrl, providerId)
fun SeriesEntity.item() = VodItem(id, Kind.SERIES, remoteId, name, poster, year, rating, categoryId, null, providerId)

/** In-category matches: null for a blank query (normal view), else [search] of the scope (kind, category or null = all) after a 300 ms pause. */
@OptIn(kotlinx.coroutines.FlowPreview::class, ExperimentalCoroutinesApi::class)
fun vodMatches(query: kotlinx.coroutines.flow.Flow<String>, scope: kotlinx.coroutines.flow.Flow<Pair<Kind, Long?>>,
               version: kotlinx.coroutines.flow.Flow<Long> = flowOf(0L),
               search: suspend (Kind, Long?, String) -> List<VodItem>): kotlinx.coroutines.flow.Flow<List<VodItem>?> =
    combine(query, scope) { q, s -> q to s }
        .debounce { (q, _) -> if (org.imdtv.iptvtv.data.search.queryWords(q).isEmpty()) 0L else 300L }
        .distinctUntilChanged()
        .combine(version) { qs, _ -> qs } // a catalogue write re-runs the same query
        .mapLatest { (q, s) -> if (org.imdtv.iptvtv.data.search.queryWords(q).isEmpty()) null else search(s.first, s.second, q) }

/** A new kind or category starts with an empty search bar. */
suspend fun clearQueryOnScopeChange(scope: kotlinx.coroutines.flow.Flow<Pair<Kind, Long?>>, query: MutableStateFlow<String>) =
    scope.distinctUntilChanged().drop(1).collect { query.value = "" }

/** How far the latest play of [item] got (0–1), for a poster bar; null if never played or watched. [rows] newest first. */
fun progressFraction(item: VodItem, rows: List<ProgressEntity>): Float? =
    rows.firstOrNull { it.kind == item.kind && it.itemId == item.id }?.takeIf { !it.completed && it.durationMs > 0 }
        ?.let { (it.positionMs.toFloat() / it.durationMs).coerceIn(0f, 1f) }

@OptIn(ExperimentalCoroutinesApi::class)
class VodViewModel(private val app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    val player get() = c.playerManager

    private val provider: StateFlow<ProviderEntity?> = c.providerRepository.activeProviderId
        .flatMapLatest { id -> id?.let { c.db.providerDao().observe(it) } ?: flowOf(null) } // an edit applies at once
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // One source per provider row: Xtream checks credentials once per instance; an edited row gets a new one.
    private var source: Pair<ProviderEntity, PlaylistSource>? = null
    private fun source(p: ProviderEntity) = source?.takeIf { it.first == p }?.second
        ?: c.sourceFor(p).also { source = p to it }

    /** The playlist in use: the rail's section header for its categories. */
    val activeProvider: StateFlow<ProviderEntity?> get() = provider
    val kind = MutableStateFlow(Kind.MOVIE)
    // Rows key on the id only: the provider row also changes on every sync and name clean-up edit.
    private val providerId = provider.filterNotNull().map { it.id }.distinctUntilChanged()

    private val categoryStrip = provider.map { org.imdtv.iptvtv.data.catalogue.parseStripList(it?.categoryStrip.orEmpty()) }.distinctUntilChanged()

    /** The playlist is updating and hasn't finished this tab's kind yet (it is loaded, and kinds sync in order). */
    val updating: StateFlow<Boolean> = combine(provider, c.providerRepository.syncing, kind) { p, s, k ->
        p != null && p.loads(k) && (s[p.id]?.let { it.ordinal <= k.ordinal } ?: false)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Every progress row of the playlists in use (movies and episodes; small), newest first. Item ids are unique across playlists. */
    // The playlists' rows and the add-on titles' (no playlist row for the join): a title's page shows Resume and Watched for both.
    val progress: StateFlow<List<ProgressEntity>> = providerId.flatMapLatest { p ->
        combine(c.db.progressDao().observeShown(p), c.db.progressDao().observe(ADDONS_PROVIDER)) { own, addon -> (own + addon).sortedByDescending { it.updatedAt } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Movies left part-way, and series with an episode in progress or one watched in the last 30 days (the next is due). */
    val continueWatching: StateFlow<List<VodItem>> = combine(progress, kind) { rows, k -> rows to k }
        .mapLatest { (rows, k) -> continueItems(k, rows) }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Celestial Q's Home: one kind's Continue watching, whichever tab was last open. */
    fun continueWatchingOf(k: Kind): kotlinx.coroutines.flow.Flow<List<VodItem>> = progress.mapLatest { continueItems(k, it) }

    private suspend fun continueItems(k: Kind, rows: List<ProgressEntity>): List<VodItem> {
        val recent = System.currentTimeMillis() - 30L * 24 * 3600_000
        return items(k, rows.filter { it.kind == k }.distinctBy { it.itemId } // newest row per movie/series
            .filter { !it.completed || (k == Kind.SERIES && it.updatedAt > recent) }.map { it.itemId })
    }

    val categories: StateFlow<List<RailCategory>> = combine(providerId, kind) { p, k -> p to k }
        .flatMapLatest { (p, k) ->
            val counts = if (k == Kind.MOVIE) c.db.movieDao().observeCounts(p) else c.db.seriesDao().observeCounts(p)
            combine(c.db.categoryDao().observeVisible(p, k), counts, categoryStrip, continueWatching) { cats, n, strip, cont ->
                val byId = n.associate { it.categoryId to it.n }
                // Continue watching is a category too, so every theme's rows, rails and lists show it first.
                listOfNotNull(cont.takeIf { it.isNotEmpty() }?.let { RailCategory(CategoryEntity(CONTINUE_ID, p, k, "", app.getString(R.string.vod_continue_watching)), it.size) }) +
                    cats.map { RailCategory(it.cleaned(strip), byId[it.id] ?: 0) }.filter { it.count > 0 }
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Settings › Movies & Series › Favourites for add-on titles: Favourite and Mark watched on add-on titles too. */
    val addonFavouritesOn: StateFlow<Boolean> = c.settings.settings.map { it.addonFavourites }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val playlistFavourites = combine(providerId, kind) { p, k -> p to k }
        .flatMapLatest { (p, k) -> c.db.favouriteDao().observeShown(p, k).map { k to it } }
        .mapLatest { (k, favs) -> items(k, favs.map(FavouriteEntity::itemId)) }
    /** The playlist's favourites, then (switched on) the add-on titles' (newest first). */
    val favourites: StateFlow<List<VodItem>> = combine(playlistFavourites, c.addonFavourites.all, addonFavouritesOn, kind) { own, addon, on, k ->
        own + if (on) addon.filter { it.kind == k }.map { f ->
            VodItem(addonItemId(k, f.remoteId), k, f.remoteId, f.name, f.poster, f.year, f.rating, null,
                if (k == Kind.MOVIE) "${org.imdtv.iptvtv.data.source.STREMIO_PLAY}movie/${f.remoteId}" else null, ADDONS_PROVIDER)
        } else emptyList()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Category shown as a full poster grid (picked from the rail); null = home rows. */
    val gridCategory = MutableStateFlow<CategoryEntity?>(null)

    /** The rail's sections for the other playlists (this tab's kind on), and which are opened (this session only). */
    val otherPlaylists: StateFlow<List<org.imdtv.iptvtv.data.repo.OtherPlaylist>> =
        org.imdtv.iptvtv.data.repo.otherPlaylists(c.db, c.providerRepository.activeProviderId, kind)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList()) // only while a rail shows: counts re-run on every sync write
    val expandedPlaylists = MutableStateFlow<Set<Long>>(emptySet())
    private var pendingGrid: CategoryEntity? = null

    /** Opens [cat]'s grid once its playlist (being switched to) has loaded its categories. */
    fun openAfterSwitch(cat: CategoryEntity) { pendingGrid = cat; gridCategory.value = null; focused.value = null }

    private var serverGrid: Long? = null // the media-server grid openOther opened, kept when the rail's categories change
    /**
     * OK on another playlist's category. A media server's grid opens right here: switching to it made it the active
     * playlist, which emptied Live TV and moved the open-source guide sync onto it (Reddit / Thomson report, 0.7.0).
     * True = the caller switches to that playlist (IPTV playlists, as before).
     */
    fun openOther(cat: CategoryEntity): Boolean {
        if (otherPlaylists.value.find { it.provider.id == cat.providerId }?.provider?.type?.mediaServer != true) {
            openAfterSwitch(cat); return true
        }
        serverGrid = cat.id; gridCategory.value = cat; focused.value = null
        return false
    }
    /** #134: All shows one grid (Settings › Movies & Series › All as one list). */
    val allOneList: StateFlow<Boolean> = c.settings.settings.map { it.vodAllOneList }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private data class GridQuery(val kind: Kind, val category: CategoryEntity?, val allOneList: Boolean, val categories: List<RailCategory>)
    val grid: StateFlow<List<VodItem>> = combine(kind, gridCategory, allOneList, categories) { k, cat, one, cats -> GridQuery(k, cat, one, cats) }
        .flatMapLatest { (k, cat, one, cats) -> if (cat?.id == CONTINUE_ID) continueWatching else kotlinx.coroutines.flow.flow {
            emit(cat?.let { inCategory(k, it.id, GRID_LIMIT) } ?: if (one) inCategories(k, cats.map { it.category.id } - CONTINUE_ID) else emptyList())
        } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The in-category search bar's text; [matches] null = no query, show the normal rows/grid. */
    val query = MutableStateFlow("")
    private val searchScope = combine(kind, gridCategory) { k, g -> k to g?.id }
    val matches: StateFlow<List<VodItem>?> = vodMatches(query, searchScope, c.search.version) { k, cat, q ->
        val p = provider.value ?: return@vodMatches emptyList()
        // All searches every playlist in use (this one's matches first); a category, only its own playlist.
        if (cat == null) inUse(k).flatMap { c.search.inCategory(it, k, null, q) }
        else c.search.inCategory(gridCategory.value?.takeIf { it.id == cat }?.providerId ?: p.id, k, cat.takeIf { it != CONTINUE_ID }, q)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private suspend fun inUse(k: Kind): List<Long> = provider.value?.id?.let { c.providerRepository.inUse(it, k) } ?: emptyList()

    /** Media servers' own part-watched titles into Continue watching (each at most every 5 min). */
    fun refreshResume() { viewModelScope.launch { inUse(kind.value).forEach { c.providerRepository.importResume(it) } } }

    fun warmSearch() { viewModelScope.launch { inUse(kind.value).forEach { c.search.warm(it, emptyList(), listOf(kind.value)) } } }

    val focused = MutableStateFlow<VodItem?>(null)
    /** #55: the title opened from the rows/grid, so Back lands on it (the screen is rebuilt after the detail page). */
    data class Reopen(val kind: Kind, val gridId: Long?, val row: Any?, val index: Int, val listIndex: Int, val listOffset: Int)
    var reopen: Reopen? = null
    /** The last poster focused on Movies or Shows: where they come back to from another tab or playback. */
    var lastSeen: Reopen? = null
    /** The tab and category the hero's title belongs to: another one starts it from its first title. */
    var heroScope: Any? = null
    val details = MutableStateFlow<Map<Pair<Kind, Long>, VodDetail>>(emptyMap())
    // Every focused title added one (series with all their episodes) for as long as the app ran: keep the recent ones.
    private val detailCache = org.imdtv.iptvtv.data.SizedLru<Pair<Kind, Long>, VodDetail>(DETAIL_CACHE_UNITS) { 1 + it.episodes.size / 20 }

    init {
        viewModelScope.launch { clearQueryOnScopeChange(searchScope, query) }
        // The last add-on choice on this tab, once the add-ons have loaded; dropped if its add-on or catalog went.
        viewModelScope.launch {
            c.addons.enabled.first()
            restorePick(kind.value)
            addonGroups.collect { g -> addonPick.value?.let { p -> if (AddonPick.decode(p.encode(), g) == null) addonPick.value = null } }
        }
        // Leave a grid whose category vanished or belongs to a previously active provider.
        viewModelScope.launch {
            categories.collect { list ->
                pendingGrid?.let { p -> list.find { it.category.id == p.id }?.let { gridCategory.value = it.category; pendingGrid = null } }
                // shortcut: a media server's grid (openOther) stays open even if that server is removed meanwhile; check otherPlaylists if that bites.
                gridCategory.value?.let { g -> if (g.id != serverGrid && list.none { it.category.id == g.id }) gridCategory.value = null }
            }
        }
    }

    fun setKind(k: Kind) {
        if (kind.value == k) return
        kind.value = k
        gridCategory.value = null
        focused.value = null
        addonPick.value = null
        restorePick(k)
    }

    suspend fun inCategory(categoryId: Long, limit: Int = ROW_LIMIT): List<VodItem> =
        inCategory(kind.value, categoryId, limit)

    suspend fun inCategory(k: Kind, categoryId: Long, limit: Int = ROW_LIMIT): List<VodItem> {
        if (categoryId == CONTINUE_ID) return continueWatching.value.take(limit)
        val sort = c.settings.settings.first().vodSort.name // Settings › Movies & Series › Sort by
        return if (k == Kind.MOVIE) c.db.movieDao().inCategory(categoryId, limit, sort).map { it.item() }
        else c.db.seriesDao().inCategory(categoryId, limit, sort).map { it.item() }
    }

    // shortcut: All as one list covers this playlist only (the rows view adds the other playlists in use); widen if asked.
    private suspend fun inCategories(k: Kind, ids: List<Long>): List<VodItem> {
        if (ids.isEmpty()) return emptyList()
        val sort = c.settings.settings.first().vodSort.name
        return if (k == Kind.MOVIE) c.db.movieDao().inCategories(ids, GRID_LIMIT, sort).map { it.item() }
        else c.db.seriesDao().inCategories(ids, GRID_LIMIT, sort).map { it.item() }
    }

    private suspend fun items(k: Kind, ids: List<Long>): List<VodItem> {
        if (ids.isEmpty()) return emptyList()
        val byId = if (k == Kind.MOVIE) c.db.movieDao().byIds(ids).associate { it.id to it.item() }
        else c.db.seriesDao().byIds(ids).associate { it.id to it.item() }
        return ids.mapNotNull { byId[it] }
    }

    /** Loads plot/backdrop/episodes once per item; failures are logged and leave the hero without them. */
    fun loadDetail(item: VodItem) {
        if (details.value.containsKey(item.detailKey)) return
        viewModelScope.launch {
            // An add-on title: details from the first add-on serving meta for its type and id.
            val src = if (item.isAddon) c.addonSource else {
                val p = providerOf(item) ?: return@launch
                // M3U has no movie details, and asking would download and hold the whole playlist; Stalker has no detail call.
                if (item.kind == Kind.MOVIE && !p.type.xtream && !p.type.mediaServer) return@launch
                source(p)
            }
            runCatching {
                if (item.kind == Kind.MOVIE) src.movieDetail(item.remoteId).let {
                    VodDetail(it.backdrop, it.plot, it.genre, it.director, it.cast, it.durationSecs, height = it.height)
                } else src.seriesDetail(item.remoteId).let {
                    VodDetail(it.backdrop, it.plot, it.genre, null, null, null, it.episodes)
                }
            }.onSuccess { d -> detailCache[item.detailKey] = d; details.value = detailCache.snapshot() }
                .onFailure { Log.w("IptvVod", "Detail failed for ${item.name}", it) }
        }
    }

    /** The item's own playlist (another one's, from Continue watching or Favourites). */
    /** [item]'s details, loading them if needed (null if they can't be had within [timeoutMs]). */
    suspend fun detailNow(item: VodItem, timeoutMs: Long = 15_000): VodDetail? {
        loadDetail(item)
        return kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { details.first { it.containsKey(item.detailKey) }[item.detailKey] }
    }

    private suspend fun providerOf(item: VodItem): ProviderEntity? =
        provider.value?.takeIf { it.id == item.providerId } ?: c.db.providerDao().get(item.providerId)

    fun toggleFavourite(item: VodItem) {
        // An add-on title: kept apart (no playlist to keep it under), only with the setting on (the page hides the button otherwise).
        if (item.isAddon) {
            if (addonFavouritesOn.value) viewModelScope.launch {
                c.addonFavourites.toggle(org.imdtv.iptvtv.data.addons.AddonFavourite(item.kind, item.remoteId, item.name, item.poster, item.year, item.rating, System.currentTimeMillis()))
            }
            return
        }
        viewModelScope.launch {
            if (favourites.value.any { it.id == item.id }) c.db.favouriteDao().remove(item.providerId, item.kind, item.id)
            else c.db.favouriteDao().add(FavouriteEntity(item.providerId, item.kind, item.id, System.currentTimeMillis()))
        }
    }

    /** This movie's progress row, or one of this series' episodes ([episode] = its remoteId). */
    fun progressOf(item: VodItem, episode: String = ""): ProgressEntity? =
        progress.value.find { it.kind == item.kind && it.itemId == item.id && it.episode == episode }

    /** Mark watched (Play then starts over) or unwatched (forgets the position too). */
    fun setWatched(item: VodItem, watched: Boolean, episode: String = "") {
        if (item.isAddon) {
            // An add-on title: its progress row (as Continue watching keeps), with what Home needs to show it.
            if (!addonFavouritesOn.value) return
            viewModelScope.launch {
                val label = if (episode.isEmpty()) null else details.value[item.detailKey]?.episodes?.find { it.remoteId == episode }?.let { "S${it.season}:E${it.number}" }
                val row = ProgressEntity(ADDONS_PROVIDER, item.kind, item.id, 0, progressOf(item, episode)?.durationMs ?: 0, System.currentTimeMillis(),
                    completed = watched, episode = episode, title = item.name, poster = item.poster, label = label, remoteId = item.remoteId)
                if (watched) c.db.progressDao().upsert(row) else c.db.progressDao().delete(ADDONS_PROVIDER, item.kind, item.id, episode)
            }
            return
        }
        viewModelScope.launch {
            val row = ProgressEntity(item.providerId, item.kind, item.id, 0, progressOf(item, episode)?.durationMs ?: 0,
                System.currentTimeMillis(), completed = watched, episode = episode)
            if (watched) c.db.progressDao().upsert(row) else c.db.progressDao().delete(item.providerId, item.kind, item.id, episode)
            c.providerRepository.reportProgress(row) // unwatched: position 0, not completed = the server forgets it too
        }
    }

    // shortcut: learned heights live in a small prefs file, not Room; move them to the DB if the list grows large.
    private val heightPrefs = app.getSharedPreferences("vod_heights", android.content.Context.MODE_PRIVATE)
    private fun heightKey(item: VodItem) = "${item.providerId}:${item.kind}:${item.remoteId}"
    /** Heights read from streams as they played (B1), so the detail page can show them next time. */
    val learnedHeights = MutableStateFlow<Map<String, Int>>(emptyMap())
    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { // a file read: off the main thread
            learnedHeights.value = heightPrefs.all.mapNotNull { (k, v) -> (v as? Int)?.let { k to it } }.toMap() + learnedHeights.value
        }
    }
    fun learnedHeight(item: VodItem): Int? = learnedHeights.value[heightKey(item)]
    private var learn: kotlinx.coroutines.Job? = null
    /** #71: the link playing and where its intro is. */
    val intro = MutableStateFlow<Pair<String, LongRange>?>(null)
    private var introJob: kotlinx.coroutines.Job? = null
    /** The episode started last: its link, series and remoteId. */
    private var playing: Triple<String, VodItem, String>? = null

    /** #71: the episode at [url] ended: starts the one after it and returns (series, episode); null = off, the last one, or not an episode. */
    /** [pressed]: the Next episode button, which works with Auto-play off too. */
    fun playNext(url: String, pressed: Boolean = false): Pair<VodItem, org.imdtv.iptvtv.data.model.Episode>? {
        if (!pressed && (!autoplayNext.value || url == stayedOn)) return null
        val (_, item, id) = playing?.takeIf { it.first == url } ?: return null
        val next = nextAfter(url) ?: return null
        stayedOn = null
        c.watchProgress.save() // the one that ended counts as watched before the player moves on
        play(next.streamUrl, item, next.remoteId)
        return item to next
    }

    /**
     * The player's Episodes panel: [ep] of the series playing from [url] plays now, from where it was left (as on the title's
     * page); the one playing first counts its place. Returns the series, or null when [url] isn't an episode.
     */
    fun playEpisode(url: String?, ep: org.imdtv.iptvtv.data.model.Episode): VodItem? {
        val (_, item, _) = playing?.takeIf { it.first == url } ?: return null
        c.watchProgress.save()
        val row = progress.value.find { it.kind == item.kind && it.itemId == item.id && it.episode == ep.remoteId }
        play(ep.streamUrl, item, ep.remoteId, org.imdtv.iptvtv.player.resumeAt(row))
        return item
    }

    /** The episode after the one playing from [url]; null = the last one, or not an episode. */
    fun nextAfter(url: String?): org.imdtv.iptvtv.data.model.Episode? = playing?.takeIf { it.first == url }
        ?.let { (_, item, id) -> org.imdtv.iptvtv.player.episodeAfter(details.value[item.detailKey]?.episodes.orEmpty(), id) }

    /** Back on the Next episode button: this episode ends without starting the next. */
    fun stayOn(url: String) { stayedOn = url }
    private var stayedOn: String? = null

    val autoplayNext = c.settings.settings.map { it.autoplayNext }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * Plays [url] from [startMs]; for [item] (the movie, or the series [episode] belongs to: its remoteId) remembers
     * the picture height once known, and where it's left (see WatchProgress). [external]: the title, to open it in another
     * player app instead (its position isn't known afterwards, so nothing is remembered).
     */
    fun play(url: String, item: VodItem? = null, episode: String = "", startMs: Long = 0, title: String = item?.name.orEmpty(), external: String? = null, onStart: () -> Unit = {}) {
        val showList = listNext.also { listNext = false } // Hold OK on Play: this one Play shows the list
        viewModelScope.launch {
            // An add-on title has no playlist: nothing of the one in use (login, progress) applies to it.
            val p = if (item?.isAddon == true) null else item?.let { providerOf(it) } ?: provider.value
            // Parental controls: a locked category's titles need the PIN. shortcut: no VOD age ratings (list APIs carry none), add them if a provider field proves reliable.
            val cat = item?.categoryId
            if (cat != null) {
                val locked = c.settings.settings.first().let { s -> s.parentalOn && s.parentalLocked(c.db.categoryDao().get(cat)?.parentalLock == true, null) }
                if (!c.parental.allow(locked, "v${item.kind}${item.id}", Long.MAX_VALUE, ask = true)) return@launch
            }
            if (url.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY)) {
                // A Stremio account's titles ask its add-ons; an add-on title (or no Stremio playlist) the Addons page's.
                val src = (p?.let { source(it) } as? org.imdtv.iptvtv.data.source.StremioSource) ?: c.addonSource
                chooseStream(src, url, title, p, item, episode, startMs, onStart, external, showList)
                return@launch
            }
            if (external != null) {
                val link = if (org.imdtv.iptvtv.data.source.isStalkerLink(url)) runCatching { c.stalkerLinks.resolve(url) }.getOrNull() else url
                openExternal(link, p, external, startMs)
                return@launch
            }
            // #47: Plex keeps sidecar subtitles as separate streams; a failed lookup just plays without them.
            val subs = if (p?.type == org.imdtv.iptvtv.data.db.ProviderType.PLEX && item != null)
                runCatching { source(p).subtitles(episode.ifEmpty { item.remoteId }) }.getOrDefault(emptyList()) else emptyList()
            startPlay(p, url, item, episode, startMs, subs + onlineSubs(item, episode))
            onStart()
        }
    }

    /** #133: a subtitle file from the user's OpenSubtitles/SubDL account; none when it's off or nothing matches. */
    private suspend fun onlineSubs(item: VodItem?, episode: String): List<org.imdtv.iptvtv.data.source.SideSubtitle> {
        item ?: return emptyList()
        val s = c.settings.settings.first()
        val src = runCatching { org.imdtv.iptvtv.data.source.OnlineSubs.valueOf(s.onlineSubs) }.getOrDefault(org.imdtv.iptvtv.data.source.OnlineSubs.OFF)
        if (src == org.imdtv.iptvtv.data.source.OnlineSubs.OFF) return emptyList()
        val ep = details.value[item.detailKey]?.episodes?.firstOrNull { it.remoteId == episode }
        return c.onlineSubtitles.find(src, s.onlineSubsKey, org.imdtv.iptvtv.data.source.subtitleQuery(item.name), item.year,
            ep?.season, ep?.number, s.subtitleLanguage ?: java.util.Locale.getDefault().language)
    }

    // --- Stremio add-on streams: every add-on asked at once, the list filling in as they answer ---

    /** The stream list on the detail page: [ranked] best first (Settings › Addons › Sources), [groups] each add-on's state. */
    /** [auto]: Auto-play best source is choosing. [asked]: the add-ons serving streams are known ([groups] empty then = none of them does). */
    data class StreamChoice(val title: String, val groups: List<org.imdtv.iptvtv.data.addons.StreamGroup>, val auto: Boolean, val asked: Boolean = false,
                            val ranked: List<org.imdtv.iptvtv.data.addons.RankedStream> = emptyList())
    val streamChoice = MutableStateFlow<StreamChoice?>(null)
    private var choiceJob: kotlinx.coroutines.Job? = null
    private var onChosen: ((org.imdtv.iptvtv.data.addons.AddonStream) -> Unit)? = null

    /** One title's (or episode's) source search: the answers so far, shared by the background lookup and the list. */
    private class Lookup(val play: String, val at: Long) {
        val groups = MutableStateFlow<List<org.imdtv.iptvtv.data.addons.StreamGroup>?>(null) // null = not asked yet
        @Volatile var done = false
        var job: kotlinx.coroutines.Job? = null
        /** Lists showing it: it isn't stopped while one is. */
        var users = 0
    }
    /** Found sources, kept [SOURCES_KEEP_MS] per title/episode; at most [MAX_LOOKUPS] (the oldest go). Main thread only. */
    private val lookups = object : LinkedHashMap<String, Lookup>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lookup>?) = size > MAX_LOOKUPS
    }
    private var background: Lookup? = null
    private var prefetchFor: String? = null
    private var prefetchItem: Pair<Kind, Long>? = null

    private fun usable(l: Lookup?) = l?.takeIf { System.currentTimeMillis() - it.at < SOURCES_KEEP_MS && (it.done || it.job?.isActive == true) }

    /** [play]'s search: one found less than 20 minutes ago (or still running), else a new one with the Source search limit. */
    private suspend fun lookup(src: org.imdtv.iptvtv.data.source.StremioSource, play: String): Lookup {
        usable(lookups[play])?.let { return it }
        val limit = c.settings.settings.first().sourceSearchSec * 1000L
        val l = Lookup(play, System.currentTimeMillis())
        l.job = viewModelScope.launch { src.streams(play, limit).collect { l.groups.value = it }; l.done = true }
        lookups[play] = l
        return l
    }

    private suspend fun stremioSource(item: VodItem?): org.imdtv.iptvtv.data.source.StremioSource {
        val p = if (item == null || item.isAddon) null else providerOf(item)
        return (p?.let { source(it) } as? org.imdtv.iptvtv.data.source.StremioSource) ?: c.addonSource
    }

    /**
     * Find sources before you press Play: the page's movie, or the episode its Play button points to, is looked up in the
     * background. One at a time: a new page's lookup stops the last one unless it finished (then it's kept).
     */
    fun prefetchSources(item: VodItem, play: String?) {
        if (play == null || !play.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY)) return
        prefetchFor = play
        prefetchItem = item.detailKey
        viewModelScope.launch {
            if (!c.settings.settings.first().prefetchSources) return@launch
            val src = stremioSource(item)
            if (prefetchFor != play) return@launch // the page was left meanwhile
            background?.takeIf { it.play != play }?.let(::dropBackground)
            background = lookup(src, play)
        }
    }

    /** [item]'s page was left: its unfinished background lookup stops, unless the source list is showing it. Another page's stays. */
    fun stopPrefetch(item: VodItem) {
        if (prefetchItem != item.detailKey) return
        prefetchFor = null; prefetchItem = null
        background?.let(::dropBackground)
    }

    private fun dropBackground(l: Lookup) {
        if (background === l) background = null
        if (!l.done && l.users == 0) { l.job?.cancel(); if (lookups[l.play] === l) lookups.remove(l.play) }
    }

    /** Hold OK on Play: the next Play shows the list even with Auto-play best source on. */
    fun listNextPlay() { listNext = true }
    private var listNext = false

    private val decoders by lazy {
        val infos = runCatching { android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }.getOrDefault(emptyList())
        // A software decoder alone is too slow for HEVC/AV1 films on a TV box.
        fun hw(i: android.media.MediaCodecInfo) = if (android.os.Build.VERSION.SDK_INT >= 29) i.isHardwareAccelerated
            else !i.name.lowercase().let { it.startsWith("omx.google.") || it.startsWith("c2.android.") || it.contains("ffmpeg") }
        fun has(mime: String, hardware: Boolean) = infos.any { i -> (!hardware || hw(i)) && i.supportedTypes.any { it.equals(mime, true) } }
        Triple(has("video/av01", true), has("video/dolby-vision", false), has("video/hevc", true))
    }
    private val slowBox by lazy {
        val am = app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val m = android.app.ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        am.isLowRamDevice || m.totalMem < 2_500_000_000L
    }
    private fun sourcePrefs(s: org.imdtv.iptvtv.data.settings.AppSettings) = decoders.let { (av1, dv, hevc) ->
        org.imdtv.iptvtv.data.addons.SourcePrefs(s.sourceLanguage, s.sourceQuality, av1 = av1, dolbyVision = dv, hevc = hevc, slowBox = slowBox)
    }

    /** [external]: Playback › External player is on: the picked stream opens there, as a playlist title's does. */
    private suspend fun chooseStream(src: org.imdtv.iptvtv.data.source.StremioSource, url: String, title: String, p: ProviderEntity?, item: VodItem?,
                             episode: String, startMs: Long, onStart: () -> Unit, external: String? = null, showList: Boolean = false) {
        cancelStreams()
        lastAddon = AddonPlay(src, url, title, p, item, episode)
        val s = c.settings.settings.first()
        val auto = s.autoPlayBest && !showList
        val prefs = sourcePrefs(s)
        val name = item?.name.orEmpty()
        // Subtitles are asked for at the same time; by the time a stream is picked they've usually answered.
        val subs = viewModelScope.async { runCatching { src.addonSubtitles(url) }.getOrDefault(emptyList()) }
        val l = lookup(src, url)
        val tried = HashSet<String>()
        fun start(st: org.imdtv.iptvtv.data.addons.AddonStream, chosenByAuto: Boolean) {
            val link = st.playUrl ?: return
            tried += link
            choiceJob?.cancel(); streamChoice.value = null; onChosen = null
            viewModelScope.launch {
                if (external != null) { openExternal(link, p, external, startMs); return@launch }
                val extra = kotlinx.coroutines.withTimeoutOrNull(1_500) { subs.await() }.orEmpty()
                val all = (st.subtitles + extra).distinctBy { it.url }.map { org.imdtv.iptvtv.player.ExternalSubtitle(it.url, it.lang).side() }
                startPlay(p, link, item, episode, startMs, all, addon = true)
                if (!chosenByAuto) return@launch onStart()
                val r = org.imdtv.iptvtv.data.addons.SourceRanking.describe(st, "", 0, name)
                c.recordings.prompt.value = org.imdtv.iptvtv.recording.Prompt.Notice(app.getString(R.string.vod_source_playing,
                    listOfNotNull(st.name.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }, r.qualityLabel, r.languageLabel).joinToString(" · ")))
                // It fails: the next best (2 more tries), then the list on the page.
                player.failover = { failed ->
                    if (failed != link) false else {
                        val next = (org.imdtv.iptvtv.data.addons.SourceRanking.autoPick(l.groups.value.orEmpty(), prefs, name, tried) as? org.imdtv.iptvtv.data.addons.AutoPick.Play)?.stream
                        if (next != null && tried.size < AUTO_TRIES) { Log.i("IptvVod", "source failed, trying the next best"); start(next, true); true }
                        else { showList(title, l, prefs, name, ::start); false }
                    }
                }
                onStart()
            }
        }
        onChosen = { st -> start(st, false) }
        if (!auto) return showList(title, l, prefs, name, ::start)
        streamChoice.value = StreamChoice(title, l.groups.value.orEmpty(), true, l.groups.value != null)
        l.users++
        choiceJob = viewModelScope.launch {
            try {
                l.groups.collect { groups ->
                    if (groups == null || streamChoice.value == null) return@collect
                    streamChoice.value = StreamChoice(title, groups, true, asked = true, ranked = org.imdtv.iptvtv.data.addons.SourceRanking.rank(groups, prefs, name))
                    when (val pick = org.imdtv.iptvtv.data.addons.SourceRanking.autoPick(groups, prefs, name)) {
                        is org.imdtv.iptvtv.data.addons.AutoPick.Play -> { start(pick.stream, true); return@collect }
                        // Nothing playable: the list stays open, saying so.
                        org.imdtv.iptvtv.data.addons.AutoPick.None -> streamChoice.value = streamChoice.value?.copy(auto = false)
                        org.imdtv.iptvtv.data.addons.AutoPick.Wait -> Unit
                    }
                }
            } finally { l.users-- }
        }
    }

    /** The ranked list, filling in as the add-ons answer; OK plays one. */
    private fun showList(title: String, l: Lookup, prefs: org.imdtv.iptvtv.data.addons.SourcePrefs, name: String,
                         start: (org.imdtv.iptvtv.data.addons.AddonStream, Boolean) -> Unit) {
        choiceJob?.cancel()
        onChosen = { st -> start(st, false) }
        streamChoice.value = StreamChoice(title, l.groups.value.orEmpty(), false, l.groups.value != null)
        l.users++
        choiceJob = viewModelScope.launch {
            try {
                l.groups.collect { groups ->
                    if (groups == null || streamChoice.value == null) return@collect
                    streamChoice.value = StreamChoice(title, groups, false, asked = true, ranked = org.imdtv.iptvtv.data.addons.SourceRanking.rank(groups, prefs, name))
                }
            } finally { l.users-- }
        }
    }

    /** [link] in the chosen external player (Playback › External player); a notice when no app can play it. */
    private fun openExternal(link: String?, p: ProviderEntity?, title: String, startMs: Long) {
        val opened = link != null && org.imdtv.iptvtv.player.canOpenExternally(link) &&
            org.imdtv.iptvtv.player.openExternally(app, org.imdtv.iptvtv.data.source.streamRequest(link, p?.userAgent, p?.login()), title, startMs)
        if (!opened) android.widget.Toast.makeText(app, R.string.vod_external_none, android.widget.Toast.LENGTH_LONG).show()
    }

    /** OK on a stream in the list. */
    fun pickStream(s: org.imdtv.iptvtv.data.addons.AddonStream) { onChosen?.invoke(s) }

    /** Back on the list (or leaving the page): the list closes; what was found is kept (20 min) for the next Play. */
    fun cancelStreams() { choiceJob?.cancel(); choiceJob = null; streamChoice.value = null; onChosen = null }

    // --- Stremio add-on catalogs as home rows (Settings › Addons) ---

    /** A catalog row: "Cinemeta – Popular", in add-on order; [genre]: only that genre (a genre picked in the categories panel). */
    data class AddonRow(val key: String, val title: String, val addon: org.imdtv.iptvtv.data.source.StremioAddon, val catalog: org.imdtv.iptvtv.data.source.StremioCatalog,
                        val genre: String? = null)

    // --- Add-on categories (the categories panel's add-on groups) ---

    /** What the panel's add-on part offers for this tab, in Settings › Addons order; from the saved manifests (no fetch). */
    private val enabledAddons = c.addons.enabled.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val addonGroups: StateFlow<List<AddonGroup>> = combine(enabledAddons, kind) { list, k -> addonGroupsOf(list, k) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The add-on choice shown now (null = none: All, or a playlist category in [gridCategory]). */
    val addonPick = MutableStateFlow<AddonPick?>(null)
    /** Add-on groups and genre lists opened in the panel (catalog lists start open, genre lists closed). */
    val expandedAddon = MutableStateFlow<Set<String>>(emptySet())

    /** A choice from the panel: an add-on choice clears a playlist category and back. Remembered per tab (Movies, Shows). */
    fun pickAddon(p: AddonPick?) {
        addonPick.value = p
        if (p != null) gridCategory.value = null
        focused.value = null
        pickPrefs.edit().putString("pick_${kind.value.name}", p?.let(AddonPick::encode)).apply()
    }
    private val pickPrefs = app.getSharedPreferences("vod_categories", android.content.Context.MODE_PRIVATE)
    /** The last add-on choice on [k]'s tab, once its add-on and catalog are still there. */
    private fun restorePick(k: Kind) {
        val saved = pickPrefs.getString("pick_${k.name}", null) ?: return
        addonPick.value = AddonPick.decode(saved, addonGroupsOf(enabledAddons.value, k))
    }

    /** One page of [row] (its genre, if any), from [skip]; null = the add-on didn't answer. */
    suspend fun addonPageOrNull(row: AddonRow, skip: Int): List<VodItem>? =
        try { c.addonClient.catalog(row.addon, row.catalog, skip, genre = row.genre).mapNotNull { addonItem(it, row.catalog.kind ?: kind.value) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Log.w("IptvVod", "${row.addon.name} – ${row.catalog.name}${row.genre?.let { " / $it" }.orEmpty()}: ${e.message}"); null }

    val addonRows: StateFlow<List<AddonRow>> = combine(c.addons.enabled, kind) { list, k ->
        list.flatMapIndexed { i, a -> a.catalogs.filter { it.kind == k }.map { AddonRow("$i/${it.key}", "${a.name} – ${it.name}", a, it) } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** One page of [row] from [skip]; the caller's scope cancels it when the row leaves the screen. Failures give an empty page. */
    suspend fun addonPage(row: AddonRow, skip: Int): List<VodItem> = addonPageOrNull(row, skip).orEmpty()

    private fun addonItem(m: kotlinx.serialization.json.JsonElement, k: Kind): VodItem? = c.addonSource.card(m)?.let { card ->
        VodItem(addonItemId(k, card.id), k, card.id, card.name, card.poster, card.year, card.rating, null,
            if (k == Kind.MOVIE) "${org.imdtv.iptvtv.data.source.STREMIO_PLAY}movie/${card.id}" else null, ADDONS_PROVIDER)
    }

    private val similar = org.imdtv.iptvtv.data.addons.AddonSimilar(c.addonClient)
    /** Suggestions per add-on movie for [SIMILAR_KEEP_MS] (the latest [SIMILAR_CACHE] movies). */
    private val similarCache = object : LinkedHashMap<String, Pair<Long, List<VodItem>>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<VodItem>>>?) = size > SIMILAR_CACHE
    }

    /** An add-on movie's "More like this" (see AddonSimilar); empty for anything else or when nothing answers. */
    suspend fun moreLikeThis(item: VodItem): List<VodItem> {
        if (!item.isAddon || item.kind != Kind.MOVIE) return emptyList()
        val now = System.currentTimeMillis()
        similarCache[item.remoteId]?.takeIf { now - it.first < SIMILAR_KEEP_MS }?.let { return it.second }
        val addons = c.addons.enabledNow()
        val meta = try { c.addonClient.meta(addons, "movie", item.remoteId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
        val r = similar.find(addons, item.remoteId, meta, c.settings.settings.first().tmdbKey)
        Log.i("IptvVod", "More like this: ${r.metas.size} from ${r.source}")
        return r.metas.mapNotNull { addonItem(it, Kind.MOVIE) }.filter { it.remoteId != item.remoteId }
            .also { similarCache[item.remoteId] = now to it }
    }

    /** The search bar on Movies or Series (no category picked) also asks every add-on catalog that takes a search. */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    val addonMatches: StateFlow<List<VodItem>?> = combine(query, kind, gridCategory) { q, k, g -> Triple(q, k, g) }
        .debounce(400).distinctUntilChanged()
        .flatMapLatest { (q, k, g) ->
            if (g != null || org.imdtv.iptvtv.data.search.queryWords(q).isEmpty()) flowOf<List<VodItem>?>(null)
            else kotlinx.coroutines.flow.flow<List<VodItem>?> {
                emit(emptyList()) // searching: an empty list (not null) while the add-ons answer
                emit(addonSearch(k, q.trim()))
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    /** Add-on searches running (a counter: a cancelled one finishing late mustn't clear the newer one's flag). */
    private val searchesRunning = java.util.concurrent.atomic.AtomicInteger()
    val addonSearching = MutableStateFlow(false)

    private suspend fun addonSearch(k: Kind, q: String): List<VodItem> = kotlinx.coroutines.coroutineScope {
        addonSearching.value = searchesRunning.incrementAndGet() > 0
        try {
            c.addons.enabledNow().flatMap { a -> a.searchCatalogs.filter { it.kind == k }.map { a to it } }.map { (a, cat) ->
                async {
                    kotlinx.coroutines.withTimeoutOrNull(ADDON_SEARCH_MS) {
                        try { c.addonClient.catalog(a, cat, search = q) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { Log.w("IptvVod", "${a.name} search failed: ${e.message}"); null }
                    }.orEmpty()
                }
            }.awaitAll().flatten().mapNotNull { addonItem(it, k) }.distinctBy { it.remoteId }
        } finally { addonSearching.value = searchesRunning.decrementAndGet() > 0 }
    }

    val parentalOn: StateFlow<Boolean> = c.settings.settings.map { it.parentalOn }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    /** Hold OK on a category in the rail › Enable / Disable Parental Lock; unlocking takes the PIN. */
    fun setParentalLock(cat: CategoryEntity, on: Boolean) {
        viewModelScope.launch { if (on || c.parental.askPin()) c.db.categoryDao().setParentalLock(cat.id, on) }
    }

    /** What the movie/series player's controls show: the link playing, its title, episode and details. */
    data class NowPlaying(val url: String, val item: VodItem?, val episode: org.imdtv.iptvtv.data.model.Episode?, val detail: VodDetail?,
                          /** An add-on title: the Sources button reopens its stream list. */ val addon: Boolean)
    val nowPlaying = MutableStateFlow<NowPlaying?>(null)

    /** The add-on title last asked for, to show its sources again from the player (Sources button). */
    private class AddonPlay(val src: org.imdtv.iptvtv.data.source.StremioSource, val url: String, val title: String, val p: ProviderEntity?, val item: VodItem?, val episode: String)
    private var lastAddon: AddonPlay? = null

    /** The player's Sources button: the stream list again; the one picked plays on from [positionMs]. */
    fun showSources(positionMs: Long) {
        val a = lastAddon ?: return
        viewModelScope.launch { chooseStream(a.src, a.url, a.title, a.p, a.item, a.episode, positionMs, {}, null, showList = true) }
    }

    private fun startPlay(p: ProviderEntity?, url: String, item: VodItem?, episode: String, startMs: Long,
                          subs: List<org.imdtv.iptvtv.data.source.SideSubtitle> = emptyList(), addon: Boolean = false) {
        player.failover = null // the auto-played source's next-best plan sets its own after this
        nowPlaying.value = NowPlaying(url, item, item?.let { details.value[it.detailKey] }?.episodes?.firstOrNull { it.remoteId == episode && episode.isNotEmpty() },
            item?.let { details.value[it.detailKey] }, addon)
        player.play(url, p?.userAgent, p?.login(), vod = true, startMs = startMs, subtitles = subs,
            parallel = p?.type == org.imdtv.iptvtv.data.db.ProviderType.PLEX || p?.type == org.imdtv.iptvtv.data.db.ProviderType.JELLYFIN || p?.type == org.imdtv.iptvtv.data.db.ProviderType.EMBY)
        learn?.cancel()
        introJob?.cancel()
        intro.value = null
        if (p?.type?.mediaServer == true && item?.kind == Kind.SERIES && episode.isNotEmpty()) introJob = viewModelScope.launch {
            runCatching { source(p).intro(episode) }.onFailure { Log.i("IptvVod", "No intro markers: $it") }.getOrNull()?.let { intro.value = url to it }
        }
        stayedOn = null
        playing = item?.takeIf { it.kind == Kind.SERIES }?.let { Triple(url, it, episode) }
        if (item == null) return
        // Add-on titles have no playlist: their rows go under ADDONS_PROVIDER, with what Home needs to show them.
        val label = if (episode.isEmpty()) null else details.value[item.detailKey]?.episodes?.find { it.remoteId == episode }?.let { "S${it.season}:E${it.number}" }
        val meta = org.imdtv.iptvtv.player.ProgressMeta(item.name, item.poster, label, item.remoteId)
        (p?.id ?: ADDONS_PROVIDER.takeIf { item.isAddon })?.let { c.watchProgress.start(it, item.kind, item.id, episode, url, meta) }
        val key = heightKey(item)
        learn = viewModelScope.launch {
            // Only while this stream is still the one playing: a live channel tuned after a failed start mustn't count.
            val h = player.formats.takeWhile { player.playingUrl.value == url }.firstOrNull { f -> f.height != null }?.height ?: return@launch
            if (learnedHeights.value[key] != h) { heightPrefs.edit().putInt(key, h).apply(); learnedHeights.value = learnedHeights.value + (key to h) }
        }
    }

    companion object {
        const val ROW_LIMIT = 30
        const val GRID_LIMIT = 600
        /** The Continue watching pseudo-category (not a row in the category table). */
        const val CONTINUE_ID = -2L
        /** The provider id of Stremio add-on titles (Settings › Addons): no playlist row, never the one in use. */
        const val ADDONS_PROVIDER = -7L
        const val ADDON_SEARCH_MS = 10_000L
        const val SIMILAR_KEEP_MS = 30 * 60_000L
        const val SIMILAR_CACHE = 40
        /** About 100 titles' details (a series counts 1 per 20 episodes more). */
        const val DETAIL_CACHE_UNITS = 100
        /** Found sources are kept this long per title/episode, and this many at most. */
        const val SOURCES_KEEP_MS = 20 * 60_000L
        const val MAX_LOOKUPS = 12
        /** Auto-play best source tries this many sources before showing the list. */
        const val AUTO_TRIES = 3

        /** A stable id for an add-on title, far below every database id and the pseudo ids above. */
        fun addonItemId(k: Kind, remoteId: String): Long = -(1L shl 33) - (("${k.name}|$remoteId").hashCode().toLong() and 0xffffffffL)
    }
}
