package org.imdtv.iptvtv.ui

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import kotlinx.coroutines.withTimeoutOrNull
import org.imdtv.iptvtv.ui.theme.LocalTheme

import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Icon
import kotlinx.coroutines.delay
import org.imdtv.iptvtv.R
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.heightIn
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

fun keepOrFirst(current: org.imdtv.iptvtv.data.db.CategoryEntity?, list: List<org.imdtv.iptvtv.data.db.CategoryEntity>, preferId: Long? = null) =
    list.firstOrNull { it.id == current?.id } ?: list.firstOrNull { it.id == preferId } ?: list.firstOrNull()

enum class Tab(val label: String, @androidx.annotation.DrawableRes val icon: Int, @androidx.annotation.StringRes val labelRes: Int) {
    /** First by default (Settings › Top menu can move it); only the themes with this top menu (Glass, Plus). */
    HOME("Home", R.drawable.ic_tab_home, R.string.live_tab_home),
    SEARCH("Search", R.drawable.ic_tab_search, R.string.live_tab_search), LIVE("Live", R.drawable.ic_tab_live, R.string.live_tab_live), MOVIES("Movies", R.drawable.ic_tab_movies, R.string.live_tab_movies),
    SERIES("Series", R.drawable.ic_tab_series, R.string.live_tab_series), RECORDINGS("Recordings", R.drawable.ic_tab_recordings, R.string.live_tab_recordings),
    SPORTS("SportsHub", R.drawable.ic_tab_sports, R.string.live_tab_sports), SETTINGS("Settings", R.drawable.ic_tab_settings, R.string.live_tab_settings),
}

/** The main menu's entries: Recordings only while recording is switched on, SportsHub unless hidden in its settings. */
/** Movies & Series › Show Movies & Series tabs (#95), kept in step with the setting by MainActivity. */
var vodTabsOn by androidx.compose.runtime.mutableStateOf(true)

fun visibleTabs(recordingOn: Boolean, sportsOn: Boolean = false): List<Tab> =
    Tab.entries.filter { it != Tab.HOME && (it != Tab.RECORDINGS || recordingOn) && (it != Tab.SPORTS || sportsOn) && (vodTabsOn || (it != Tab.MOVIES && it != Tab.SERIES)) } // Xcube's blades: no Home

/**
 * A panel the D-pad can't leave by moving (a category panel): Up on its first row, Down on its last and Left/Right past
 * its edges do nothing. It's left only the way it's designed to be (its own keys: pick, close). Without this, Up on the
 * first category moved focus into the top menu with the panel still open.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun Modifier.keepsFocus(): Modifier = focusProperties { exit = { FocusRequester.Cancel } }.focusGroup()

/**
 * The screen's start line: the branding logo's left edge. Home (hero, row titles, first cards, where a focused card
 * rests) and the TV guide (header, grid) line up on it.
 */
val screenStartPadding = 24.dp

/**
 * Room a focused card needs around it inside a scrolling row (lazy rows clip what's drawn outside them): its 1.05–1.06×
 * zoom (up to ~7 dp a side on a 216 dp card) and its 2 dp frame. Put it in the row's content padding, never a margin.
 */
val CardZoomRoom = 8.dp

/** A row's scroll that rests the focused card [startPx] from the row's start (its content padding), as Home's rows do. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun restAtStart(startPx: Float) = object : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset - startPx
}

/** Home's cards: corner radius of the card, its focus border, its progress bar's clipping and the loading placeholders. */
val cardCornerRadius = 5.dp

