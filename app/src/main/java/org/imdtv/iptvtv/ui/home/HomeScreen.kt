package org.imdtv.iptvtv.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.settings.HomeRow
import org.imdtv.iptvtv.recording.RecordingEntity
import org.imdtv.iptvtv.ui.ContextMenu
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.cardCornerRadius
import org.imdtv.iptvtv.ui.screenStartPadding
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import org.imdtv.iptvtv.ui.ListLogo
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.live.LiveViewModel
import org.imdtv.iptvtv.ui.onLongOk
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.screenBackground
import org.imdtv.iptvtv.ui.vod.VodItem
import org.imdtv.iptvtv.ui.vod.detailKey
import org.imdtv.iptvtv.ui.vod.VodViewModel

/** The playlist's name clean-up, for channel names on Home. */
private val LocalStrip = androidx.compose.runtime.staticCompositionLocalOf { emptyList<String>() }
@Composable private fun ChannelEntity.shownName() = displayName(LocalStrip.current)

/** The guide's programme blue: Home's progress bars (thin, rounded ends, inside the card's corners). */
val guideProgressBlue = Color(0xFF1EA7E8)

/** The hero settles on a card only once the highlight rests this long (fast scrolling changes nothing). */
const val HERO_SETTLE_MS = 275L

/** Where Home's rows start: the hero takes the ~45% above. */
private val ROWS_TOP = 268.dp
private val HERO_TOP = 84.dp
/** Home's cards (and their focus border, progress bar and placeholders) share [cardCornerRadius]. */
private val CardShape = RoundedCornerShape(cardCornerRadius)
/** Landscape cards: about 4½ across the 864dp between the margins, so a row plainly goes on. */
private val CARD_W = 176.dp
private val CARD_H = CARD_W * 9 / 16
private val POSTER_H = 150.dp
private val POSTER_W = POSTER_H * 2 / 3
private val CARD_GAP = 14.dp
/** A row's title line (17sp + 8dp below) and the row's 6dp focus padding above the cards. */
private val ROW_TITLE_SPACE = 42.dp

