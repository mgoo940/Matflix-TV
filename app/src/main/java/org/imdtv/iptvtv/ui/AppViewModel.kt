package org.imdtv.iptvtv.ui

import org.imdtv.iptvtv.data.source.uiText
import org.imdtv.iptvtv.R
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.IptvApp
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.catalogue.parseStripList
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.LastChannelOnStart
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.StreamFormat
import org.imdtv.iptvtv.data.source.MatflixConfig
import org.imdtv.iptvtv.data.source.XtreamAuthException
import org.imdtv.iptvtv.data.source.isXtreamConnectionFailure
import org.imdtv.iptvtv.ui.vod.VodItem
import org.imdtv.iptvtv.ui.vod.item
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.work.EpgRefreshWorker

sealed interface Screen {
    data object Loading : Screen
    /** Add a playlist, or edit [editId]. */
    data class Setup(val editId: Long? = null) : Screen
    data class Settings(val group: org.imdtv.iptvtv.ui.settings.SettingsGroup = org.imdtv.iptvtv.ui.settings.SettingsGroup.PLAYLISTS) : Screen
    data object Live : Screen
    data object Vod : Screen
    data object Search : Screen
    data class Detail(val item: VodItem) : Screen
    /** [recordingId]: a recording is playing; its position is saved on Back. */
    data class Player(val title: String, val live: Boolean, val recordingId: Long? = null) : Screen
    data object Recordings : Screen
    data object Home : Screen
    data object Sports : Screen
    data class SportsMatch(val game: org.imdtv.iptvtv.data.sports.Game) : Screen
    /** #65: up to four live channels at once (AppViewModel.multi). */
    data object MultiWatch : Screen
}

enum class RootBack { FOCUS_MENU, SHOW_HINT, EXIT }

/**
 * Back at a root screen: first press jumps to the top menu, the next shows the exit prompt, the one after exits.
 * With [confirmExit] off, Back at a root exits at once.
 */
fun rootBack(top: Screen, menuFocused: Boolean, hintShowing: Boolean, confirmExit: Boolean) = when {
    !confirmExit || (top != Screen.Live && top != Screen.Vod && top != Screen.Search && top != Screen.Recordings && top != Screen.Home && top != Screen.Sports) -> RootBack.EXIT
    !menuFocused -> RootBack.FOCUS_MENU
    !hintShowing -> RootBack.SHOW_HINT
    else -> RootBack.EXIT
}

/** The screen a top menu tab opens. */
fun tabRoot(t: Tab): Screen = when (t) { Tab.HOME -> Screen.Home; Tab.LIVE -> Screen.Live; Tab.SEARCH -> Screen.Search; Tab.RECORDINGS -> Screen.Recordings; Tab.SPORTS -> Screen.Sports; else -> Screen.Vod }

/** [t] is the tab showing, at its own screen with nothing over it: selecting it again changes nothing. */
fun tabShowing(t: Tab, current: Tab, stack: List<Screen>): Boolean = t != Tab.SETTINGS && t == current && stack == listOf(tabRoot(t))

/** The channel to resume on launch and whether it opens full screen or in the preview window. */
data class StartChannel(val channel: ChannelEntity, val fullScreen: Boolean)

/** The screens at launch; the Player's title is filled in once the channel has loaded. */
fun startStack(hasProvider: Boolean, s: AppSettings, lastChannelExists: Boolean, homeAvailable: Boolean = true): List<Screen> = when {
    !hasProvider -> listOf(Screen.Setup())
    s.lastLiveChannelId != null && lastChannelExists -> when (s.lastChannelOnStart) {
        LastChannelOnStart.FULL_SCREEN -> listOf(Screen.Live, Screen.Player("", live = true))
        LastChannelOnStart.PREVIEW -> listOf(Screen.Live)
        LastChannelOnStart.HOME_PREVIEW -> listOf(if (homeAvailable) Screen.Home else Screen.Live)
        LastChannelOnStart.OFF -> listOf(tabRoot(startTab(s, homeAvailable)))
    }
    else -> listOf(tabRoot(startTab(s, homeAvailable)))
}

/** The start screen's tab (Home or the TV guide); hidden from the top menu, the menu's first item instead (by id, not place). */
fun startTab(s: AppSettings, homeAvailable: Boolean = true): Tab {
    val wanted = if (homeAvailable && startsOnHome(s)) Tab.HOME else Tab.LIVE
    val shown = menuItems(s).map { it.tab }.filter { it != Tab.SETTINGS && (it != Tab.HOME || homeAvailable) }
    return if (shown.isEmpty() || wanted in shown) wanted else shown.first()
}

/** Settings › General › Start screen: Home, the TV guide, or whichever of them was opened last. */
fun startsOnHome(s: AppSettings) = when (s.startScreen) {
    org.imdtv.iptvtv.data.settings.StartScreen.HOME -> true
    org.imdtv.iptvtv.data.settings.StartScreen.GUIDE -> false
    org.imdtv.iptvtv.data.settings.StartScreen.LAST -> s.lastStartHome
}

/** The themes with the top menu that has Home (Glass, Plus); Retro has its own menus. */
fun hasHome(theme: org.imdtv.iptvtv.data.settings.ThemeId) = theme != org.imdtv.iptvtv.data.settings.ThemeId.CELESTIAL_RETRO

/** Destination after completing setup: Home directly after first-time setup (when supported by theme), without keeping Setup on the back stack. */
internal fun setupCompleteDestination(
    isFirstSetup: Boolean,
    settings: AppSettings,
    homeAvailable: Boolean = hasHome(settings.theme),
): Pair<Tab, List<Screen>> {
    val destTab = when {
        isFirstSetup -> if (homeAvailable) Tab.HOME else Tab.LIVE
        else -> startTab(settings, homeAvailable)
    }
    return destTab to listOf(tabRoot(destTab))
}