/** A D-pad focusable, OK-clickable box that tells its content whether it has focus. */
@Composable
fun FocusBox(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    // Touch (#29): a tap doesn't move focus, so take it first, as OK would find it (a no-op on a TV, where OK comes from focus).
    // In touch mode Compose 1.7's clickable can't take focus at all, so a tap that left focus elsewhere still runs onFocused:
    // focus-driven lists (Settings sections) follow the tap.
    val self = remember { FocusRequester() }
    Box(
        modifier
            .focusRequester(self)
            .onFocusChanged { if (it.isFocused != focused) { focused = it.isFocused; if (focused) onFocused() } }
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = { runCatching { self.requestFocus() }; if (!focused) onFocused(); onClick() }),
    ) { content(focused) }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun TopNav(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier, selectedFocus: FocusRequester? = null, showClock: Boolean = true,
           showDate: Boolean = false, pingMs: Int? = null, tabs: List<Tab> = visibleTabs(false), playlist: String? = null,
           /** Unselected items' opacity while focus is elsewhere (Dim top menu); 1 = never dimmed. */ idleAlpha: Float = 1f,
           /** False: the clock and ping aren't in the row (the Live TV guide shows them at the top right itself). */ trailing: Boolean = true,
           /** Settings › Top menu: order, names and styles; null = [tabs] with their default names and icons + names. */ items: List<MenuItemSpec>? = null,
           /** An item got the highlight (Open tabs while browsing). */ onHighlight: (Tab) -> Unit = {}) {
    val list = items ?: tabs.map { MenuItemSpec(it, null, false) }
    // Dim top menu: fades in when focus comes up into the menu (~180 ms) and out when it leaves; nothing runs in between.
    var hasFocus by remember { mutableStateOf(false) }
    val dim by androidx.compose.animation.core.animateFloatAsState(if (hasFocus) 1f else idleAlpha, androidx.compose.animation.core.tween(180), label = "menuDim")
    // Names share what width there is: each ends in "…" before the menu could reach the time or the logo.
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
    // Names share the width left after the items' padding, gaps and icons (none for Name only), so the menu never reaches the time.
    val named = list.count { !it.iconOnly }.coerceAtLeast(1)
    val icons = list.count { !it.nameOnly }
    val labelMax = if (!constraints.hasBoundedWidth) LABEL_MAX
        else ((maxWidth - (if (trailing) 140.dp else 0.dp) - 12.dp - (26.dp + 4.dp) * list.size - 14.dp * icons - 6.dp * named) / named).coerceIn(24.dp, LABEL_MAX)
    // The tab showing may be hidden from the menu (opened from elsewhere): entering the menu then lands on its first item.
    val focusTab = if (list.any { it.tab == selected }) selected else list.firstOrNull()?.tab
    // Entering the menu from below lands on the current tab, not the nearest one.
    Row(
        Modifier.onFocusChanged { hasFocus = it.hasFocus }.focusProperties { enter = { selectedFocus ?: FocusRequester.Default } }.focusGroup()
            // A rounded see-through pill. Not clipped: a focused icon-only item's name label hangs below it.
            .background(Color(0x1AFFFFFF), RoundedCornerShape(22.dp)).padding(horizontal = 5.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        list.forEach { item ->
            val t = item.tab
            val label = item.customName ?: stringResource(t.labelRes)
            FocusBox(onClick = { onSelect(t) }, modifier = (if (t == focusTab && selectedFocus != null) Modifier.focusRequester(selectedFocus) else Modifier)
                .onFocusChanged { if (it.isFocused) onHighlight(t) }.testTag("menu_${t.name}")) { f ->
                val fg = when { f -> Color.Black; t == selected -> Color.White; else -> LocalTheme.current.colors.muted }
                Row(
                    // The selected tab stays clear when the rest dims. One height for both styles, so highlights match.
                    Modifier.graphicsLayer { alpha = if (t == selected || f) 1f else dim }.clip(RoundedCornerShape(15.dp))
                        .background(when { f -> Color.White; t == selected -> Color(0x1FFFFFFF); else -> Color.Transparent })
                        .heightIn(min = 26.dp).padding(horizontal = 13.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!item.nameOnly) Icon(painterResource(t.icon), contentDescription = label.takeIf { item.iconOnly }, tint = fg, modifier = Modifier.size(14.dp))
                    if (!item.iconOnly) Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = fg, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(start = if (item.nameOnly) 0.dp else 6.dp).widthIn(max = labelMax))
                }
                // Icon only: its name while it has focus, in a small label under it (its own window: nothing moves).
                if (item.iconOnly && f) androidx.compose.ui.window.Popup(popupPositionProvider = BelowAnchor,
                    properties = androidx.compose.ui.window.PopupProperties(focusable = false, clippingEnabled = false)) {
                    Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color.Black, maxLines = 1,
                        modifier = Modifier.padding(top = 6.dp).background(Color.White, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp).testTag("menuFocusLabel"))
                }
            }
        }
        if (trailing) {
            playlist?.let { Text(it, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = LocalTheme.current.colors.muted, maxLines = 1,
                // Takes what's left after the clock and ping, so a long name shortens instead of pushing the ping off the screen.
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(start = 14.dp)) }
            // The time stays readable when the menu dims: never below 85%.
            Box(Modifier.graphicsLayer { alpha = maxOf(dim, .85f) }.testTag("menuClock")) { if (showClock || showDate) NavClock(showClock, showDate) }
            pingMs?.let { Text(pingLabel(it), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(start = 14.dp, end = 8.dp)) }
        }
    }
    }
}