/**
 * Home (Settings › Home): a hero for the focused card over a large picture, then rows of cards. Each row loads on its
 * own while on screen (HomeViewModel); the hero follows the highlight once it rests ([HERO_SETTLE_MS]).
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    home: HomeViewModel, vod: VodViewModel, live: LiveViewModel, nav: @Composable () -> Unit, pingMs: Int?,
    /** The movie's or series' page. */ onOpen: (VodItem) -> Unit,
    /** Plays [url] of [item] full screen from [startMs] ([episode]: the episode's remoteId, "" for a movie). */
    onPlay: (url: String, item: VodItem, episode: String, startMs: Long, title: String) -> Unit,
    onChannel: (ChannelEntity) -> Unit, onRecording: (RecordingEntity) -> Unit,
    /** The channel playing in the window, full screen again as it is (no restart). */ onResumeFullScreen: () -> Unit = {},
    /** Opens the Live TV guide (same navigation path as selecting Live in the top menu). */ onOpenGuide: () -> Unit = {},
    /** Home was opened from the top menu (read once per opening): focus goes back to the menu, not to a card. */
    openedFromMenu: () -> Boolean = { false }, focusMenu: () -> Unit = {},
) {
    val settings by live.settings.collectAsState()
    val specs by home.rows.collectAsState()
    val colors = LocalTheme.current.colors
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState(home.columnPos.first, home.columnPos.second)
    // Each row's scroll position, kept in the view model so it survives full screen and back.
    val rowStates = remember { HashMap<String, LazyListState>() }
    fun rowState(key: String) = rowStates.getOrPut(key) { home.rowPos[key].let { LazyListState(it?.first ?: 0, it?.second ?: 0) } }
    // Each row's last focused card: Up/Down back into a row comes to it (kept in the view model across full screen and back).
    val rowMemory = remember { androidx.compose.runtime.mutableStateMapOf<String, String>().apply { putAll(home.rowFocus) } }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            home.columnPos = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
            rowStates.forEach { (k, s) -> home.rowPos[k] = s.firstVisibleItemIndex to s.firstVisibleItemScrollOffset }
            home.rowFocus.clear(); home.rowFocus.putAll(rowMemory)
        }
    }

    // The hero: the card focused, once the highlight rests; before that, the card focus goes to (below).
    var focusedCard by remember { mutableStateOf<HomeCard?>(null) }
    var heroCard by remember { mutableStateOf<HomeCard?>(null) }
    var initialFocusKey by remember { mutableStateOf<String?>(null) }
    var userBrowsed by remember { mutableStateOf(false) }
    LaunchedEffect(focusedCard) { val f = focusedCard ?: return@LaunchedEffect; delay(HERO_SETTLE_MS); heroCard = f }
    val playingId by live.previewingId.collectAsState()
    val playingCh = remember(playingId) { live.previewing }
    val playingProgramme by live.previewingProgramme.collectAsState()
    val playingHeroCard = remember(playingCh, playingProgramme) { playingCh?.let { ChannelCard("playing:${it.id}", it, playingProgramme) } }
    val lead by home.lead.collectAsState()
    val leadCard = (lead as? HomeLead.Card)?.card
    // Where focus goes into the rows (opening Home, Down from the top menu, Back to the top): the card left last if it's
    // still there, else the first card of the first row that has any.
    var entryKey by remember { mutableStateOf(home.lastFocusKey?.takeIf { home.cardByKey(it) != null }) }
    val entry = entryKey ?: leadCard?.key
    val entryFocus = remember { FocusRequester() }
    // The entry card on screen (its requester attached): by key, as one card's leaving may come after the next one's arriving.
    var placedKey by remember { mutableStateOf<String?>(null) }
    val entryPlaced = entry != null && placedKey == entry
    val shownHero = if (playingHeroCard != null && !userBrowsed) playingHeroCard else (heroCard ?: home.cardByKey(entry) ?: leadCard)
    var focusedRow by remember { mutableStateOf(-1) }
    var rowsHaveFocus by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<VodCard?>(null) }
    var recMenu by remember { mutableStateOf<org.imdtv.iptvtv.recording.RecordingEntity?>(null) }
    val leadRow = specs.indexOfFirst { s -> leadCard != null && home.cards(s).value?.any { it.key == leadCard.key } == true }

    // Opening Home puts focus on that card once it's there, unless focus is in the top menu (it stays there; Down comes here).
    val fromMenu = remember { openedFromMenu() }
    LaunchedEffect(Unit) { if (fromMenu) { withFrameNanos { }; focusMenu() } }
    var claimed by remember { mutableStateOf(fromMenu) }
    LaunchedEffect(entry, entryPlaced) {
        if (claimed || entry == null || !entryPlaced) return@LaunchedEffect
        claimed = true
        requestWhenPlaced(entryFocus)
    }

    // Back: first back to the top row's first card (then Back does what it always does: the top menu, the exit prompt).
    BackHandler(enabled = rowsHaveFocus && focusedRow > leadRow) {
        scope.launch {
            home.lastFocusKey = null; entryKey = null
            leadCard?.let { c -> specs.getOrNull(leadRow)?.let { rowMemory[it.key] = c.key } } // the top row's memory: its first card
            list.scrollToItem(0)
            specs.getOrNull(leadRow)?.let { rowState(it.key).scrollToItem(0) }
            requestWhenPlaced(entryFocus)
        }
    }

    val strip by live.strip.collectAsState()
    CompositionLocalProvider(LocalStrip provides strip) {
    Box(
        Modifier.fillMaxSize().screenBackground().onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown && playingCh != null && (e.key == Key.MediaPlay || e.key == Key.MediaPlayPause)) {
                onResumeFullScreen()
                true
            } else false
        },
    ) {
        // Hero picture: right side, one at a time at screen size, fading into the theme colour left and below.
        // A live channel playing (back from full screen, or carried over from the guide / Home preview on start): its video
        // in the picture's place, on the one player (attached here as the guide's preview is). Movies and shows stop on Back, as in Movies.
        // The shared hero window (as the TV guide's): the hero's picture, or the live channel playing on the one player.
        val heroArt = shownHero?.let { heroArt(it, vod) } ?: org.imdtv.iptvtv.ui.HeroArt.brandedPlaceholder()
        org.imdtv.iptvtv.ui.HeroMediaWindow(
            heroArt,
            settings.logoOrder,
            live.player,
            video = playingCh != null,
            modifier = Modifier.align(Alignment.TopEnd),
            showArt = settings.homeHeroImage,
            liveBadge = settings.showLiveIndicator,
        )
        org.imdtv.iptvtv.ui.live.AppTopBar(settings, nav, pingMs)
        // Never taller than the room above the rows (a big logo with a long title mustn't run into the first row's title).
        val heroModifier = Modifier.padding(start = screenStartPadding, top = HERO_TOP).width(500.dp)
        if (shownHero != null) HomeHero(shownHero, vod, live, settings.heroTitleScale, settings.homeLogoScale, heroModifier.heightIn(max = ROWS_TOP - HERO_TOP - 6.dp))
        else if (lead == HomeLead.Empty) Text(stringResource(R.string.home_empty), fontSize = 20.sp, color = Color.White, modifier = heroModifier.padding(top = 40.dp).testTag("homeEmpty"))

        // The focused row sits at the same place under the hero: the card's top under its row's title at the top of the rows' area.
        val density = LocalDensity.current
        val titlePx = with(density) { ROW_TITLE_SPACE.toPx() }
        val rowToTop = remember(titlePx) { object : BringIntoViewSpec { override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset - titlePx } }
        // Rows scroll by themselves (the focused card to the start line, HomeRowView), not by the rows' vertical rule.
        val defaultSpec = LocalBringIntoViewSpec.current
        CompositionLocalProvider(LocalBringIntoViewSpec provides rowToTop) {
            LazyColumn(state = list, contentPadding = PaddingValues(bottom = 200.dp),
                modifier = Modifier.padding(top = ROWS_TOP).fillMaxSize()
                    .onFocusChanged { rowsHaveFocus = it.hasFocus; if (!it.hasFocus) entryKey = home.lastFocusKey }
                    // Down from the top menu comes to the entry card, not to whichever card is nearest the menu item.
                    .focusProperties { enter = { if (entryPlaced) entryFocus else FocusRequester.Default } }.focusGroup()
                    .testTag("homeRows")) {
                itemsIndexed(specs, key = { _, s -> s.key }) { i, spec ->
                    val cards by home.cards(spec).collectAsState()
                    CompositionLocalProvider(LocalBringIntoViewSpec provides defaultSpec) {
                        HomeRowView(spec, cards, rowState(spec.key), settings.logoOrder, entry, entryFocus, { key, on -> if (on) placedKey = key else if (placedKey == key) placedKey = null },
                            rowMemory[spec.key],
                            onFocused = { card ->
                                if (initialFocusKey == null) initialFocusKey = card.key
                                else if (initialFocusKey != card.key) userBrowsed = true
                                focusedCard = card; focusedRow = i; home.lastFocusKey = card.key; rowMemory[spec.key] = card.key
                            },
                            onClick = { card ->
                                when (card) {
                                    is VodCard -> if (!card.continueRow) onOpen(card.item) else if (card.item.kind == Kind.MOVIE) {
                                        card.item.streamUrl?.let { onPlay(it, card.item, "", card.resumeMs, card.item.name) } ?: onOpen(card.item)
                                    } else scope.launch {
                                        val ep = home.episodeFor(card, vod)
                                        if (ep == null) onOpen(card.item)
                                        else onPlay(ep.first.streamUrl, card.item, ep.first.remoteId, ep.second, "${card.item.name} · S${ep.first.season}:E${ep.first.number}")
                                    }
                                    // The channel playing in the window: back to full screen, no restart; another: switches the stream.
                                    is ChannelCard -> if (card.ch.id == playingId) onResumeFullScreen() else onChannel(card.ch)
                                    is ProgrammeCard -> if (card.p.start > System.currentTimeMillis()) home.toggleReminder(card, card.ch.displayName(strip))
                                        else if (card.ch.id == playingId) onResumeFullScreen() else onChannel(card.ch)
                                    // Not recorded yet: OK offers to cancel it.
                                    is RecordingCard -> if (card.r.status == org.imdtv.iptvtv.recording.RecStatus.SCHEDULED) recMenu = card.r else onRecording(card.r)
                                    GuideTileCard -> onOpenGuide()
                                }
                            },
                            onLong = { card -> if (card is VodCard && card.continueRow) menuFor = card })
                    }
                }
            }
        }
    }
    }
    recMenu?.let { r ->
        ContextMenu(r.title, listOf(
            stringResource(R.string.live_fut_cancel_rec) to { home.cancelRecording(r); recMenu = null },
            stringResource(R.string.live_menu_keep_it) to { recMenu = null },
        )) { recMenu = null }
    }
    menuFor?.let { card ->
        ContextMenu(card.item.name, listOf(stringResource(R.string.home_remove_continue) to { home.removeContinue(card); menuFor = null })) { menuFor = null }
    }
}

