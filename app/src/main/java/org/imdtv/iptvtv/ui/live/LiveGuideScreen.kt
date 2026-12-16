package org.imdtv.iptvtv.ui.live

import org.imdtv.iptvtv.ui.onTouchTap
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.guideBackground

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.drawWithCache
import androidx.tv.material3.Text
import org.imdtv.iptvtv.ui.Spinner
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.settings.HeaderSize
import androidx.compose.foundation.border
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import coil.compose.AsyncImage
import org.imdtv.iptvtv.data.files.BrandLogo
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

@Composable
fun LiveGuideScreen(vm: LiveViewModel, nav: @Composable () -> Unit, onFullScreen: (ChannelEntity) -> Unit, pingMs: Int? = null,
                    menuFocus: androidx.compose.ui.focus.FocusRequester = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }) {
    val state = rememberGuideState(vm)
    androidx.compose.runtime.LaunchedEffect(vm.openRail) { if (vm.openRail) { vm.openRail = false; state.railOpen = true } }
    val rail by vm.rail.collectAsState()
    val entry by vm.entry.collectAsState()
    val updating by vm.guideUpdating.collectAsState()
    val loadingChannels by vm.listingLoading.collectAsState()
    val waiting by vm.guideWaiting.collectAsState()
    val settings = vm.settings.collectAsState().value
    // Header size: everything below the nav moves up by [shift]; the grid gains rows of about the same height.
    val shift = org.imdtv.iptvtv.data.settings.headerShiftDp(settings.headerSize).dp

    val colors = LocalTheme.current.colors
    val gridTop = 306.dp - shift
    val rows = settings.guideRows // already counts the header size (AppSettings.withHeader)
    // The hero window (Home's, shared): Home's size with a Large header; smaller headers move the grid up, so it shrinks
    // (16:9, same corner) to overlap the grid by no more than Home's overlaps its rows, all within its faded bottom.
    val windowH = minOf(org.imdtv.iptvtv.ui.heroWindowHeight, gridTop + 54.dp)
    // #101: the category list docked on the left of the grid, which moves right to make room.
    val docked = settings.railDocked
    val gridStart = if (docked) org.imdtv.iptvtv.ui.screenStartPadding + 260.dp + 8.dp else org.imdtv.iptvtv.ui.screenStartPadding
    val previewingId by vm.previewingId.collectAsState()
    Box(Modifier.fillMaxSize().guideBackground()) { // the guide's own background (not Home's)
        org.imdtv.iptvtv.ui.HeroMediaWindow(guideArt(vm), vm.logoSource.collectAsState().value, vm.player, video = state.previewing && previewingId != null,
            modifier = Modifier.align(Alignment.TopEnd), width = windowH * 16 / 9, height = windowH, settleMs = ART_DEBOUNCE_MS,
            liveBadge = settings.showLiveIndicator, fadeInto = org.imdtv.iptvtv.ui.ScreenBackground.GUIDE)
        AppTopBar(settings, nav, pingMs)
        // Left, as on Home: on the screen's start line, as wide as Home's.
        GuideHero(vm, Modifier.padding(start = org.imdtv.iptvtv.ui.screenStartPadding, top = 80.dp).width(500.dp), settings.headerSize,
            // Room above the "◀ category" line: larger header sizes shrink to fit it.
            maxHeight = gridTop - 18.dp - 80.dp - 4.dp,
            logoScale = settings.heroLogoScale, titleScale = settings.heroTitleScale, showProgress = settings.heroProgress)

        if (rail?.isEmpty() == true) {
            Text(stringResource(if (vm.hasChannels.collectAsState().value) R.string.live_all_hidden else R.string.live_no_channels), fontSize = 16.sp,
                color = Color.White, modifier = Modifier.padding(start = org.imdtv.iptvtv.ui.screenStartPadding, top = 380.dp))
        }
        // Touch: a tap on the "◀ category" line opens the rail (a remote presses Left).
        Row(Modifier.padding(start = gridStart, top = gridTop - 18.dp).onTouchTap { state.railOpen = true }, verticalAlignment = Alignment.CenterVertically) {
            Text(
                "◀ ${entry?.titleText().orEmpty()}", fontSize = 11.sp, color = Color.White, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(colors.cellDim).padding(horizontal = 7.dp, vertical = 2.dp),
            )
            Text(stringResource(R.string.live_press_left), fontSize = 11.sp, color = colors.muted)
            waiting?.let { Text(guideWaitText(it), fontSize = 11.sp, color = colors.muted) }
            if (loadingChannels || waiting == null && updating) {
                Spacer(Modifier.width(16.dp)); Spinner(size = 11.dp, color = colors.muted)
                Text(if (loadingChannels) stringResource(R.string.live_loading_channels)
                    else vm.guideProgress.collectAsState().value?.let { "  " + org.imdtv.iptvtv.ui.settings.guideProgressText(it, short = true) } ?: stringResource(R.string.live_updating_guide),
                    fontSize = 11.sp, color = colors.muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }

        // The grid runs off the right edge and stops 12dp above the bottom, so the last row's border shows; GuideGrid splits it into 5–9 whole rows.
        val grid = GLASS_GRID.copy(gap = if (rows > 5) 2.dp else 4.dp)
        GuideGrid(vm, state, grid, onFullScreen, onLeftAtStart = { state.railOpen = true }, rows = rows,
            modifier = Modifier.backOpensRail(vm, state).padding(start = gridStart, top = gridTop, bottom = 12.dp).fillMaxSize()) // no backdrop patch on the grid: the performance gate (ledger)
        // #101: Keep the category list on the left: docked beside the grid; else it opens over the guide.
        if (docked) CategoryRail(vm, state, menuFocus, Modifier.padding(start = org.imdtv.iptvtv.ui.screenStartPadding, top = gridTop - 18.dp, bottom = 12.dp), docked = true)
        else if (state.railOpen) CategoryRail(vm, state, menuFocus)
        GuideMenus(vm, state)
    }
}

/** The hero reads focus, guide and stream format itself, so a key press recomposes only it and the rows, not the screen. */
@Composable
private fun GuideHero(vm: LiveViewModel, modifier: Modifier, size: HeaderSize, maxHeight: androidx.compose.ui.unit.Dp, logoScale: Float, titleScale: Float, showProgress: Boolean) {
    val channels by vm.channels.collectAsState()
    val programmes by vm.programmes.collectAsState()
    val now by vm.now.collectAsState()
    val focused by vm.focused.collectAsState()
    val strip by vm.strip.collectAsState()
    val logoSource by vm.logoSource.collectAsState()
    val previewingId by vm.previewingId.collectAsState()
    val formats by vm.player.formats.collectAsState()
    val cursor by vm.cursor.collectAsState()
    val marks by vm.marks.collectAsState()
    val seriesMarks by vm.seriesMarks.collectAsState()
    val reminderMarks by vm.reminderMarks.collectAsState()
    val recordingOnChannel by vm.recordingOnChannel.collectAsState()
    val hero = channels.find { it.id == focused?.id } ?: focused // the list has the renamed copy
    Hero(hero, hero?.displayName(strip).orEmpty(), programmes[focused?.id].orEmpty(), now, logoSource, heroBadges(focused?.id, previewingId, formats), modifier, size,
        at = Timeline.cursorAt(cursor, now, vm.inPast.collectAsState().value), logoScale = logoScale, titleScale = titleScale, maxHeight = maxHeight, showProgress = showProgress,
        logoBackground = vm.settings.collectAsState().value.guideLogoBackground,
        markOf = { p -> GuideMark.of(hero?.id ?: -1, p.start, marks, seriesMarks, reminderMarks, hero?.id in recordingOnChannel && p.start <= now && now < p.stop) })
}

/** The brand logo slot at 1× (Branding logo size scales both): at most this wide (less when the nav needs the room), this tall. */
private val BRAND_LOGO_MAX = 200.dp
private val BRAND_LOGO_HEIGHT = 32.dp
/** The slot's tallest: centred on the nav (centre ~35dp down), it stays clear of the screen top and the header at 80dp. */
private val BRAND_LOGO_TALLEST = 64.dp
private val BRAND_LOGO_GAP = 12.dp

/**
 * The top bar: the brand logo far left, the time (with date and ping under it) far right, and the menu pill centred
 * between them; when that doesn't fit, the menu sits right after the logo, and the logo takes only what is left (up
 * to [BRAND_LOGO_MAX] × Branding logo size), so nothing overlaps. The row is the menu's height; the logo and the time
 * block are centred on it and may reach above and below. The logo isn't focusable: Up still enters the menu.
 */
/**
 * THE top bar of Home, the TV guide, Movies and Shows (one component, so they can't drift apart): the branding logo on
 * the screen's start line (Branding › logo and size), the top menu pill ([nav]: [org.imdtv.iptvtv.ui.TopNav] without its
 * own clock), and the time on its own at the right (Show date under it, ping).
 */
@Composable
fun AppTopBar(s: org.imdtv.iptvtv.data.settings.AppSettings, nav: @Composable () -> Unit, pingMs: Int?, modifier: Modifier = Modifier,
              /** False inside a page that already has the screen's margins and top padding (Search). */ padded: Boolean = true) =
    TopBar(s.brandLogoScale, nav, {
        org.imdtv.iptvtv.ui.TopClock(s.showDateTime, s.showDate && s.datePlace == org.imdtv.iptvtv.data.settings.DatePlace.UNDER_TIME, pingMs)
    }, if (padded) modifier.padding(start = org.imdtv.iptvtv.ui.screenStartPadding, top = 22.dp, end = org.imdtv.iptvtv.ui.screenStartPadding) else modifier)

@Composable
internal fun TopBar(scale: Float, nav: @Composable () -> Unit, clock: @Composable () -> Unit, modifier: Modifier) {
    Layout(content = {
        Box(Modifier.testTag("topLogo")) { org.imdtv.iptvtv.ui.AppLogo(Modifier.fillMaxSize()) }; Box(Modifier.testTag("topNav")) { nav() }; Box(Modifier.testTag("topClock")) { clock() }
    }, modifier) { m, c ->
        val clockP = m[2].measure(Constraints(maxHeight = c.maxHeight))
        val gap = BRAND_LOGO_GAP.roundToPx()
        val clockW = if (clockP.width > 0) clockP.width + gap else 0
        // The menu gets what the time leaves: its names shorten ("…") rather than run into the time.
        val navP = m[1].measure(Constraints(maxWidth = (c.maxWidth - clockW).coerceAtLeast(0), maxHeight = c.maxHeight))
        val w = (c.maxWidth - navP.width - clockW - gap).coerceIn(0, (BRAND_LOGO_MAX * scale).roundToPx())
        val logoP = m[0].measure(Constraints.fixed(w, (BRAND_LOGO_HEIGHT * scale).coerceAtMost(BRAND_LOGO_TALLEST).roundToPx()))
        val left = if (w > 0) w + gap else 0
        val right = c.maxWidth - clockW - navP.width // the furthest right the menu may start
        val navX = ((c.maxWidth - navP.width) / 2).coerceAtMost(right).coerceAtLeast(left)
        layout(c.maxWidth, c.constrainHeight(navP.height)) {
            logoP.place(0, (navP.height - logoP.height) / 2)
            navP.place(navX, 0)
            // The time's first line on the menu's middle: its date and ping hang below.
            clockP.place(c.maxWidth - clockP.width, (navP.height - CLOCK_LINE.roundToPx()) / 2)
        }
    }
}

/** The time line's height in [TopClock] (16sp text on a 20sp line; font scale is pinned to 1). */
private val CLOCK_LINE = 20.dp

/** The guide status line for [EpgRefreshWorker.waiting]. */
@Composable
fun guideWaitText(waiting: Long): String =
    if (waiting == org.imdtv.iptvtv.work.EpgRefreshWorker.WAITING_FOR_NETWORK) stringResource(R.string.live_guide_waiting)
    else stringResource(R.string.live_guide_retry, android.text.format.DateFormat.getTimeFormat(androidx.compose.ui.platform.LocalContext.current).format(java.util.Date(waiting)))