/** TV Friend: the tabs as a column of icons down the left edge; the current one is lit, the focused one in a pale circle. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SideNav(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier, selectedFocus: FocusRequester? = null, tabs: List<Tab> = visibleTabs(false)) {
    androidx.compose.foundation.layout.Column(
        modifier.focusProperties { enter = { selectedFocus ?: FocusRequester.Default } }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val c = LocalTheme.current.colors
        tabs.forEachIndexed { i, t ->
            // Up/Down stop at the ends: they'd leave the column for whatever sits above or below (Movies' search bar).
            FocusBox(onClick = { onSelect(t) }, modifier = (if (t == selected && selectedFocus != null) Modifier.focusRequester(selectedFocus) else Modifier)
                .focusProperties { if (i == 0) up = FocusRequester.Cancel; if (i == tabs.lastIndex) down = FocusRequester.Cancel }) { f ->
                Box(Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (f) c.focus else Color.Transparent), contentAlignment = Alignment.Center) {
                    Icon(painterResource(t.icon), contentDescription = stringResource(t.labelRes), modifier = Modifier.size(20.dp),
                        tint = when { f -> c.onFocus; t == selected -> Color.White; else -> c.muted })
                }
            }
        }
    }
}

/** A top menu item as shown: its tab (its identity), custom name (null = the translated default) and style. */
data class MenuItemSpec(val tab: Tab, val customName: String?, val iconOnly: Boolean, val nameOnly: Boolean = false)

/** A menu name's widest before "…". */
private val LABEL_MAX = 120.dp

/** Settings › Top menu applied: the items in the user's order, with Recordings only while recording is on. */
fun menuItems(s: org.imdtv.iptvtv.data.settings.AppSettings): List<MenuItemSpec> =
    org.imdtv.iptvtv.data.settings.TopMenu.normalized(s.topMenu, Tab.entries.map { it.name }).mapNotNull { e ->
        Tab.entries.find { it.name == e.id }?.takeIf { !e.hidden || it == Tab.SETTINGS }?.let { MenuItemSpec(it, e.name, e.iconOnly, e.nameOnly) }
    }.filter { (it.tab != Tab.RECORDINGS || s.recordingOn) && (it.tab != Tab.SPORTS || s.sportsTab) }

/** Places a popup centred under its anchor (an icon-only item's name). */
private object BelowAnchor : androidx.compose.ui.window.PopupPositionProvider {
    override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize,
                                   layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize) =
        androidx.compose.ui.unit.IntOffset((anchorBounds.center.x - popupContentSize.width / 2).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)), anchorBounds.bottom)
}