/** The hero window's art for [card]: a programme's picture (else its channel's logo), a title's backdrop (loaded once the
 *  hero settles) or poster, a recording's channel logo. */
@Composable
private fun heroArt(card: HomeCard, vod: VodViewModel): org.imdtv.iptvtv.ui.HeroArt = when (card) {
    is VodCard -> {
        LaunchedEffect(card.item.id) { vod.loadDetail(card.item) }
        val d = vod.details.collectAsState().value[card.item.detailKey]
        val bpRepo = org.imdtv.iptvtv.ui.vod.LocalBetterPosters.current
        val onBpError: ((String) -> Unit)? = remember(bpRepo) { bpRepo?.let { r -> { url: String -> r.markImageFailed(url) } } }
        val backdrop = d?.backdrop
        val fallbackPoster = org.imdtv.iptvtv.ui.vod.rememberPreferredPoster(card.item, enabled = backdrop == null)
        val image = backdrop ?: fallbackPoster
        org.imdtv.iptvtv.ui.HeroArt(
            key = if (image != null || (backdrop == null && card.item.poster != null)) "${card.key}/$image" else org.imdtv.iptvtv.ui.HeroArt.BRANDED_PLACEHOLDER_KEY,
            image = image,
            channel = null,
            name = null,
            title = null,
            fallbackImage = if (backdrop == null) card.item.poster else null,
            onPrimaryImageError = if (backdrop == null) onBpError else null,
            brandedPlaceholder = true,
        )
    }
    is ChannelCard -> org.imdtv.iptvtv.ui.HeroArt("${card.key}/${card.now?.start}", card.now?.icon, card.ch, card.ch.shownName(), card.now?.title)
    is ProgrammeCard -> org.imdtv.iptvtv.ui.HeroArt(card.key, card.p.icon, card.ch, card.ch.shownName(), card.p.title)
    is RecordingCard -> org.imdtv.iptvtv.ui.HeroArt(card.key, null, null, card.r.channelName, card.r.title) // a logo isn't a picture to crop
    GuideTileCard -> org.imdtv.iptvtv.ui.HeroArt.brandedPlaceholder()
}