/** What the loading screen is for. */
enum class FormJob { ADD, EDIT, RESTORE, FOLLOW }

/**
 * The add / edit playlist form: [load] while it imports ([busy]), then [countries] to show and [popular] channels to pick favourites from (adding),
 * then [result]. These say what is being imported themselves: the form may have been left and opened for another playlist.
 */
data class FormState(
    val busy: Boolean = false, val error: String? = null, val connectionFailure: Boolean = false, val load: LoadState? = null, val result: org.imdtv.iptvtv.data.repo.SyncResult? = null,
    val countries: List<org.imdtv.iptvtv.data.db.CountryCount>? = null,
    val popular: List<org.imdtv.iptvtv.data.catalogue.PopularCountry>? = null, val favourites: Int = 0,
    val stremioEligible: Boolean = false, val stremioOffer: Boolean = false,
    val job: FormJob = FormJob.ADD, val notice: String? = null, val name: String = "", val m3u: Boolean = false, val matflix: Boolean = false, val guide: Boolean = true, val providerId: Long? = null,
)

/** True when a real Stremio account (not standalone add-ons by URL) is already linked and enabled. */
internal fun hasLinkedStremioAccount(providers: List<ProviderEntity>): Boolean = providers.any {
    it.type == ProviderType.STREMIO &&
        it.enabled &&
        it.url != org.imdtv.iptvtv.ui.settings.STREMIO_ADDONS_URL &&
        !it.password.isNullOrBlank() &&
        !it.password.startsWith(org.imdtv.iptvtv.data.source.STREMIO_ADDONS)
}

/** Optional Stremio linking runs only during initial setup when adding a playlist and no Stremio account is linked yet. */
internal fun shouldOfferOnboardingStremio(
    job: FormJob,
    isInitialSetup: Boolean,
    hasLinkedStremio: Boolean,
): Boolean = job == FormJob.ADD && isInitialSetup && !hasLinkedStremio

internal sealed interface XtreamServerResolution {
    data class Valid(val url: String) : XtreamServerResolution
    data object InvalidHttpsUrl : XtreamServerResolution
    data object ConfirmationRequired : XtreamServerResolution
}

/**
 * Resolves the effective Xtream Codes server URL for Matflix TV:
 * - Editing an existing playlist always preserves its saved server URL (never resets an alternative server back to default).
 * - Adding a new playlist defaults to [MatflixConfig.XTREAM_SERVER_URL], and only allows a different HTTPS address
 *   when validated by [MatflixConfig.validateAlternativeServerUrl] and explicitly confirmed by the user.
 */
internal fun resolveMatflixXtreamServerUrl(
    editing: ProviderEntity?,
    requestedUrl: String,
    alternativeServerConfirmed: Boolean,
): XtreamServerResolution {
    if (editing != null) {
        return XtreamServerResolution.Valid(MatflixConfig.normalizeUrl(editing.url) ?: MatflixConfig.XTREAM_SERVER_URL)
    }
    val normalized = MatflixConfig.normalizeUrl(requestedUrl)
    if (normalized == null || MatflixConfig.isMatflixServer(normalized)) {
        return XtreamServerResolution.Valid(MatflixConfig.XTREAM_SERVER_URL)
    }
    val validated = MatflixConfig.validateAlternativeServerUrl(normalized) ?: return XtreamServerResolution.InvalidHttpsUrl
    if (!alternativeServerConfirmed) return XtreamServerResolution.ConfirmationRequired
    return XtreamServerResolution.Valid(validated)
}