/** Its own composable, so the minute tick recomposes only this Text, not the nav. */
@Composable
private fun NavClock(showClock: Boolean, showDate: Boolean) {
    val now = minuteClock()
    Text(listOfNotNull(clockTime(now).takeIf { showClock }, dayDate(now).takeIf { showDate }).joinToString(" "), fontSize = 12.sp, fontWeight = FontWeight.Medium,
        color = Color.White, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 14.dp, end = 8.dp))
}

/** The time now, changing on each new minute (one wake-up a minute, not a timer per frame). */
@Composable
fun minuteClock(): Long = produceState(System.currentTimeMillis()) {
    while (true) { delay(60_000 - System.currentTimeMillis() % 60_000); value = System.currentTimeMillis() }
}.value

/**
 * The Live TV guide's top right: the time, right-aligned; under it the date (smaller, dimmer) with Show date › Under the
 * time, then the connection ping with Show ping. Never dimmed with the menu.
 */
@Composable
fun TopClock(showClock: Boolean, dateUnder: Boolean, pingMs: Int?, modifier: Modifier = Modifier) {
    val now = minuteClock()
    val shadow = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color(0x99000000), androidx.compose.ui.geometry.Offset(0f, 1f), 4f))
    androidx.compose.foundation.layout.Column(modifier, horizontalAlignment = Alignment.End) {
        if (showClock) Text(clockTime(now), fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = Color.White, style = shadow)
        if (dateUnder) Text(dayDate(now), fontSize = 11.sp, lineHeight = 14.sp, color = Color(0xCCFFFFFF), style = shadow)
        pingMs?.let { Text(pingLabel(it), fontSize = 10.sp, lineHeight = 13.sp, color = LocalTheme.current.colors.muted, style = shadow) }
    }
}

// shortcut: global, not state; screens pick it up on their next recomposition (clock ticks each minute)
@Volatile var use24Hour = true
/** #116: 11:20pm instead of 11.20pm, and 12/13 instead of 13/12 (same shortcut as [use24Hour]). */
@Volatile var clockColon = false
@Volatile var dateFormat = org.imdtv.iptvtv.data.settings.DateFormat.DM

private val clockDot = DateTimeFormatter.ofPattern("h.mma", Locale.UK)
private val clockColonF = DateTimeFormatter.ofPattern("h:mma", Locale.UK)
/** The 12-hour time pattern ("h.mm" or "h:mm"), for formatters that add a date. */
fun clock12Pattern() = if (clockColon) "h:mma" else "h.mma"
/** The chosen date pattern ("d/M", "d MMM yyyy", ...). */
fun shortDatePattern() = dateFormat.pattern
private val clock24 = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)
fun clockTime(t: Long): String =
    (if (use24Hour) clock24 else if (clockColon) clockColonF else clockDot).format(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())).lowercase()

/** The weekday, then the date; a format with the whole weekday in it already has one. */
fun dayDatePattern(f: org.imdtv.iptvtv.data.settings.DateFormat) = if (f.pattern.startsWith("EEEE")) f.pattern else "EEE " + f.pattern
private val day get() = DateTimeFormatter.ofPattern(dayDatePattern(dateFormat), Locale.UK)

/** Day and month names in the app's language (English keeps the UK forms). MainActivity sets it on every (re)start. */
var namesLocale: Locale = Locale.UK
/** "Fri 13/11", "Fri 13 Nov 2026", ... as Date format says. */
fun dayDate(t: Long): String = day.withLocale(namesLocale).format(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()))

/** "12 ms", or "offline" when the last check failed (-1). */
@Composable
fun pingLabel(ms: Int): String = if (ms < 0) stringResource(R.string.live_ping_offline) else stringResource(R.string.live_ping_ms, ms)

fun duration(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
}

private val OK_KEYS = setOf(android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)

/** OK held: the first auto-repeat (or a long-press flagged event) of an OK key going down. */
fun isLongOk(e: android.view.KeyEvent): Boolean =
    e.keyCode in OK_KEYS && e.action == android.view.KeyEvent.ACTION_DOWN && (e.repeatCount == 1 || e.isLongPress)