/** Logo → title → description (2 lines) → meta line with outlined badges, as the guide's header. */
@Composable
private fun HomeHero(card: HomeCard, vod: VodViewModel, live: LiveViewModel, titleScale: Float, logoScale: Float, modifier: Modifier) {
    val muted = LocalTheme.current.colors.muted
    val now = System.currentTimeMillis()
    val details = vod.details.collectAsState().value
    val (title, desc, meta) = heroText(card, details, now)
    val badges = when (card) {
        is VodCard -> listOfNotNull(details[card.item.detailKey]?.height?.let { h -> if (h >= 2000) "UHD" else if (h >= 700) "HD" else "SD" })
        is ChannelCard, is ProgrammeCard -> listOf("LIVE").takeIf { card is ChannelCard || (card as ProgrammeCard).p.start <= now }.orEmpty()
        is RecordingCard, GuideTileCard -> emptyList()
    }
    val ch = when (card) { is ChannelCard -> card.ch; is ProgrammeCard -> card.ch; else -> null }
    val logos = live.logoSource.collectAsState().value
    // The two largest logo sizes take a description line, so the hero still ends above the rows.
    org.imdtv.iptvtv.ui.HeroText(title, desc, meta, badges, titleScale, if (logoScale >= 1.75f) 1 else 2, modifier, titleTag = "homeHeroTitle",
        // The channel's logo trimmed and left-aligned (as the guide's Logo only), so its left edge is the screen's start line.
        leading = ch?.let { { org.imdtv.iptvtv.ui.HeroChannelLogo(it, logos, logoScale, it.shownName(), Modifier.padding(bottom = org.imdtv.iptvtv.ui.HERO_LOGO_GAP)) } })
}

