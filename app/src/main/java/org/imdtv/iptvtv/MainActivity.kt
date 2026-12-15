package org.imdtv.iptvtv

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import org.imdtv.iptvtv.ui.rootBack
import org.imdtv.iptvtv.ui.RootBack
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import org.imdtv.iptvtv.ui.setContentAfterLogo
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import org.imdtv.iptvtv.ui.sports.sportsBackground
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.themeOf
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.ui.AppViewModel
import org.imdtv.iptvtv.ui.PlayerScreen
import org.imdtv.iptvtv.ui.ProviderFormScreen
import org.imdtv.iptvtv.ui.Screen
import org.imdtv.iptvtv.ui.Tab
import org.imdtv.iptvtv.ui.TopNav
import org.imdtv.iptvtv.ui.live.LiveGuideScreen
import org.imdtv.iptvtv.ui.live.PlusGuideScreen
import org.imdtv.iptvtv.ui.retro.RetroMenuScreen
import org.imdtv.iptvtv.ui.retro.RetroGuideScreen
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.ui.live.LiveViewModel
import org.imdtv.iptvtv.ui.vod.VodDetailScreen
import org.imdtv.iptvtv.ui.vod.VodHomeScreen
import org.imdtv.iptvtv.ui.vod.VodViewModel
import org.imdtv.iptvtv.ui.settings.SettingsScreen
import org.imdtv.iptvtv.ui.settings.SettingsViewModel
import org.imdtv.iptvtv.work.CatalogueSyncWorker

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(org.imdtv.iptvtv.ui.AppLanguage.wrap(newBase))
        org.imdtv.iptvtv.ui.namesLocale = resources.configuration.locales[0].let { if (it.language == "en") java.util.Locale.UK else it }
    }

    private val app: AppViewModel by viewModels()
    private val live: LiveViewModel by viewModels()
    private val vod: VodViewModel by viewModels()
    private val home: org.imdtv.iptvtv.ui.home.HomeViewModel by viewModels()
    private val settingsVm: SettingsViewModel by viewModels()
    private val searchVm: org.imdtv.iptvtv.ui.search.SearchViewModel by viewModels()
    private val sportsVm: org.imdtv.iptvtv.ui.sports.SportsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        crashScreen = org.imdtv.iptvtv.data.support.CrashReport.showIfPending(this) { recreate() }
        if (crashScreen) return
        // Phones and tablets (#60): Android 15 draws apps under the status bar, which sat over the top of every screen.
        // Full screen like a video app instead; a swipe from the edge shows the bars for a moment.
        // Never fatal: uncertified boxes that report themselves as phones (Ugoos) stopped opening after 0.8.x (Reddit, #69).
        if (!isTv(this)) runCatching { androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } }
        CatalogueSyncWorker.runOnLaunch(this)
        lifecycleScope.launch { (application as IptvApp).container.updater.checkWhatsNew() }
        // Audio decoder (spec §4.4): the player rebuilds when idle, else from the next stream.
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.map { it.audioDecoder }.distinctUntilChanged()
                .collect { app.player.setAudioDecoder(it) }
        }
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.map { it.audioDelayMs to it.bufferSeconds }.distinctUntilChanged()
                .collect { (delay, buffer) -> app.player.audioDelayMs = delay; app.player.setBufferSeconds(buffer) }
        }
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.map { Triple(it.subtitlesOn, it.subtitleLanguage, it.liveSubtitlesOn) }.distinctUntilChanged()
                .collect { (on, language, live) -> app.player.setSubtitles(on, language, live) }
        }
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.map { it.clockFollowsDevice to it.clock24h }.distinctUntilChanged()
                .collect { clockPref = it; applyClock() }
        }
        takeWatch(intent)
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.map { it.timeshiftMinutes }.distinctUntilChanged().collect { app.player.timeshiftMinutes = it }
        }
        // Cold start only: not on coming back, a language change or the crash screen.
        opening = org.imdtv.iptvtv.ui.Opening(play = savedInstanceState == null && !opened)
        opened = true
        // Where to start is known a moment later (settings and playlists are read from storage).
        if (opening.playing) lifecycleScope.launch {
            val start = app.stack.first { it != listOf(org.imdtv.iptvtv.ui.Screen.Loading) }
            if (!org.imdtv.iptvtv.ui.opensWithLogo(start)) opening.skip()
        }
        setContentAfterLogo(opening) {
            val themeId = app.settings.collectAsState().value.theme
            val themeColour = app.settings.collectAsState().value.themeColour
            val themeDark = app.settings.collectAsState().value.themeDark
            val density = androidx.compose.ui.platform.LocalDensity.current
            val conf = androidx.compose.ui.platform.LocalConfiguration.current
            // Every screen is a fixed 10-foot layout in dp: a box's larger system text size (font scale) made text overrun it
            // (guide hero over the timeline, user photo 2026-11-18), so text keeps its designed size.
            // The same goes for density: layouts are designed on a 960x540 dp canvas (1080p at 320 dpi); a box reporting a lower
            // dpi (ugoos SK4, issue #3) drew everything smaller and the guide stopped short of the right edge.
            val fit = minOf(conf.screenWidthDp / 960f, conf.screenHeightDp / 540f) * density.density
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(fit, 1f),
                LocalTheme provides remember(themeId, themeColour, themeDark) { themeOf(themeId, themeColour, themeDark) },
                org.imdtv.iptvtv.ui.LocalShowNumbers provides app.settings.collectAsState().value.showChannelNumbers,
                org.imdtv.iptvtv.ui.LocalRailHoldJump provides app.settings.collectAsState().value.railHoldJump,
                org.imdtv.iptvtv.ui.LocalLogoScale provides app.settings.collectAsState().value.logoSize.scale,
                org.imdtv.iptvtv.ui.LocalTitleScale provides app.settings.collectAsState().value.titleSize.scale,
                org.imdtv.iptvtv.ui.live.LocalCardCorners provides app.settings.collectAsState().value.cardCorners,
                org.imdtv.iptvtv.ui.LocalVodTitleScale provides app.settings.collectAsState().value.vodTitleSize.scale,
                org.imdtv.iptvtv.ui.LocalBrandLogo provides (application as IptvApp).container.brandLogo.image.collectAsState().value) {
            val catchUp = app.settings.collectAsState().value.catchUpOn
            androidx.compose.runtime.SideEffect { org.imdtv.iptvtv.ui.catchUpOn = catchUp }
            MaterialTheme(colorScheme = darkColorScheme()) {
            // Celestial Glass: every TV Text in Inter (the website's font). Inside MaterialTheme, which
            // otherwise sets its own sans-serif text style over anything provided outside it.
            CompositionLocalProvider(androidx.tv.material3.LocalTextStyle provides androidx.tv.material3.LocalTextStyle.current.copy(
                fontFamily = if (org.imdtv.iptvtv.ui.theme.usesInter(themeId)) org.imdtv.iptvtv.ui.theme.Inter else androidx.tv.material3.LocalTextStyle.current.fontFamily)) {
                val stack by app.stack.collectAsState()
                val tab by app.tab.collectAsState()
                val grid by vod.gridCategory.collectAsState()
                val top = stack.last()
                // #78: live full screen stays over the guide until the guide has been laid out (two frames). Building the guide takes
                // ~200 ms on a box, and the picture froze for that long when its surface went in the same frame.
                var lastTop by remember { mutableStateOf(top) }
                var leaving by remember { mutableStateOf<Screen.Player?>(null) }
                if (lastTop != top) { leaving = (lastTop as? Screen.Player)?.takeIf { it.live && top == Screen.Live }; lastTop = top }
                LaunchedEffect(leaving) { if (leaving != null) { androidx.compose.runtime.withFrameNanos { }; androidx.compose.runtime.withFrameNanos { }; leaving = null } }
                val settings by app.settings.collectAsState()
                // Pings run only while shown and the app is in the foreground (collection stops below STARTED).
                val lastPing by remember(settings.showPing) { if (settings.showPing) org.imdtv.iptvtv.data.net.pings() else kotlinx.coroutines.flow.emptyFlow() }
                    .collectAsStateWithLifecycle(null)
                val pingMs = lastPing.takeIf { settings.showPing }
                val startChannel by app.startChannel.collectAsState()
                LaunchedEffect(startChannel) { startChannel?.let { live.startOn(it); app.startChannel.value = null } }
                val menuFocus = remember { FocusRequester() }
                var menuFocused by remember { mutableStateOf(false) }
                var exitHint by remember { mutableStateOf(false) }
                LaunchedEffect(exitHint, menuFocused) {
                    if (!menuFocused) exitHint = false
                    if (exitHint) { delay(3_000); exitHint = false }
                }
                // The live guide with a channel playing (Retro: only inside its guide): where Back, hold Back and the timeout apply.
                val previewingId by live.previewingId.collectAsState()
                val inGuide = top == Screen.Live && tab == Tab.LIVE && previewingId != null &&
                    (settings.theme != ThemeId.CELESTIAL_RETRO || live.retroGuideOpen)
                val guideToFull = {
                    live.previewing?.let { playing ->
                        live.focused.value = playing; live.watched(playing)
                        app.playFullScreen(playing.displayName(live.strip.value), live = true)
                    }
                    Unit
                }
                val guideToMenu = { if (settings.theme == ThemeId.CELESTIAL_RETRO) live.retroGuideOpen = false else runCatching { menuFocus.requestFocus() }; Unit }
                // Uptime of the last key press, for the guide timeout; plain, so a key press doesn't recompose this screen.
                val lastKey = remember { longArrayOf(0) }
                // Hold Back: 1 = pressed, 2 = held (the other action done; its release must not also be a Back).
                val backHold = remember { IntArray(1) }
                LaunchedEffect(inGuide, settings.guideTimeoutMin) {
                    if (!inGuide || settings.guideTimeoutMin == 0) return@LaunchedEffect
                    val timeout = settings.guideTimeoutMin * 60_000L
                    lastKey[0] = android.os.SystemClock.uptimeMillis()
                    while (true) {
                        val wait = lastKey[0] + timeout - android.os.SystemClock.uptimeMillis()
                        if (wait <= 0) { guideToFull(); break }
                        delay(wait)
                    }
                }
                BackHandler {
                    when {
                        top == Screen.Live && app.cancelMultiPick() -> Unit
                        // Back in the live guide opens the playing channel (menu focused keeps the usual Back).
                        inGuide && settings.backToFullScreen && !menuFocused -> guideToFull()
                        top == Screen.Vod && grid != null -> vod.gridCategory.value = null
                        top == Screen.Live && live.retroGuideOpen && settings.theme == ThemeId.CELESTIAL_RETRO -> live.retroGuideOpen = false
                        app.back() -> Unit
                        else -> when (rootBack(top, menuFocused, exitHint, settings.confirmExit)) {
                            RootBack.FOCUS_MENU -> runCatching { menuFocus.requestFocus() }
                            RootBack.SHOW_HINT -> exitHint = true
                            RootBack.EXIT -> finish()
                        }
                    }
                }
                // Home opened from the top menu keeps focus on the menu (each screen has its own menu, so it's handed back).
                val openedFromMenu = remember { booleanArrayOf(false) }
                val openTab = { t: Tab, browsing: Boolean ->
                    openedFromMenu[0] = menuFocused && t == Tab.HOME
                    // The tab already showing: no side effects (the Movies/Series grid isn't reset either).
                    if (!org.imdtv.iptvtv.ui.tabShowing(t, app.tab.value, app.stack.value)) {
                        if (t == Tab.MOVIES) vod.setKind(Kind.MOVIE)
                        if (t == Tab.SERIES) vod.setKind(Kind.SERIES)
                        app.selectTab(t, browsing)
                    }
                }
                val selectTab = { t: Tab -> openTab(t, false) }
                // Open tabs while browsing the top menu: the highlighted item's tab shows once the highlight rests
                // (moving on cancels it); focus stays in the menu until Down or OK. Never Search or Settings (by id).
                var highlighted by remember { mutableStateOf<Tab?>(null) }
                var holdMenu by remember { mutableStateOf(false) }
                LaunchedEffect(highlighted, menuFocused, settings.topMenuPreview) {
                    val t = highlighted ?: return@LaunchedEffect
                    if (!menuFocused || !settings.topMenuPreview || t == Tab.SEARCH || t == Tab.SETTINGS) return@LaunchedEffect
                    if (org.imdtv.iptvtv.ui.tabShowing(t, app.tab.value, app.stack.value) || app.stack.value.size > 1) return@LaunchedEffect
                    delay(MENU_PREVIEW_MS)
                    holdMenu = true
                    openTab(t, true)
                }
                // The new tab's screen may take focus as it loads (its first row or poster): back to the menu, a few frames at most.
                LaunchedEffect(holdMenu, menuFocused) {
                    if (!holdMenu || menuFocused) return@LaunchedEffect
                    repeat(30) {
                        androidx.compose.runtime.withFrameNanos { }
                        if (menuFocused || !holdMenu || app.stack.value.size > 1) return@LaunchedEffect
                        runCatching { menuFocus.requestFocus() }
                    }
                }
                // Somewhere else now (full screen, a detail page, Settings): the hold is over.
                LaunchedEffect(stack.size) { if (stack.size > 1) holdMenu = false }
                val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                val okIntoTab = remember { booleanArrayOf(false) }
                // Dim top menu: the unselected items' opacity while focus is elsewhere.
                val idle = if (settings.dimTopMenu) settings.menuDim.alpha else 1f
                val nav = @androidx.compose.runtime.Composable {
                    TopNav(tab, onSelect = selectTab, Modifier.onFocusChanged { menuFocused = it.hasFocus }, menuFocus,
                        showClock = settings.showDateTime,
                        showDate = settings.showDate, pingMs = pingMs,
                        items = org.imdtv.iptvtv.ui.menuItems(settings), idleAlpha = idle, onHighlight = { highlighted = it })
                }
                // The Live TV guide: the time, date and ping go to its top right, not in the menu row.
                val liveNav = @androidx.compose.runtime.Composable {
                    TopNav(tab, onSelect = selectTab, Modifier.onFocusChanged { menuFocused = it.hasFocus }, menuFocus,
                        items = org.imdtv.iptvtv.ui.menuItems(settings), idleAlpha = idle, trailing = false, onHighlight = { highlighted = it })
                }
                val themeId = LocalTheme.current.id
                // A channel from search: its category becomes the guide's, so zapping and Back behave as from the guide.
                val searchChannel = { ch: org.imdtv.iptvtv.data.db.ChannelEntity ->
                    live.startOn(ch); app.playLiveFullScreen(ch.displayName(live.strip.value))
                }
                // One "watch this channel" for everywhere (reminder popup, its notification): looked up in a scope that
                // outlives the popup, then as from search: full screen on top of where the user was; Back returns there.
                val appScope = androidx.compose.runtime.rememberCoroutineScope()
                val tuneTo = { id: Long ->
                    appScope.launch {
                        val ch = (application as IptvApp).container.db.channelDao().get(id)
                        if (ch == null) (application as IptvApp).container.recordings.prompt.value =
                            org.imdtv.iptvtv.recording.Prompt.Notice("This channel is no longer in your playlist", res = org.imdtv.iptvtv.R.string.live_rem_channel_gone)
                        else searchChannel(ch)
                    }
                    Unit
                }
                // A reminder's notification opened the app: on its channel, once the app has its screens.
                val watchId by watchChannel.collectAsState()
                LaunchedEffect(watchId) {
                    val id = watchId ?: return@LaunchedEffect
                    watchChannel.value = null
                    app.stack.first { it.last() != Screen.Loading }
                    tuneTo(id)
                }
                // Series as the first tab (Home and the guide hidden from the menu): its grid shows series, as picking it would.
                LaunchedEffect(tab) { if (tab == Tab.SERIES && vod.kind.value != Kind.SERIES) vod.setKind(Kind.SERIES) }
                // A theme without Home (Retro) picked while on it: the TV guide instead.
                LaunchedEffect(themeId, tab) { if (tab == Tab.HOME && !org.imdtv.iptvtv.ui.hasHome(themeId)) selectTab(Tab.LIVE) }
                // Recording switched off while its tab is open: back to Live.
                LaunchedEffect(settings.recordingOn) { if (!settings.recordingOn && tab == Tab.RECORDINGS) selectTab(Tab.LIVE) }
                LaunchedEffect(settings.sportsTab) { if (!settings.sportsTab && tab == Tab.SPORTS) selectTab(Tab.LIVE) }
                val retroMenu = @androidx.compose.runtime.Composable { t: Tab ->
                    RetroMenuScreen(t, live, vod, selectTab,
                        recordings = if (settings.recordingOn) { { org.imdtv.iptvtv.recording.RecordingsScreen(null, app::playRecording, textColor = LocalTheme.current.colors.panel) } } else null,
                        onLiveCategory = { e -> live.select(e); live.retroGuideOpen = true },
                        onVodCategory = { c -> vod.gridCategory.value = c },
                        menuFocus = menuFocus, onMenuFocused = { menuFocused = it },
                        search = { org.imdtv.iptvtv.ui.search.SearchScreen(searchVm, {}, searchChannel, app::open, live = live, lists = true, textColor = LocalTheme.current.colors.panel) })
                }
                Box(Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { e ->
                    lastKey[0] = android.os.SystemClock.uptimeMillis()
                    // OK's release after it moved focus down (below): the card now focused mustn't take it as a click.
                    if (okIntoTab[0] && e.key in MENU_OK && e.type == KeyEventType.KeyUp) { okIntoTab[0] = false; return@onPreviewKeyEvent true }
                    // Into the tab from the menu: Down goes on as usual, OK on the tab showing moves down into it too.
                    if (menuFocused && e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 && settings.topMenuPreview && highlighted == tab && stack.size == 1) {
                        if (e.key == Key.DirectionDown || e.key in MENU_OK) { holdMenu = false; app.enteredTab() }
                        if (e.key in MENU_OK && tab != Tab.SETTINGS) {
                            runCatching { focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }
                            okIntoTab[0] = true
                            return@onPreviewKeyEvent true
                        }
                    }
                    if (e.key != Key.Back) return@onPreviewKeyEvent false
                    when {
                        e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 -> { backHold[0] = 1; false }
                        e.type == KeyEventType.KeyDown -> {
                            if (backHold[0] == 1 && settings.holdBackOther && inGuide && !menuFocused) {
                                backHold[0] = 2
                                if (settings.backToFullScreen) guideToMenu() else guideToFull()
                            }
                            backHold[0] == 2
                        }
                        else -> (backHold[0] == 2).also { backHold[0] = 0 }
                    }
                }) {
                    // A catch-up programme picked in a guide menu opens with the movie controls (pause, seek).
                    androidx.compose.runtime.LaunchedEffect(live) { live.openCatchUp.collect { app.playFullScreen(it, live = false) } }
                    androidx.compose.runtime.LaunchedEffect(vod) {
                        app.player.ended.collect { url ->
                            if ((app.stack.value.last() as? Screen.Player)?.live != false) return@collect
                            vod.playNext(url)?.let { (item, ep) -> app.retitlePlayer(getString(org.imdtv.iptvtv.R.string.vod_episode_title, item.name, ep.season, ep.number)) }
                        }
                    }
                    androidx.compose.runtime.LaunchedEffect(live) { live.multiWatch.collect(app::addToMulti) }
                    app.resumeLive = { live.focused.value?.let(live::preview) }
                    val full: (org.imdtv.iptvtv.data.db.ChannelEntity) -> Unit = { ch ->
                        if (!app.takeMultiPick(ch)) {
                        live.preview(ch)
                        live.watched(ch)
                        app.playFullScreen(ch.displayName(live.strip.value), live = true)
                        }
                    }
                    // #65: a tile's channel full screen, as from search: Back lands on it in its own category. The paused stream isn't played again.
                    val MultiWatchHost = @androidx.compose.runtime.Composable {
                        val multi by app.multi.collectAsState()
                        // OK (or Back) on a tile: that channel full screen, the other streams stopped; Back from there is the guide, not Multiview.
                        org.imdtv.iptvtv.ui.MultiviewScreen(multi, live, onSet = app::setMulti, onFull = { ch -> app.leaveMulti(); searchChannel(ch) },
                            onRemove = app::removeFromMulti, onMain = app::makeMultiMain)
                    }
                    CompositionLocalProvider(org.imdtv.iptvtv.ui.live.LocalHoldPreview provides (leaving != null)) { when (top) {
                        Screen.Loading -> Unit
                        is Screen.Setup -> Box(Modifier.sportsBackground()) { ProviderFormScreen(app, settingsVm, top.editId) }
                        is Screen.Settings -> SettingsScreen(settingsVm, onAddPlaylist = app::addPlaylist, onEditPlaylist = app::editPlaylist,
                            onDeletePlaylist = app::deletePlaylist, onUsePlaylist = { live.resetForPlaylistSwitch(); app.usePlaylist(it) }, initialGroup = top.group)
                        Screen.Live, Screen.Vod -> if (top == Screen.Live) when (themeId) {
                            ThemeId.CELESTIAL_PLUS -> PlusGuideScreen(live, nav, full, pingMs)
                            ThemeId.CELESTIAL_RETRO -> if (live.retroGuideOpen) RetroGuideScreen(live, full) else retroMenu(Tab.LIVE)
                            else -> LiveGuideScreen(live, liveNav, full, pingMs, menuFocus)
                        }
                        else when {
                            themeId == ThemeId.CELESTIAL_RETRO && grid == null -> retroMenu(tab)
                            // Home's and the guide's top bar (logo, menu, the time outside it): the menu without its own clock.
                            else -> VodHomeScreen(vod, liveNav, settings, pingMs, onOpen = app::open, twoRows = settings.vodTwoRows, onUsePlaylist = { live.usePlaylistAt(it.providerId, null) })
                        }
                        Screen.Search -> when {
                            themeId == ThemeId.CELESTIAL_RETRO -> retroMenu(Tab.SEARCH)
                            // The shared top bar (Home's): the page already has its margins.
                            else -> org.imdtv.iptvtv.ui.search.SearchScreen(searchVm, { org.imdtv.iptvtv.ui.live.AppTopBar(settings, liveNav, pingMs, padded = false) }, searchChannel, app::open, live = live)
                        }
                        Screen.Home -> org.imdtv.iptvtv.ui.home.HomeScreen(home, vod, live, liveNav, pingMs, onOpen = app::open,
                            onPlay = { url, item, episode, startMs, title -> vod.play(url, item, episode, startMs, title) { app.playFullScreen(title, live = false) } },
                            // Tuned from Home: the channel plays full screen; the playlist in use and the guide's data stay as they are.
                            onChannel = searchChannel, onRecording = app::playRecording, onResumeFullScreen = guideToFull,
                            openedFromMenu = { openedFromMenu[0].also { openedFromMenu[0] = false } }, focusMenu = { runCatching { menuFocus.requestFocus() } })
                        Screen.Recordings -> when {
                            themeId == ThemeId.CELESTIAL_RETRO -> retroMenu(Tab.RECORDINGS)
                            else -> org.imdtv.iptvtv.recording.RecordingsScreen({ org.imdtv.iptvtv.ui.live.AppTopBar(settings, liveNav, pingMs) }, app::playRecording)
                        }
                        // SportsHub (#26): one Glass layout for every theme for now; full size where the theme has no top nav.
                        Screen.Sports -> org.imdtv.iptvtv.ui.sports.SportsScreen(sportsVm, live, { org.imdtv.iptvtv.ui.live.AppTopBar(settings, liveNav, pingMs) }, { ch -> sportsVm.returning = true; full(ch) }, { g -> sportsVm.returning = true; app.openMatch(g) })
                        is Screen.SportsMatch -> org.imdtv.iptvtv.ui.sports.MatchScreen(sportsVm, live, top.game, full)
                        is Screen.Detail -> VodDetailScreen(vod, top.item, onPlay = { url, title, episode, startMs ->
                            // Network shares (smb://) need the app's own player; another app plays a title when chosen (Playback › External player).
                            if (settings.externalPlayer && !url.startsWith("smb://")) vod.play(url, top.item, episode, startMs, title, external = title)
                            // Full screen once it starts: a Stremio title first shows its stream list here.
                            else vod.play(url, top.item, episode, startMs, title) { app.playFullScreen(title, live = false) }
                        }, onOpen = app::open)
                        Screen.MultiWatch -> MultiWatchHost()
                        is Screen.Player -> Unit // drawn over the screens, below
                    } }
                    // keyed: live → catch-up (Restart) swaps one Player for another here, and PlayerScreen's live-only state calls must not be reused
                    (top as? Screen.Player ?: leaving)?.let { p -> androidx.compose.runtime.key(p) { PlayerScreen(app.player, p.title, live.takeIf { p.live }, onGuide = {
                                // Full screen › Guide: the TV guide on this channel's row, the stream still playing in its window.
                                // A movie or recording is stopped (its place saved) as Back would.
                                if (!p.live) app.back() else live.focused.value?.let(live::showInGuide)
                                if (app.stack.value.size > 1 && app.stack.value.dropLast(1).last() == Screen.Live && p.live) app.back()
                                else if (app.stack.value.last() != Screen.Live) app.selectTab(Tab.LIVE)
                            }, showClock = settings.playerClock == org.imdtv.iptvtv.data.settings.PlayerClock.ALL ||
                            settings.playerClock == org.imdtv.iptvtv.data.settings.PlayerClock.LIVE && p.live, aspect = settings.videoAspect,
                            intro = vod.intro.collectAsState().value?.takeIf { !p.live && it.first == app.player.playingUrl.collectAsState().value }?.second,
                            next = app.player.playingUrl.collectAsState().value?.takeIf { !p.live }?.let { url ->
                                val auto = vod.autoplayNext.collectAsState().value
                                val after = remember(url) { vod.nextAfter(url) }
                                if (after == null) null else org.imdtv.iptvtv.ui.NextUp(url, auto, onStay = { vod.stayOn(url) }, onPlay = {
                                    vod.playNext(url, pressed = true)?.let { (item, ep) -> app.retitlePlayer(getString(org.imdtv.iptvtv.R.string.vod_episode_title, item.name, ep.season, ep.number)) }
                                })
                            },
                            // Plus and Retro show their categories with the guide already.
                            onCategories = { if (themeId == ThemeId.CELESTIAL_GLASS) live.openRail = true; app.back() },
                            onSettings = { app.openSettings(org.imdtv.iptvtv.ui.settings.SettingsGroup.PLAYLISTS) },
                            onStop = { app.back() }, recordingOn = settings.recordingOn) } }
                    // An add-on title's streams over the other screens (Home's Continue watching asks for them too); a title's own page
                    // draws its list itself, as it always did.
                    if (top !is Screen.Detail) org.imdtv.iptvtv.ui.vod.StreamPicker(vod)
                    // Connection questions and recording notices, over every screen.
                    org.imdtv.iptvtv.recording.PromptHost((application as IptvApp).container.recordings) {
                        if ((app.stack.value.last() as? Screen.Player)?.live == true) app.back()
                    }
                    org.imdtv.iptvtv.ui.live.NumberEntryBox(live)
                    org.imdtv.iptvtv.ui.home.ReminderHost(onWatch = tuneTo)
                    org.imdtv.iptvtv.ui.settings.PairingPrompt((application as IptvApp).container.sync)
                    org.imdtv.iptvtv.ui.ParentalPrompt((application as IptvApp).container.parental, settings)
                    org.imdtv.iptvtv.data.update.UpdatePrompt((application as IptvApp).container.updater, (application as IptvApp).container.background)
                    org.imdtv.iptvtv.data.update.WhatsNewPrompt((application as IptvApp).container.updater)
                    if (exitHint) org.imdtv.iptvtv.ui.InfoBar(
                        buildAnnotatedString {
                            val hint = androidx.compose.ui.res.stringResource(org.imdtv.iptvtv.R.string.live_exit_hint, "\u0000")
                            val at = hint.indexOf('\u0000')
                            append(hint.substring(0, at))
                            withStyle(SpanStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold)) { append("↩") }
                            append(hint.substring(at + 1))
                        },
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp),
                    )
                }
            }
            }
            }
        }
    }

    /** A channel to tune to from a reminder's notification (Reminders.EXTRA_WATCH_CHANNEL). */
    private val watchChannel = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)

    private fun takeWatch(i: android.content.Intent?) {
        val id = i?.getLongExtra(org.imdtv.iptvtv.reminder.Reminders.EXTRA_WATCH_CHANNEL, -1L) ?: -1L
        if (id > 0) { watchChannel.value = id; i?.removeExtra(org.imdtv.iptvtv.reminder.Reminders.EXTRA_WATCH_CHANNEL) }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        takeWatch(intent)
    }

    private var opening = org.imdtv.iptvtv.ui.Opening(play = false)
    /** The key that skipped the opening logo: its release mustn't reach the screen under it. */
    private var skipKey = 0

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        // Not volume or media keys, which are system keys too.
        if (opening.playing && down && (!event.isSystem || event.keyCode == android.view.KeyEvent.KEYCODE_BACK)) {
            skipKey = event.keyCode
            opening.end()
            return true
        }
        if (skipKey != 0 && event.keyCode == skipKey) {
            if (!down) skipKey = 0
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (opening.playing) { if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) opening.end(); return true }
        return super.dispatchTouchEvent(event)
    }

    private companion object { /** This process has opened the app before. */ var opened = false }

    /** The last start crashed (#69): only its report is shown, so nothing else may touch the view models. */
    private var crashScreen = false

    override fun onStop() {
        super.onStop()
        (application as IptvApp).container.inFront = false
        if (crashScreen) return
        // Don't keep streaming (or holding the provider's connection) after the user leaves the app.
        app.player.toBackground()
        (application as IptvApp).container.parental.relock() // "Until the app closes"
    }

    /** Follow the TV (the default) or the app's own 12/24-hour choice. */
    private var clockPref: Pair<Boolean, Boolean>? = null
    private fun applyClock() {
        val (follow, h24) = clockPref ?: return
        org.imdtv.iptvtv.ui.use24Hour = if (follow) android.text.format.DateFormat.is24HourFormat(this) else h24
    }

    override fun onStart() {
        super.onStart()
        (application as IptvApp).container.inFront = true
        if (crashScreen) return
        applyClock() // the TV's 12/24-hour setting may have changed meanwhile
        // TV boxes keep the app alive for days: check on every return to it, at most once an hour.
        // Not in the JVM UI tests (Robolectric): a newer release on GitHub would open its prompt over the screen under test.
        if (android.os.Build.FINGERPRINT != "robolectric") lifecycleScope.launch { (application as IptvApp).container.updater.check() }
        (application as IptvApp).container.sync.onForeground()
        org.imdtv.iptvtv.work.EpgRefreshWorker.runOverdue(this)
    }

    /** Not in onStart: the "Open with" list only pauses the app, and cancelling it must bring the channel back (#77). */
    override fun onResume() {
        super.onResume()
        if (crashScreen) return
        // Multi-Watch's tiles start again by themselves; the main player's stream waits until it closes.
        if (app.stack.value.last() != Screen.MultiWatch) app.player.toForeground()
    }
}

/** Open tabs while browsing: the highlight rests this long before its tab shows. */
private const val MENU_PREVIEW_MS = 350L
private val MENU_OK = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)
internal fun isTv(c: android.content.Context) =
    (c.getSystemService(android.content.Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