/** Long OK runs [action] and swallows the rest of that press (repeats and key-up), so the normal click doesn't fire too. */
fun Modifier.onLongOk(action: () -> Unit): Modifier = composed {
    var swallowing by remember { mutableStateOf(false) }
    val latest by androidx.compose.runtime.rememberUpdatedState(action)
    // Touch (#29): a long press is hold OK. Initial pass, so its lift is consumed before the click inside sees it.
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // Lifted, or moved (a scroll), before the timeout: not a long press.
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                var e: androidx.compose.ui.input.pointer.PointerEvent
                do { e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial) }
                while (e.changes.any { it.pressed && (it.position - down.position).getDistance() < viewConfiguration.touchSlop })
                e
            }
            if (up == null) {
                latest()
                do {
                    val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    e.changes.forEach { it.consume() }
                } while (e.changes.any { it.pressed })
            }
        }
    }.onPreviewKeyEvent { k ->
        val e = k.nativeKeyEvent
        when {
            isLongOk(e) -> { swallowing = true; action(); true }
            swallowing && e.keyCode in OK_KEYS -> { if (e.action == android.view.KeyEvent.ACTION_UP) swallowing = false; true }
            else -> false
        }
    }
}

/** A touch tap (a still finger lifted), for what a remote reaches by a key with no click of its own. Not consumed. */
fun Modifier.onTouchTap(action: (Offset) -> Unit): Modifier = composed {
    val act by androidx.compose.runtime.rememberUpdatedState(action)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            while (true) {
                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (c.isConsumed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                if (!c.pressed) { act(c.position); return@awaitEachGesture }
            }
        }
    }
}

/**
 * Touch stand-in for the D-pad: every 48dp of drag along an allowed axis calls [onStep] with the finger's direction
 * (dx or dy is -1/1). Once locked to an axis it consumes the touch, so it never also clicks or scrolls; a drag along
 * a disallowed axis is left alone (a list under it still scrolls).
 */
fun Modifier.onSwipe(horizontal: Boolean = true, vertical: Boolean = true, onStep: (dx: Int, dy: Int) -> Unit): Modifier = composed {
    val step by androidx.compose.runtime.rememberUpdatedState(onStep)
    pointerInput(horizontal, vertical) {
        val stepPx = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var total = Offset.Zero
            var axis = 0 // 0 undecided, 1 horizontal, 2 vertical
            while (true) {
                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (!c.pressed) return@awaitEachGesture
                total += c.positionChange()
                if (axis == 0 && total.getDistance() > viewConfiguration.touchSlop) {
                    axis = if (kotlin.math.abs(total.x) > kotlin.math.abs(total.y)) 1 else 2
                    if (if (axis == 1) !horizontal else !vertical) return@awaitEachGesture
                }
                if (axis == 0) continue
                c.consume()
                val along = if (axis == 1) total.x else total.y
                if (kotlin.math.abs(along) >= stepPx) {
                    val d = if (along > 0) 1 else -1
                    if (axis == 1) step(d, 0) else step(0, d)
                    total = if (axis == 1) total.copy(x = along - d * stepPx) else total.copy(y = along - d * stepPx)
                }
            }
        }
    }
}

/** Touch never sends OK: a tap on a read-only-until-OK text field (one using [interaction]) opens it as OK does. */
@Composable
fun OpenOnTap(interaction: androidx.compose.foundation.interaction.InteractionSource, open: () -> Unit) {
    val o by androidx.compose.runtime.rememberUpdatedState(open)
    androidx.compose.runtime.LaunchedEffect(interaction) {
        interaction.interactions.collect { if (it is androidx.compose.foundation.interaction.PressInteraction.Release) o() }
    }
}

/** The custom branding logo in use (data.files.BrandLogoSource), or null for the app's own. Provided once, at the root. */
val LocalBrandLogo = androidx.compose.runtime.compositionLocalOf<androidx.compose.ui.graphics.ImageBitmap?> { null }