@Composable
private fun heroText(card: HomeCard, details: Map<Pair<org.imdtv.iptvtv.data.model.Kind, Long>, org.imdtv.iptvtv.ui.vod.VodDetail>, now: Long): Triple<String, String?, String> = when (card) {
    is VodCard -> {
        val d = details[card.item.detailKey]
        Triple(card.item.name, d?.plot, listOfNotNull(cardInfo(card), card.item.year?.toString()?.takeIf { !card.continueRow }, d?.genre).joinToString("  ·  "))
    }
    is ChannelCard -> Triple(card.now?.title ?: card.ch.shownName(), card.now?.desc,
        listOfNotNull(card.ch.shownName(), card.now?.let { stringResource(R.string.home_until, clockTime(it.stop)) }).joinToString("  ·  "))
    is ProgrammeCard -> Triple(card.p.title, card.p.desc, listOfNotNull(card.ch.shownName(),
        if (card.p.start <= now) stringResource(R.string.home_until, clockTime(card.p.stop)) else stringResource(R.string.home_starts, clockTime(card.p.start)),
        stringResource(R.string.home_reminder_set).takeIf { card.reminder }, stringResource(R.string.live_rem_may_have_changed).takeIf { card.mayHaveChanged },
        stringResource(R.string.home_rec_scheduled).takeIf { card.marks and (org.imdtv.iptvtv.ui.live.GuideMark.REC or org.imdtv.iptvtv.ui.live.GuideMark.SERIES) != 0 }).joinToString("  ·  "))
    is RecordingCard -> Triple(card.r.title, card.r.description, listOfNotNull(card.r.channelName,
        stringResource(R.string.home_rec_scheduled).takeIf { card.r.status == org.imdtv.iptvtv.recording.RecStatus.SCHEDULED },
        org.imdtv.iptvtv.ui.dayDate(card.r.actualStart ?: card.r.scheduledStart) + if (card.r.status == org.imdtv.iptvtv.recording.RecStatus.SCHEDULED) " " + clockTime(card.r.programmeStart ?: card.r.scheduledStart) else "",
        hm((card.r.actualEnd ?: card.r.scheduledEnd) - (card.r.actualStart ?: card.r.scheduledStart))).joinToString("  ·  "))
    GuideTileCard -> Triple(stringResource(R.string.home_tv_guide_title), stringResource(R.string.home_tv_guide_desc), stringResource(R.string.home_tv_guide_view_all))
}

/** "1h 15m", "27m". */
fun hm(ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(0)
    return if (m >= 60) "${m / 60}h ${m % 60}m".removeSuffix(" 0m") else "${m}m"
}

/** A card's one line of info: "27m left  S9:E8", "Next episode", "until 9.30pm", "9.30pm". */
@Composable
private fun cardInfo(card: HomeCard): String? = when (card) {
    is VodCard -> when {
        card.nextEpisode -> stringResource(R.string.home_next_episode)
        card.leftMs != null -> listOfNotNull(stringResource(R.string.home_left, hm(card.leftMs)), card.label).joinToString("  ")
        else -> card.item.year?.toString()
    }
    is ChannelCard -> if (card.logoOnly) null else card.now?.let { stringResource(R.string.home_until, clockTime(it.stop)) } ?: card.ch.shownName()
    is ProgrammeCard -> listOfNotNull(
        if (card.p.start <= System.currentTimeMillis()) stringResource(R.string.home_until, clockTime(card.p.stop)) else clockTime(card.p.start),
        card.ch.shownName(), "●".takeIf { card.marks and org.imdtv.iptvtv.ui.live.GuideMark.REC != 0 }, "●●".takeIf { card.marks and org.imdtv.iptvtv.ui.live.GuideMark.SERIES != 0 },
        "🔔".takeIf { card.reminder }).joinToString("  ")
    is RecordingCard -> if (card.r.status == org.imdtv.iptvtv.recording.RecStatus.SCHEDULED)
        listOfNotNull("● " + org.imdtv.iptvtv.ui.dayDate(card.r.scheduledStart), clockTime(card.r.programmeStart ?: card.r.scheduledStart), card.r.channelName).joinToString("  ")
        else listOfNotNull(card.r.channelName, org.imdtv.iptvtv.ui.dayDate(card.r.actualStart ?: card.r.scheduledStart)).joinToString("  ")
    GuideTileCard -> stringResource(R.string.home_tv_guide_view_all)
}