/** Navigation stack, provider setup form and the shared player. */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    private fun str(@androidx.annotation.StringRes id: Int, vararg a: Any): String = getApplication<Application>().getString(id, *a)
    val player get() = c.playerManager

    val stack = MutableStateFlow<List<Screen>>(listOf(Screen.Loading))
    val tab = MutableStateFlow(Tab.LIVE)
    val form = MutableStateFlow(FormState())
    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    /** Set once at launch when the app resumes the last channel (full screen or preview); the activity hands it to LiveViewModel. */
    val startChannel = MutableStateFlow<StartChannel?>(null)
    /** Active subscription reminder, expiry alert, or renewal confirmation dialog (evaluated locally, never interrupting fullscreen playback). */
    val subscriptionPrompt = MutableStateFlow<org.imdtv.iptvtv.data.subscription.SubscriptionPrompt?>(null)
    val subscriptionCheckingIds: StateFlow<Set<Long>> get() = c.subscriptions.checkingIds
    val subscriptionDialogStatus = MutableStateFlow<String?>(null)
    val subscriptionAccounts = c.subscriptions.accounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val subscriptionPendingRenewals = c.subscriptions.pendingRenewals.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    private var hasProvider = false

    init {
        // EPG schedule follows the interval setting (re-enqueued with UPDATE when it changes).
        viewModelScope.launch {
            c.settings.settings.map { it.epgUpdateIntervalHours }.distinctUntilChanged()
                .collect { EpgRefreshWorker.schedule(getApplication(), it) }
        }
        viewModelScope.launch {
            // One periodic run at the shorter interval; each playlist or server is synced only once its own interval is up.
            c.settings.settings.map { minOf(it.playlistUpdateHours, it.serverUpdateHours) }.distinctUntilChanged()
                .collect { org.imdtv.iptvtv.work.CatalogueSyncWorker.schedule(getApplication(), it) }
        }
        viewModelScope.launch {
            // Off: still collapse a backlog of queued runs left by 0.5.1 and older.
            EpgRefreshWorker.runNow(getApplication(), org.imdtv.iptvtv.work.GuideUpdateReason.APP_START, automatic = true, backlogOnly = !c.settings.settings.first().epgUpdateOnStart)
            // Besides the schedule, only a playlist with no guide data at all gets one now (its first download).
            val empty = c.db.providerDao().liveIds().filter { !c.db.epgDao().hasProgrammes(it) }
            if (empty.isNotEmpty()) EpgRefreshWorker.runNow(getApplication(), org.imdtv.iptvtv.work.GuideUpdateReason.FIRST_GUIDE, automatic = true)
        }
        viewModelScope.launch {
            c.watchNext
            val link = homeCard.also { homeCard = null }
            val active = c.providerRepository.activeProviderId.first()
            hasProvider = active != null
            // A home screen card (#67): its channel plays, whatever Last channel on start says.
            val s = c.settings.settings.first().let { if (link == org.imdtv.iptvtv.home.WatchNext.LIVE) it.copy(lastChannelOnStart = LastChannelOnStart.FULL_SCREEN) else it }
            // Must belong to the active playlist: the id may be left over from one since switched or deleted.
            val last = s.lastLiveChannelId?.let { c.db.channelDao().get(it) }?.takeIf { it.providerId == active }
            val start = startStack(hasProvider, s, last != null, homeAvailable = hasHome(s.theme))
            if (start.size == 1 && start.single() !is Screen.Setup) {
                tab.value = when (start.single()) {
                    Screen.Home -> Tab.HOME
                    Screen.Live -> Tab.LIVE
                    else -> startTab(s, hasHome(s.theme))
                }
            }
            if (start.last() is Screen.Player && last != null) {
                startChannel.value = StartChannel(last, fullScreen = true)
                stack.value = listOf(Screen.Live, Screen.Player(last.displayName(org.imdtv.iptvtv.data.catalogue.channelStrip(c.db.providerDao().get(last.providerId)?.nameStrip, s.removeNameSymbols)), live = true))
            } else {
                if (hasProvider && last != null && (s.lastChannelOnStart == LastChannelOnStart.PREVIEW || s.lastChannelOnStart == LastChannelOnStart.HOME_PREVIEW)) {
                    startChannel.value = StartChannel(last, fullScreen = false)
                }
                stack.value = start
            }
            val (kind, id) = org.imdtv.iptvtv.home.WatchNext.vodTarget(link) ?: return@launch
            val item = (if (kind == Kind.MOVIE) c.db.movieDao().byIds(listOf(id)).firstOrNull()?.item() else c.db.seriesDao().byIds(listOf(id)).firstOrNull()?.item())
            if (item != null && hasProvider) { tab.value = if (kind == Kind.MOVIE) Tab.MOVIES else Tab.SERIES; stack.value = listOf(Screen.Vod, Screen.Detail(item)) }
        }
    }

    companion object {
        /** The home screen card the app was opened from, set by MainActivity before this is created. */
        @Volatile var homeCard: String? = null
    }

    private fun push(s: Screen) {
        // #142 Lock settings: the PIN first, remembered like a locked channel's (Ask for the PIN).
        if (s is Screen.Settings && settings.value.let { it.lockSettings && it.parentalOn && it.parentalPin != null }) viewModelScope.launch {
            if (c.parental.allow(true, "settings", 0, ask = true)) stack.value = stack.value + s
        } else stack.value = stack.value + s
    }

    /** [browsing]: opened by the top menu's highlight resting on it (focus stays in the menu); playback carries on until the tab is entered ([enteredTab]). */
    fun selectTab(t: Tab, browsing: Boolean = false) {
        if (pickingMulti && t != Tab.LIVE) { pickingMulti = false; dropTiles() } // gave up adding: the hidden tiles stop
        if (t == Tab.SETTINGS) { push(Screen.Settings()); return }
        // OK on the tab already showing (Live while on Live): nothing at all, no reload, no stopping the preview.
        if (tabShowing(t, tab.value, stack.value)) return
        // The live preview shouldn't keep playing behind Movies/Series; Home shows it in its window, so it carries on there,
        // and Celestial Q shows it in its left column on every page (Sky Q).
        if (t != Tab.LIVE && t != Tab.HOME && !browsing && settings.value.theme != org.imdtv.iptvtv.data.settings.ThemeId.CELESTIAL_Q) player.stop()
        tab.value = t
        stack.value = listOf(tabRoot(t))
        // Start screen › Last used: Home or the TV guide, whichever was opened last.
        if ((t == Tab.HOME || t == Tab.LIVE) && settings.value.lastStartHome != (t == Tab.HOME)) viewModelScope.launch { c.settings.update { it.copy(lastStartHome = t == Tab.HOME) } }
    }

    /** Down or OK from the menu into a tab opened while browsing: now it's as if picked (Movies/Series stop the live stream). */
    fun enteredTab() { if (tab.value != Tab.LIVE && tab.value != Tab.HOME && stack.value.size == 1) player.stop() }

    /** Watch a channel full screen from anywhere; full screen already: just the channel changes (Back returns where it was). */
    fun playLiveFullScreen(title: String) {
        if (stack.value.last() is Screen.Player) stack.value = stack.value.dropLast(1) + Screen.Player(title, live = true)
        else push(Screen.Player(title, live = true))
    }

    fun addPlaylist() { resetForm(); push(Screen.Setup()) }

    /** An import left running in the background (an edit) keeps its progress. */
    private fun resetForm() { if (!form.value.busy) form.value = FormState() }

    fun editPlaylist(id: Long) { resetForm(); push(Screen.Setup(id)) }

    suspend fun provider(id: Long): ProviderEntity? = c.db.providerDao().get(id)

    fun open(item: VodItem) = push(Screen.Detail(item))

    /** Gamestation: an XMB Settings item opens Settings on that group. */
    fun openSettings(group: org.imdtv.iptvtv.ui.settings.SettingsGroup) = push(Screen.Settings(group))

    fun playFullScreen(title: String, live: Boolean) = push(Screen.Player(title, live))

    /** #71: the next episode took over the full-screen player. */
    fun retitlePlayer(title: String) { (stack.value.last() as? Screen.Player)?.let { stack.value = stack.value.dropLast(1) + it.copy(title = title) } }

    fun openMatch(g: org.imdtv.iptvtv.data.sports.Game) = push(Screen.SportsMatch(g))
    /** #144: channel search over the match page, so Back returns to it. */
    fun openSearch() = push(Screen.Search)

    /** A finished (or stopped) recording, from where it was left. */
    fun playRecording(r: org.imdtv.iptvtv.recording.RecordingEntity) {
        val location = r.location ?: return
        if (r.serverId != null) { // made by the Dispatcharr server: played from it, with the playlist's API key
            viewModelScope.launch {
                val (url, headers) = c.serverRecordings.playback(r) ?: return@launch
                player.playRecording(url, r.positionMs, headers)
                push(Screen.Player(r.title, live = false, recordingId = r.id))
            }
            return
        }
        player.playRecording(location, r.positionMs)
        push(Screen.Player(r.title, live = false, recordingId = r.id))
    }

    /** #65 Multi-Watch's channels, kept until the app closes so more can be added from the player menu or SportsHub. */
    val multi = MutableStateFlow<List<org.imdtv.iptvtv.data.db.ChannelEntity>>(emptyList())

    /** #138 Multi-Watch tiles' players by channel: they outlive the screen while a channel is picked to add, so the others don't reconnect. */
    private val tiles = HashMap<Long, org.imdtv.iptvtv.player.PlayerManager>()
    fun tilePlayer(id: Long, make: () -> org.imdtv.iptvtv.player.PlayerManager) = tiles.getOrPut(id, make)
    /** Releases the tile players of channels not in [keep]. */
    fun dropTiles(keep: Set<Long> = emptySet()) { tiles.keys.filter { it !in keep }.forEach { tiles.remove(it)?.release() } }
    override fun onCleared() = dropTiles()

    /** Adds [ch] (a fifth replaces the last) and opens Multi-Watch; the main player lets go of its stream until it closes. */
    fun addToMulti(ch: org.imdtv.iptvtv.data.db.ChannelEntity) {
        multi.value = withMulti(multi.value, ch)
        dropTiles(multi.value.mapTo(HashSet()) { it.id })
        if (stack.value.last() != Screen.MultiWatch) { player.toBackground(); push(Screen.MultiWatch) }
    }

    fun removeFromMulti(ch: org.imdtv.iptvtv.data.db.ChannelEntity) {
        multi.value = multi.value.filter { it.id != ch.id }
        dropTiles(multi.value.mapTo(HashSet()) { it.id })
        if (multi.value.isEmpty() && stack.value.last() == Screen.MultiWatch) back()
    }

    /** Multiview's picker: these channels, in this order (fewer than one leaves). */
    fun setMulti(list: List<org.imdtv.iptvtv.data.db.ChannelEntity>) {
        multi.value = list.distinctBy { it.id }.take(MULTI_MAX)
        if (multi.value.isEmpty() && stack.value.last() == Screen.MultiWatch) back()
    }

    /** #81: [ch] takes the main picture. */
    fun makeMultiMain(ch: org.imdtv.iptvtv.data.db.ChannelEntity) { multi.value = listOf(ch) + multi.value.filter { it.id != ch.id } }

    fun setMultiPip(on: Boolean) { viewModelScope.launch { c.settings.update { it.copy(multiPip = on) } } }

    /** #65 "Add channel" on a tile: the guide opens, and the next channel picked for full screen joins Multi-Watch instead. */
    var pickingMulti = false
        private set

    fun pickForMulti() {
        if (stack.value.last() != Screen.MultiWatch) return
        player.forgetResume()
        pickingMulti = true
        selectTab(Tab.LIVE)
    }

    /** The guide's full-screen pick while [pickingMulti]: true when it was taken for Multi-Watch. */
    fun takeMultiPick(ch: org.imdtv.iptvtv.data.db.ChannelEntity): Boolean {
        if (!pickingMulti) return false
        pickingMulti = false
        addToMulti(ch)
        return true
    }

    /** Back in the guide while picking: back to Multi-Watch without adding. */
    fun cancelMultiPick(): Boolean {
        if (!pickingMulti) return false
        pickingMulti = false
        if (multi.value.isEmpty()) return false
        player.toBackground(); push(Screen.MultiWatch)
        return true
    }

    /** Leaves Multi-Watch without playing the stream it paused (a tile's channel goes full screen next). */
    fun leaveMulti() {
        if (stack.value.last() != Screen.MultiWatch) return
        player.forgetResume()
        dropTiles()
        stack.value = leftMulti(stack.value)
    }

    /** Returns false at a root screen, so the activity can finish. */
    fun back(): Boolean {
        val top = stack.value.last()
        if (stack.value.size == 1) return false
        // Live full screen returns to the guide with the same stream still in the preview.
        if (top is Screen.Player && top.recordingId != null) {
            val p = player.player
            val at = p.currentPosition.takeIf { p.duration <= 0 || it < p.duration - 30_000 } ?: 0 // watched to the end: start over next time
            viewModelScope.launch { c.recordings.setPosition(top.recordingId, at) }
        }
        // #140: catch-up opened from the guide carries on in the preview until something else is picked.
        val keepCatchUp = top is Screen.Player && !top.live && top.recordingId == null && stack.value.getOrNull(stack.value.size - 2) == Screen.Live
        if (top is Screen.Player && !top.live && !keepCatchUp) player.stop()
        stack.value = stack.value.dropLast(1)
        if (top == Screen.MultiWatch) { dropTiles(); player.toForeground() } // the stream it paused
        // A channel played from search: there is no preview to return to.
        if (top is Screen.Player && stack.value.last() == Screen.Search) player.stop()
        // Catch-up opened from live full screen: back to the live stream.
        if (top is Screen.Player && !top.live && (stack.value.last() as? Screen.Player)?.live == true) resumeLive()
        // Back from Settings on the first-run form: a restore there has added playlists, so go on to the guide (#37).
        if (top is Screen.Settings && stack.value == listOf(Screen.Setup())) viewModelScope.launch {
            if (c.providerRepository.activeProviderId.first() != null && stack.value == listOf(Screen.Setup())) done()
        }
        return true
    }

    /** Set by the activity: plays the live channel again (see [back]). */
    var resumeLive: () -> Unit = {}

    /** A blank [name] keeps the automatic one: the URL's host. */
    fun save(type: ProviderType, url: String, username: String, password: String, epgUrls: String, userAgent: String, editing: ProviderEntity? = null, name: String = "",
             /** Dispatcharr: [username]/[password] are already the XC login it gave. */ xcReady: Boolean = false,
             /** Dispatcharr: the API key for recording on the server (blank keeps the saved one). */ dvrKey: String = "",
             /** New Matflix TV Xtream playlist: true only after the user explicitly confirmed an alternative HTTPS server. */
             alternativeServerConfirmed: Boolean = false) {
        if (form.value.busy) return
        val isMatflixXtream = type == ProviderType.XTREAM
        val trimmed = if (isMatflixXtream) {
            if (username.trim().isEmpty() || password.isEmpty()) {
                form.value = FormState(error = str(R.string.set_b_enter_user_pass))
                return
            }
            when (val resolved = resolveMatflixXtreamServerUrl(editing, url, alternativeServerConfirmed)) {
                is XtreamServerResolution.Valid -> resolved.url
                XtreamServerResolution.InvalidHttpsUrl -> {
                    form.value = FormState(error = str(R.string.set_b_alt_server_invalid))
                    return
                }
                XtreamServerResolution.ConfirmationRequired -> {
                    form.value = FormState(error = str(R.string.set_b_alt_server_confirm_required))
                    return
                }
            }
        } else {
            url.trim().trimEnd('/')
        }
        val effectiveName = if (isMatflixXtream) MatflixConfig.XTREAM_PLAYLIST_NAME else name.trim()
        val effectiveAgent = if (isMatflixXtream) "" else userAgent
        if (Uri.parse(trimmed).host.isNullOrEmpty()) {
            form.value = FormState(error = str(R.string.set_b_enter_full_url))
            return
        }
        if (type == ProviderType.STALKER && !org.imdtv.iptvtv.data.source.isValidMac(username)) {
            form.value = FormState(error = str(R.string.set_b_enter_mac_pairs))
            return
        }
        // Dispatcharr: signs in with its own login first, keeps the XC login it gives (DispatcharrAuth), then saves as any playlist.
        // Editing with the password left blank and the same username keeps the saved one.
        if (type == ProviderType.DISPATCHARR && !xcReady) {
            val keep = editing != null && password.isEmpty() && (username.trim().isEmpty() || username.trim() == editing.username)
            if (keep) return save(type, trimmed, editing!!.username.orEmpty(), editing.password.orEmpty(), epgUrls, effectiveAgent, editing, effectiveName, xcReady = true, dvrKey = dvrKey)
            // Signed in with an API key: it is kept for recording on the server too (unless another was typed for that).
            val key = dvrKey.trim().ifEmpty { password.trim().takeIf { org.imdtv.iptvtv.data.source.DispatcharrAuth.looksLikeApiKey(it) }.orEmpty() }
            form.value = FormState(busy = true, notice = str(R.string.set_b_dp_signing_in))
            viewModelScope.launch {
                try {
                    val address = c.dispatcharr.base(trimmed) ?: trimmed
                    val xc = c.dispatcharr.xcLogin(address, username, password)
                    save(type, address, xc.username, xc.password, epgUrls, effectiveAgent, editing, effectiveName, xcReady = true, dvrKey = key)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    android.util.Log.w("AppViewModel", "Dispatcharr sign-in failed: $e")
                    form.value = FormState(error = loadError(e) + if (editing != null) str(R.string.set_b_not_saved) else "")
                }
            }
            return
        }
        val login = username.trim().ifEmpty { null }?.let { if (type == ProviderType.STALKER) it.uppercase() else it }
        val pass = password.ifEmpty { null }
        val agent = effectiveAgent.trim().ifEmpty { null }
        if (editing != null) {
            saveEdit(editing, editing.copy(name = effectiveName.ifEmpty { Uri.parse(trimmed).host ?: editing.name }, url = trimmed, username = login, password = pass, userAgent = agent,
                dvrKey = dvrKey.trim().ifEmpty { editing.dvrKey }))
            return
        }
        val entity = ProviderEntity(
            name = effectiveName.ifEmpty { Uri.parse(trimmed).host!! }, type = type, url = trimmed,
            username = login, password = pass,
            userAgent = agent, streamFormat = StreamFormat.TS, dvrKey = dvrKey.trim().takeIf { type == ProviderType.DISPATCHARR }.orEmpty(),
            epgOverrideUrls = epgUrls.split('\n', ',', ' ').map { it.trim() }.filter { it.isNotEmpty() },
            lastSync = null,
        )
        startImport(FormState(busy = true, load = LoadState.of(), name = entity.name, m3u = type == ProviderType.M3U, matflix = isMatflixXtream || MatflixConfig.isMatflixServer(trimmed))) { show ->
            var id: Long? = null
            try {
                id = withContext(NonCancellable) { c.providerRepository.add(entity) } // cancelled inside, it would be added with no id to undo
                val r = c.providerRepository.syncNow(id, onStage = { s -> show { it.copy(load = it.load?.after(s, System.currentTimeMillis())) } })
                val countries = c.db.categoryDao().countryCounts(id)
                currentCoroutineContext().ensureActive() // cancelled at the very end: removed, not half kept
                c.providerRepository.setActive(id)
                hasProvider = true
                EpgRefreshWorker.runNow(getApplication())
                val stremioEligible = shouldOfferOnboardingStremio(FormJob.ADD, isInitialSetup(), hasLinkedStremioAccount(c.db.providerDao().all()))
                show { it.copy(busy = false, load = null, result = r, countries = countries, providerId = id, stremioEligible = stremioEligible) }
                if (countries.size < 2) chooseCountries(null)
            } catch (e: Exception) {
                // Cancelled or failed: don't leave a half-added provider behind; the user will retry with corrected details.
                withContext(NonCancellable) { id?.let { c.providerRepository.remove(it) } }
                currentCoroutineContext().ensureActive() // cancelled: nothing to say (a timeout inside the import is an error, though)
                val connFailed = isMatflixXtream && isXtreamConnectionFailure(e)
                // Never log credentials or query-bearing URLs.
                android.util.Log.w("AppViewModel", "Add ${type.name} playlist failed (${e::class.simpleName}, connectionFailure=$connFailed)")
                show { FormState(error = loadError(e), connectionFailure = connFailed) }
            }
        }
    }

    /** The form is left for the welcome screen or a connection error prompt is dismissed. */
    fun clearError() { if (form.value.error != null || form.value.connectionFailure) form.value = FormState() }

    private var importJob: Job? = null
    /** Which import the form shows: one cancelled may still report for a moment. */
    @Volatile private var importRun = 0

    private fun startImport(start: FormState, work: suspend (show: ((FormState) -> FormState) -> Unit) -> Unit) {
        val run = ++importRun
        form.value = start
        importJob = viewModelScope.launch { work { change -> form.update { if (run == importRun) change(it) else it } } }
    }

    /** The loading screen's Cancel / Back: an add is undone; an edit goes on in the background. */
    fun leaveImport() {
        if (form.value.job == FormJob.EDIT) { back(); return }
        importRun++
        importJob?.cancel()
        // Already added, looking for well-known channels: only that is skipped.
        form.value = if (form.value.result != null) form.value.copy(busy = false, load = null, stremioOffer = form.value.stremioEligible) else FormState(job = form.value.job)
    }

    /** The new playlist's countries to show (null = as they are), [matchTv] = also the "Match TV language" setting, for categories added later; then its well-known channels. Only changed ones are written, so a category hidden by a rule stays hidden. */
    fun chooseCountries(shown: Set<String?>?, matchTv: Boolean = false) {
        val s = form.value
        val id = s.providerId ?: return
        val changed = s.countries.orEmpty().filter { shown != null && it.hidden == it.country in shown }
        startImport(s.copy(countries = null, busy = true, load = LoadState.popular(System.currentTimeMillis()))) { show ->
            withContext(NonCancellable) {
                if (matchTv) c.settings.update { it.copy(matchTvLanguage = true) }
                for (hide in listOf(true, false)) {
                    val cs = changed.filter { it.hidden != hide }.map { it.country }
                    cs.filterNotNull().takeIf { it.isNotEmpty() }?.let { c.db.categoryDao().setHiddenForCountries(id, it, hide) }
                    if (null in cs) c.db.categoryDao().setHiddenForNoCountry(id, hide)
                }
            }
            val popular = if (s.result?.channels == 0) emptyList() else popularIn(id)
            val eligible = shouldOfferOnboardingStremio(s.job, isInitialSetup(), hasLinkedStremioAccount(c.db.providerDao().all()))
            show {
                it.copy(
                    busy = false,
                    load = null,
                    popular = popular.ifEmpty { null },
                    stremioEligible = eligible,
                    stremioOffer = popular.isEmpty() && eligible,
                )
            }
        }
    }

    /** First run only (cancelling removes every playlist): restores [b] with the loading screen. */
    /** [addons]: the backup's add-on list, unlocked with its passphrase (null: left out). */
    fun restoreBackup(b: org.imdtv.iptvtv.data.backup.Backup, logins: Map<Int, Pair<String, String>>, message: (Exception) -> String,
                      addons: List<org.imdtv.iptvtv.data.addons.InstalledAddon>? = null, secrets: org.imdtv.iptvtv.data.backup.BSecrets? = null) = firstRunImport(FormJob.RESTORE) { onPlaylist, onStage ->
        val r = c.backup.restore(b, logins, { false }, message, onPlaylist, onStage, after = { c.epgMatcher.rematch(it) })
        b.addons?.let { c.backup.applyAddons(it, addons, mirror = false) }
        secrets?.let { c.backup.applySecrets(it) }
        EpgRefreshWorker.runNow(getApplication())
        val failed = r.failed.takeIf { it.isNotEmpty() }?.let { str(R.string.set_b_not_copied, it.joinToString()) }
        listOfNotNull(failed, str(R.string.pl_media_servers)).joinToString("\n") to failed
    }

    /** First run only: this box was just paired; copies its master with the loading screen. */
    fun followMaster() = firstRunImport(FormJob.FOLLOW) { onPlaylist, onStage ->
        c.sync.pull(force = true, onPlaylist, onStage)
        c.sync.problem.value.let { it to it }
    }

    /** [work] gives the summary's notice and, for when nothing was added, the error. */
    private fun firstRunImport(job: FormJob, work: suspend (onPlaylist: (org.imdtv.iptvtv.data.backup.BPlaylist) -> Unit, onStage: (org.imdtv.iptvtv.data.repo.SyncStage) -> Unit) -> Pair<String?, String?>) =
        startImport(FormState(busy = true, load = LoadState.of(), job = job)) { show ->
            val counts = java.util.concurrent.ConcurrentHashMap<org.imdtv.iptvtv.data.model.Kind, Int>()
            suspend fun undo() = withContext(NonCancellable) {
                c.db.providerDao().ids().forEach { c.providerRepository.remove(it) }
                if (job == FormJob.FOLLOW) c.sync.setRole(org.imdtv.iptvtv.data.sync.SyncRole.OFF)
            }
            try {
                val (notice, error) = work({ p -> show { it.copy(name = p.name, m3u = p.type == ProviderType.M3U.name, matflix = p.type == ProviderType.XTREAM.name && (MatflixConfig.isMatflixServer(p.url) || p.name == MatflixConfig.XTREAM_PLAYLIST_NAME), load = LoadState.of()) } }, { s ->
                    if (s is org.imdtv.iptvtv.data.repo.SyncStage.Loaded) counts.merge(s.kind, s.items ?: 0, Int::plus)
                    show { it.copy(load = it.load?.after(s, System.currentTimeMillis())) }
                })
                currentCoroutineContext().ensureActive()
                if (counts.isEmpty()) { // no playlist loaded (a wrong login): back to the page, with nothing half added
                    undo()
                    show { FormState(error = error ?: str(R.string.pl_nothing_added), job = job) }
                } else {
                    hasProvider = true
                    fun n(k: org.imdtv.iptvtv.data.model.Kind) = counts[k] ?: 0
                    show { it.copy(busy = false, load = null, notice = notice, result = org.imdtv.iptvtv.data.repo.SyncResult(0, n(org.imdtv.iptvtv.data.model.Kind.LIVE),
                        n(org.imdtv.iptvtv.data.model.Kind.MOVIE), n(org.imdtv.iptvtv.data.model.Kind.SERIES), 0, 0)) }
                }
            } catch (e: Exception) {
                undo()
                currentCoroutineContext().ensureActive()
                android.util.Log.w("AppViewModel", "First run $job failed", e)
                show { FormState(error = loadError(e), job = job) }
            }
        }

    /** Well-known channels of a new playlist; a failure only means nothing to pick from. */
    private suspend fun popularIn(providerId: Long) = try {
        withContext(Dispatchers.Default) {
            val table = org.imdtv.iptvtv.data.catalogue.parsePopular(getApplication<Application>().assets.open("popular_channels.txt").bufferedReader().use { it.readText() })
            org.imdtv.iptvtv.data.catalogue.findPopular(c.db.channelDao().popularRows(providerId), table, org.imdtv.iptvtv.data.catalogue.tvCountry())
        }
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        android.util.Log.w("AppViewModel", "Popular channels failed", e); emptyList()
    }

    private var pendingFavouritesJob: Job? = null
    private var finishingSetup = false

    /** The favourites picked for a new playlist, in the order shown (Favourites lists the newest first). */
    fun pickFavourites(channels: List<Long>) {
        val current = form.value
        val p = current.providerId ?: return
        form.value = current.copy(popular = null, favourites = channels.size, stremioOffer = current.stremioEligible)
        pendingFavouritesJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            c.db.favouriteDao().addAll(channels.mapIndexed { i, id -> org.imdtv.iptvtv.data.db.FavouriteEntity(p, org.imdtv.iptvtv.data.model.Kind.LIVE, id, now - i) })
        }
    }

    private fun isInitialSetup(): Boolean = stack.value.size == 1 && stack.value.single() == Screen.Setup(null)

    /** Skips the optional Stremio step and proceeds to the setup completion summary. */
    fun skipStremioOnboarding() {
        form.update { it.copy(stremioOffer = false, stremioEligible = false) }
    }

    /** Completes onboarding immediately after linking Stremio, preserving the primary IPTV playlist as active. */
    fun completeStremioOnboarding() {
        finishSetup(primaryProviderId = form.value.providerId)
    }

    /** Saves the edit and re-syncs with it; if the playlist no longer loads, the old details are put back. A new name alone needs no sync. */
    private fun saveEdit(old: ProviderEntity, new: ProviderEntity) {
        if (new.name != old.name && new == old.copy(name = new.name)) {
            viewModelScope.launch { c.providerRepository.update(new); if (stack.value.last() is Screen.Setup) back() }
            return
        }
        val guide = settings.value.epgUpdateOnPlaylistChange
        startImport(FormState(busy = true, load = LoadState.of(), job = FormJob.EDIT, name = new.name, m3u = new.type == ProviderType.M3U, matflix = new.type == ProviderType.XTREAM || MatflixConfig.isMatflixServer(new.url), guide = guide)) { show ->
            c.providerRepository.update(new)
            try {
                val r = c.providerRepository.syncNow(new.id, onStage = { s -> show { it.copy(load = it.load?.after(s, System.currentTimeMillis())) } })
                show { it.copy(busy = false, load = null, result = r) }
                // Not waited for (seconds on a big playlist, with every line ticked), and its failure isn't the edit's.
                viewModelScope.launch {
                    try { c.epgMatcher.rematch(new.id) } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("AppViewModel", "Guide match after an edit failed", e) }
                    if (guide) EpgRefreshWorker.runNow(getApplication())
                }
            } catch (e: Exception) {
                withContext(NonCancellable) { c.providerRepository.update(old) }
                android.util.Log.w("AppViewModel", "Edit ${new.type.name} playlist failed", e)
                show { FormState(error = loadError(e) + str(R.string.set_b_not_saved), job = FormJob.EDIT) }
            }
        }
    }

    private fun loadError(e: Exception) = when (e) {
        is XtreamAuthException, is org.imdtv.iptvtv.data.source.DispatcharrException -> str(R.string.set_b_login_failed, e.uiText(getApplication()) ?: "")
        is org.imdtv.iptvtv.data.source.StalkerException -> str(R.string.set_b_portal_login_failed, e.uiText(getApplication()) ?: "")
        else -> str(R.string.set_b_load_failed, e.uiText(getApplication()) ?: e::class.simpleName ?: "")
    }


    /** Deleting the active playlist restarts at Live on the next one, or at first-run setup if none is left. */
    fun deletePlaylist(id: Long) {
        viewModelScope.launch {
            val wasActive = c.providerRepository.activeProviderId.first() == id
            if (wasActive) player.stop()
            c.providerRepository.remove(id)
            c.subscriptions.removeProvider(id)
            if (subscriptionPrompt.value?.providerId == id) {
                subscriptionPrompt.value = null
                subscriptionDialogStatus.value = null
            }
            c.logoPack.remove(id) // its unpacked pack folder
            c.logos.pruneCustom() // hand-picked logos of its channels
            hasProvider = c.providerRepository.activeProviderId.first() != null
            if (wasActive) {
                importRun++
                form.value = FormState() // first-run setup must not show the last add/edit result
                stack.value = startStack(hasProvider, settings.value, lastChannelExists = false, homeAvailable = hasHome(settings.value.theme))
                tab.value = if (stack.value == listOf(Screen.Home)) Tab.HOME else Tab.LIVE
            }
        }
    }

    /**
     * Evaluates locally cached subscription status to determine if a reminder, expiry alert, or renewal
     * confirmation should be shown on [top]. Makes zero network calls and never interrupts fullscreen playback.
     * Also revalidates any currently displayed prompt so obsolete expiry warnings or outdated renewals
     * are dismissed or replaced immediately when newer cached information arrives.
     */
    fun evaluateSubscriptionPrompt(top: Screen) {
        if (!org.imdtv.iptvtv.ui.subscription.isSubscriptionPromptAllowedScreen(top)) return
        viewModelScope.launch {
            val xtream = c.db.providerDao().all().filter { it.type == ProviderType.XTREAM }
            val next = c.subscriptions.nextPrompt(xtream)
            val current = subscriptionPrompt.value
            if (current != next) {
                subscriptionDialogStatus.value = null
                subscriptionPrompt.value = next
            }
        }
    }

    fun dismissSubscriptionPrompt(prompt: org.imdtv.iptvtv.data.subscription.SubscriptionPrompt) {
        if (subscriptionPrompt.value == prompt) {
            subscriptionDialogStatus.value = null
            subscriptionPrompt.value = null
        }
        viewModelScope.launch {
            c.subscriptions.acknowledgePrompt(prompt)
            // After dismissing one prompt, check if another playlist (or a newer renewal) has a pending prompt.
            val top = stack.value.lastOrNull() ?: return@launch
            if (org.imdtv.iptvtv.ui.subscription.isSubscriptionPromptAllowedScreen(top)) {
                val xtream = c.db.providerDao().all().filter { it.type == ProviderType.XTREAM }
                val next = c.subscriptions.nextPrompt(xtream)
                if (subscriptionPrompt.value == null && next != null) {
                    subscriptionPrompt.value = next
                }
            }
        }
    }

    /** Triggered by "Check Subscription" inside the Expired Subscription dialogue: reuses lightweight player_api.php recheck. */
    fun recheckExpiredSubscription(prompt: org.imdtv.iptvtv.data.subscription.SubscriptionPrompt.Expired) {
        subscriptionDialogStatus.value = null
        viewModelScope.launch {
            val provider = c.db.providerDao().get(prompt.providerId) ?: run {
                subscriptionPrompt.value = null
                return@launch
            }
            when (val res = c.subscriptions.recheck(provider)) {
                is org.imdtv.iptvtv.data.subscription.RecheckResult.Success -> {
                    if (res.renewal != null) {
                        subscriptionDialogStatus.value = null
                        subscriptionPrompt.value = org.imdtv.iptvtv.data.subscription.SubscriptionPrompt.Renewed(res.renewal)
                    } else if (res.cached.hasConfirmedActiveAccess(System.currentTimeMillis())) {
                        subscriptionDialogStatus.value = null
                        subscriptionPrompt.value = null
                    } else {
                        subscriptionDialogStatus.value = str(R.string.sub_still_expired)
                    }
                }
                is org.imdtv.iptvtv.data.subscription.RecheckResult.Failure -> {
                    subscriptionDialogStatus.value = res.message
                }
            }
        }
    }

    /** Switches the active playlist and restarts at its Live guide (the Live/VOD/search screens follow the active id). */
    fun usePlaylist(id: Long) {
        viewModelScope.launch {
            player.stop()
            c.providerRepository.setActive(id) // stays in Settings: the playlist page's switch shows it took
        }
    }

    fun done() = finishSetup(primaryProviderId = null)

    private fun finishSetup(primaryProviderId: Long? = null) {
        if (finishingSetup) return
        finishingSetup = true
        val persistJob = pendingFavouritesJob
        val targetProviderId = primaryProviderId ?: form.value.providerId
        val firstSetup = stack.value.size == 1 && stack.value.single() is Screen.Setup
        importRun++
        viewModelScope.launch {
            try {
                // Ensure all setup favourites, preferences, and active playlist state are saved before entering the app.
                persistJob?.join()
                if (targetProviderId != null) {
                    c.providerRepository.setActive(targetProviderId)
                }
                startChannel.value = null
                player.stop()
                form.value = FormState()
                val currentSettings = c.settings.settings.first()
                val (destTab, destStack) = setupCompleteDestination(
                    isFirstSetup = firstSetup,
                    settings = currentSettings,
                    homeAvailable = hasHome(currentSettings.theme),
                )
                tab.value = destTab
                stack.value = destStack
            } finally {
                finishingSetup = false
            }
        }
    }

}

/** Four tiles: more is beyond most TV boxes' video decoders. */
const val MULTI_MAX = 4

/** [ch] added to Multi-Watch's [list] once; a fifth replaces the last. */
internal fun withMulti(list: List<org.imdtv.iptvtv.data.db.ChannelEntity>, ch: org.imdtv.iptvtv.data.db.ChannelEntity) =
    if (list.any { it.id == ch.id }) list else (if (list.size >= MULTI_MAX) list.dropLast(1) else list) + ch

/** Multi-Watch closed for a tile's channel full screen: opened from live full screen, that goes too (Back = the guide, not a stale player). */
internal fun leftMulti(stack: List<Screen>): List<Screen> = stack.dropLast(1).let { s -> if ((s.last() as? Screen.Player)?.live == true && s.size > 1) s.dropLast(1) else s }