/**
 * THE branding logo, wherever the app shows one (top bar, categories panels, Settings, setup, Retro): the custom logo
 * when one is set and loaded, else the app's own (res/drawable-xhdpi/logo.png, from art/mark.svg). It fills [modifier]'s
 * box, aspect kept, pinned to the start like the top bar's; a change (Apply, Reset, a restore) fades over once. The
 * launcher icon, banner and opening animation are not this.
 */
@Composable
fun AppLogo(modifier: Modifier = Modifier) {
    val custom = LocalBrandLogo.current
    androidx.compose.animation.Crossfade(custom, modifier, label = "brandLogo") { img ->
        val m = Modifier.fillMaxSize()
        if (img == null) androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(org.imdtv.iptvtv.R.drawable.logo), null, m,
            alignment = Alignment.CenterStart, contentScale = androidx.compose.ui.layout.ContentScale.Fit)
        else androidx.compose.foundation.Image(remember(img) { androidx.compose.ui.graphics.painter.BitmapPainter(img, filterQuality = androidx.compose.ui.graphics.FilterQuality.High) }, null, m,
            alignment = Alignment.CenterStart, contentScale = androidx.compose.ui.layout.ContentScale.Fit)
    }
}

/** The small bottom information bar ("Press ↩ to exit application", "5 channels hidden"); the caller places and times it. */
@Composable
fun InfoBar(text: AnnotatedString, modifier: Modifier = Modifier) = Text(text, fontSize = 14.sp, color = Color.White,
    modifier = modifier.background(Color(0xCC1A1C24), RoundedCornerShape(20.dp)).padding(horizontal = 20.dp, vertical = 9.dp))

@Composable
fun InfoBar(text: String, modifier: Modifier = Modifier) = InfoBar(AnnotatedString(text), modifier)

/**
 * Text cut to [maxLines] that, when it's longer, scrolls slowly down to its end and back, pausing at each end, so a long
 * programme description can be read in the guide's header without being cut off.
 */
@androidx.compose.runtime.Composable
fun ScrollingText(text: String, maxLines: Int, fontSize: androidx.compose.ui.unit.TextUnit, lineHeight: androidx.compose.ui.unit.TextUnit,
                  color: androidx.compose.ui.graphics.Color, modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    val scroll = androidx.compose.foundation.rememberScrollState()
    val maxHeight = with(androidx.compose.ui.platform.LocalDensity.current) { (lineHeight * maxLines).toDp() }
    val pause = LocalDescScrollMs.current
    androidx.compose.runtime.LaunchedEffect(text, scroll.maxValue, pause) {
        scroll.scrollTo(0)
        val px = scroll.maxValue
        if (px <= 0) return@LaunchedEffect
        val ms = (px * SCROLL_MS_PER_PX).toInt()
        while (true) {
            kotlinx.coroutines.delay(pause)
            scroll.animateScrollTo(px, androidx.compose.animation.core.tween(ms, easing = androidx.compose.animation.core.LinearEasing))
            kotlinx.coroutines.delay(pause)
            scroll.animateScrollTo(0, androidx.compose.animation.core.tween(600))
        }
    }
    androidx.compose.foundation.layout.Box(modifier.heightIn(max = maxHeight).clipToBounds().verticalScroll(scroll, enabled = false)) {
        androidx.tv.material3.Text(text, fontSize = fontSize, lineHeight = lineHeight, color = color)
    }
}

private const val SCROLL_MS_PER_PX = 25f

/** Appearance › Hide the menu until it's used: faded out (still focusable, so Up/Left reaches it) until it has focus. */
@Composable
fun Modifier.autoHide(on: Boolean, shown: Boolean): Modifier {
    val a by androidx.compose.animation.core.animateFloatAsState(if (!on || shown) 1f else 0f, label = "autoHide")
    return Modifier.graphicsLayer { alpha = a }.then(this)
}