/** A row's title. */
@Composable
private fun rowTitle(spec: RowSpec): String = spec.addon?.title ?: stringResource(spec.row.labelRes)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun HomeRowView(
    spec: RowSpec, cards: List<HomeCard>?, state: LazyListState, logoOrder: List<org.imdtv.iptvtv.data.settings.LogoKind>,
    /** The card focus enters the rows by, and its requester (attached to it if it's on this row). */
    entryKey: String?, entryFocus: FocusRequester, onEntryPlaced: (key: String, on: Boolean) -> Unit,
    /** This row's last focused card: coming back into the row (Up/Down, or a focus request on another of its cards) goes to it. */
    memoryKey: String?,
    onFocused: (HomeCard) -> Unit, onClick: (HomeCard) -> Unit, onLong: (HomeCard) -> Unit,
) {
    if (cards != null && cards.isEmpty()) { Spacer(Modifier.height(0.dp)); return } // an empty row hides (still watched for content)
    val poster = spec.row == HomeRow.NEW_MOVIES || spec.row == HomeRow.NEW_SERIES || spec.row == HomeRow.ADDON_CATALOGS
    val entryIndex = cards?.indexOfFirst { it.key == entryKey } ?: -1
    // The entry card scrolled into view, so it's there to take focus.
    LaunchedEffect(entryIndex) { if (entryIndex >= 0 && entryIndex !in state.layoutInfo.visibleItemsInfo.map { it.index }) state.scrollToItem(entryIndex) }
    Column(Modifier.padding(bottom = 18.dp)) {
        Text(rowTitle(spec), fontSize = 17.sp, fontWeight = FontWeight.Medium, color = Color.White, modifier = Modifier.padding(start = screenStartPadding, bottom = 8.dp)
            .testTag("rowTitle_${spec.key}"))
        if (cards == null) {
            // Placeholders while the row loads (not focusable: nothing to open yet).
            Row(Modifier.padding(start = screenStartPadding, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(CARD_GAP)) {
                repeat(5) { Box(Modifier.size(if (poster) POSTER_W else CARD_W, if (poster) POSTER_H else CARD_H).clip(CardShape).background(Color(0x14FFFFFF))) }
            }
            Spacer(Modifier.height(46.dp))
            return@Column
        }
        // The row's own memory (not focusRestorer(), which also redirected a request for one of its cards to the one it
        // remembered, so Back couldn't go to the first card): entering the row goes to [memoryKey] if it's on screen.
        val memoryFocus = remember { FocusRequester() }
        val rowScope = rememberCoroutineScope()
        var memoryPlaced by remember { mutableStateOf<String?>(null) }
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = screenStartPadding, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(CARD_GAP),
            modifier = Modifier.focusProperties { enter = { if (memoryKey != null && memoryPlaced == memoryKey) memoryFocus else FocusRequester.Default } }
                .focusGroup().testTag("row_${spec.key}")) {
            itemsIndexed(cards, key = { _, c -> c.key }) { index, card ->
                val isEntry = card.key == entryKey
                val isMemory = card.key == memoryKey
                if (isEntry) androidx.compose.runtime.DisposableEffect(card.key) { onEntryPlaced(card.key, true); onDispose { onEntryPlaced(card.key, false) } }
                if (isMemory) androidx.compose.runtime.DisposableEffect(card.key) { memoryPlaced = card.key; onDispose { if (memoryPlaced == card.key) memoryPlaced = null } }
                CardView(card, poster, logoOrder, Modifier.then(if (isEntry) Modifier.focusRequester(entryFocus) else Modifier)
                    .then(if (isMemory) Modifier.focusRequester(memoryFocus) else Modifier),
                    // The focused card rests on the screen's start line, under the branding logo (the row's last ones as far as it goes).
                    onFocused = { onFocused(card); rowScope.launch { state.animateScrollToItem(index) } }, onClick = { onClick(card) }, onLong = { onLong(card) })
            }
        }
    }
}

/** Focuses [focus] once its card is laid out (a row just loaded places its cards a frame or two later). */
private suspend fun requestWhenPlaced(focus: FocusRequester) {
    repeat(20) {
        withFrameNanos { }
        if (runCatching { focus.requestFocus() }.isSuccess) return
    }
}

@Composable
private fun CardView(card: HomeCard, poster: Boolean, logoOrder: List<org.imdtv.iptvtv.data.settings.LogoKind>, modifier: Modifier,
                     onFocused: () -> Unit, onClick: () -> Unit, onLong: () -> Unit) {
    val colors = LocalTheme.current.colors
    val w = if (poster) POSTER_W else CARD_W
    val h = if (poster) POSTER_H else CARD_H
    FocusBox(onClick = onClick, onFocused = onFocused, modifier = modifier.onLongOk(onLong).testTag("card_${card.key}")) { f ->
        Column(Modifier.width(w)) {
            Box(
                // The card's edge is its own (no outer padding): it lines up with the screen's start line. The focus border
                // is drawn on top, inside the same rounded shape, so it follows the corners exactly.
                Modifier.graphicsLayer { val s = if (f) 1.05f else 1f; scaleX = s; scaleY = s }
                    .size(w, h).clip(CardShape).background(colors.vodCard),
                contentAlignment = Alignment.Center,
            ) {
                if (card is GuideTileCard) GuideTileContent(focused = f) else CardPicture(card, poster, logoOrder, w, h)
                cardProgress(card)?.let { ProgressBar(it, Modifier.align(Alignment.BottomCenter)) }
                if (f) Box(Modifier.fillMaxSize().border(2.dp, colors.focus, CardShape))
            }
            if (card !is GuideTileCard) {
                if (!poster) {
                    Text(cardTitle(card), fontSize = 14.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp))
                    cardInfo(card)?.let { Text(it, fontSize = 12.sp, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp)) }
                } else Text(cardTitle(card), fontSize = 12.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/** Dedicated On now navigation tile: EPG grid icon, "TV Guide", "View all", and a subtle right arrow. */
@Composable
private fun GuideTileContent(focused: Boolean) {
    val colors = LocalTheme.current.colors
    Box(
        Modifier.fillMaxSize()
            .background(Brush.linearGradient(listOf(colors.focus.copy(alpha = if (focused) .24f else .14f), Color(0x0DFFFFFF)))),
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                Modifier.size(38.dp, 28.dp).clip(RoundedCornerShape(6.dp))
                    .background(if (focused) colors.focus.copy(alpha = .28f) else Color(0x22FFFFFF)),
                contentAlignment = Alignment.Center,
            ) {
                TvGuideGridIcon(tint = Color.White, modifier = Modifier.size(22.dp, 16.dp))
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.home_tv_guide_title),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(R.string.home_tv_guide_view_all),
                        fontSize = 12.sp,
                        color = if (focused) Color.White.copy(alpha = .85f) else colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                GuideArrowIcon(
                    tint = Color.White.copy(alpha = if (focused) .95f else .65f),
                    modifier = Modifier.padding(start = 8.dp).size(14.dp),
                )
            }
        }
    }
}

/** Crisp TV programme grid / EPG icon drawn cleanly for any TV display density. */
@Composable
private fun TvGuideGridIcon(tint: Color, modifier: Modifier) {
    Canvas(modifier) {
        val stroke = 1.6.dp.toPx()
        val r = CornerRadius(2.5.dp.toPx())
        drawRoundRect(tint.copy(alpha = .92f), Offset.Zero, size, r, style = Stroke(stroke))
        val padX = size.width * .14f
        val padY = size.height * .22f
        val rowGap = (size.height - padY * 2f) / 3f
        val barH = (rowGap * .48f).coerceAtLeast(1.5.dp.toPx())
        val leftW = (size.width - padX * 2f) * .28f
        val colGap = size.width * .07f
        val rightX = padX + leftW + colGap
        val rightW = size.width - padX - rightX
        val rightSplits = floatArrayOf(.58f, .38f, .72f)
        for (i in 0 until 3) {
            val y = padY + i * rowGap + (rowGap - barH) / 2f
            val br = CornerRadius(barH / 2f)
            drawRoundRect(tint.copy(alpha = .9f), Offset(padX, y), Size(leftW, barH), br)
            val firstW = (rightW - colGap) * rightSplits[i]
            drawRoundRect(tint.copy(alpha = .78f), Offset(rightX, y), Size(firstW, barH), br)
            val secondX = rightX + firstW + colGap
            val secondW = (rightX + rightW - secondX).coerceAtLeast(0f)
            if (secondW > barH) drawRoundRect(tint.copy(alpha = .45f), Offset(secondX, y), Size(secondW, barH), br)
        }
    }
}

/** Subtle right-facing navigation arrow indicating opening the full TV Guide. */
@Composable
private fun GuideArrowIcon(tint: Color, modifier: Modifier) {
    Canvas(modifier) {
        val stroke = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val midY = size.height / 2f
        val startX = size.width * .14f
        val tipX = size.width * .84f
        val headX = size.width * .54f
        drawLine(tint, Offset(startX, midY), Offset(tipX, midY), strokeWidth = stroke.width, cap = StrokeCap.Round)
        val chevron = Path().apply {
            moveTo(headX, size.height * .22f)
            lineTo(tipX, midY)
            lineTo(headX, size.height * .78f)
        }
        drawPath(chevron, tint, style = stroke)
    }
}

@Composable
private fun cardTitle(card: HomeCard): String = when (card) {
    is VodCard -> card.item.name
    is ChannelCard -> if (card.logoOnly) card.ch.shownName() else card.now?.title ?: card.ch.shownName()
    is ProgrammeCard -> card.p.title
    is RecordingCard -> card.r.title
    GuideTileCard -> stringResource(R.string.home_tv_guide_title)
}

/** The card's picture at its own size (Coil decodes to the card's size and drops it when the card scrolls away). */
@Composable
private fun CardPicture(card: HomeCard, poster: Boolean, logoOrder: List<org.imdtv.iptvtv.data.settings.LogoKind>, w: Dp, h: Dp) {
    val muted = LocalTheme.current.colors.muted
    when (card) {
        is VodCard -> {
            Text(card.item.name, fontSize = 12.sp, color = muted, maxLines = 3, modifier = Modifier.padding(8.dp))
            org.imdtv.iptvtv.ui.vod.VodPosterImage(card.item, null, Modifier.fillMaxSize())
        }
        is ChannelCard -> channelPicture(card.ch, if (card.logoOnly) null else card.now?.icon, logoOrder, w, h)
        is ProgrammeCard -> channelPicture(card.ch, card.p.icon, logoOrder, w, h)
        is RecordingCard -> {
            val ch = remember(card.r.id) { card.r.channelLogo }
            if (ch != null) AsyncImage(ch, null, contentScale = ContentScale.Fit, modifier = Modifier.size(w * .5f, h * .5f))
            else Text(card.r.channelName, fontSize = 13.sp, color = muted)
        }
        GuideTileCard -> Unit
    }
}

/** A programme's image if it has one, else the channel's logo centred on a soft gradient (logo sizing as the guide's Logo only). */
@Composable
private fun channelPicture(ch: ChannelEntity, image: String?, logoOrder: List<org.imdtv.iptvtv.data.settings.LogoKind>, w: Dp, h: Dp) {
    if (image != null) { AsyncImage(image, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()); return }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x33FFFFFF), Color(0x0AFFFFFF)))), contentAlignment = Alignment.Center) {
        ListLogo(ch, logoOrder, w * .62f, h * .5f, Modifier.size(w * .62f, h * .5f), alignment = Alignment.Center) {
            Text(ch.shownName(), fontSize = 14.sp, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun cardProgress(card: HomeCard): Float? {
    val now = System.currentTimeMillis()
    return when (card) {
        is VodCard -> card.progress
        is ChannelCard -> card.now?.let { p -> ((now - p.start).toFloat() / (p.stop - p.start)).coerceIn(0f, 1f) }
        is ProgrammeCard -> card.p.takeIf { it.start <= now }?.let { p -> ((now - p.start).toFloat() / (p.stop - p.start)).coerceIn(0f, 1f) }
        is RecordingCard -> card.r.positionMs.takeIf { it > 0 }?.let { pos ->
            val len = (card.r.actualEnd ?: card.r.scheduledEnd) - (card.r.actualStart ?: card.r.scheduledStart)
            if (len > 0) (pos.toFloat() / len).coerceIn(0f, 1f) else null
        }
        GuideTileCard -> null
    }
}

/** guideProgressBlue over a faint track, 3.5dp with rounded ends, inset from the card's rounded corners. */
@Composable
private fun ProgressBar(fraction: Float, modifier: Modifier) {
    Box(modifier.fillMaxWidth().height(3.5.dp + 16.dp).padding(horizontal = 10.dp, vertical = 8.dp).drawBehind {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(guideProgressBlue.copy(alpha = .28f), Offset.Zero, size, r)
        if (fraction > 0f) drawRoundRect(guideProgressBlue, Offset.Zero, Size(maxOf(size.width * fraction, size.height), size.height), r)
    }.testTag("progress"))
}
