package org.imdtv.iptvtv.ui.vod

import org.imdtv.iptvtv.ui.live.marquee
import org.imdtv.iptvtv.ui.live.railSide

import org.imdtv.iptvtv.ui.onTouchTap
import org.imdtv.iptvtv.ui.live.railFocusTrap
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.R
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.ui.theme.themeBackground

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.player.nextEpisode
import org.imdtv.iptvtv.player.resumeAt
import org.imdtv.iptvtv.ui.ContextMenu
import org.imdtv.iptvtv.ui.onLongOk
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.keepsFocus
import org.imdtv.iptvtv.ui.duration
import org.imdtv.iptvtv.ui.live.RailCategory
import org.imdtv.iptvtv.ui.live.SectionRowBox
import org.imdtv.iptvtv.ui.live.otherPlaylistItems
import org.imdtv.iptvtv.ui.live.railTitle
import org.imdtv.iptvtv.ui.live.toggled

private val leftKey: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft }

/**
 * Left on a row's first poster: opens the categories. Celestial Q: a tap goes to its menu and a hold opens the categories,
 * as in its guide (user, 15 Dec).
 */
@Composable
private fun rememberRailLeft(openRail: () -> Unit): (androidx.compose.ui.input.key.KeyEvent) -> Boolean {
    val q = org.imdtv.iptvtv.ui.theme.LocalTheme.current.id == org.imdtv.iptvtv.data.settings.ThemeId.CELESTIAL_Q
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val held = remember { booleanArrayOf(false) }
    return { e ->
        if (!q) { if (leftKey(e)) { openRail(); true } else false }
        else if (e.key != Key.DirectionLeft) false
        else {
            when {
                e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 -> held[0] = false
                e.type == KeyEventType.KeyDown -> if (!held[0]) { held[0] = true; openRail() }
                else -> if (!held[0]) focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Left)
            }
            true
        }
    }
}

/** Movies/Series home (mockup 02 screen 1): backdrop + hero for the focused item, rows per category, ← opens the rail. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
/** [twoRows]: Appearance › Movies & Series rows = 2 rows (smaller posters). [onUsePlaylist]: a category of another
 *  playlist was picked in the rail; switch to that playlist. */
fun VodHomeScreen(vm: VodViewModel, nav: @Composable () -> Unit, settings: org.imdtv.iptvtv.data.settings.AppSettings, pingMs: Int?,
                  onOpen: (VodItem) -> Unit, twoRows: Boolean = false, onUsePlaylist: (CategoryEntity) -> Unit = {}) {
    val kind by vm.kind.collectAsState()
    val cats by vm.categories.collectAsState()
    val favs by vm.favourites.collectAsState()
    val gridCat by vm.gridCategory.collectAsState()
    val grid by vm.grid.collectAsState()
    val allOneList by vm.allOneList.collectAsState()
    val focused by vm.focused.collectAsState()
    val details by vm.details.collectAsState()
    val query by vm.query.collectAsState()
    val matches by vm.matches.collectAsState()
    val others by vm.otherPlaylists.collectAsState()
    val addonRows by vm.addonRows.collectAsState()
    val addonFound by vm.addonMatches.collectAsState()
    val addonSearching by vm.addonSearching.collectAsState()
    var railOpen by remember { mutableStateOf(false) }
    // An add-on catalog or genre picked in the categories panel (null: All, or a playlist category).
    val pick by vm.addonPick.collectAsState()
    val pickKey = pick?.encode()
    val addonGroups by vm.addonGroups.collectAsState()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val firstItem = remember { FocusRequester() }
    val railFocus = remember { FocusRequester() }
    var refocus by remember { mutableStateOf(0) }
    // Rows load asynchronously, so the first poster grabs focus itself once it exists (per tab / grid).
    val wantFirst = remember(kind, gridCat?.id, pickKey) { mutableStateOf(true) }
    // Back from a title: its row/grid scrolled back and the title focused, not the first poster (#55).
    // Coming back from another tab or playback: the last poster focused here (same tab and category), if still there.
    var back by remember(kind, gridCat?.id, pickKey) { mutableStateOf((vm.reopen ?: vm.lastSeen)?.takeIf { it.kind == kind && it.gridId == gridCat?.id && pick == null }) }
    // Fresh per tab / category (grid ↔ rows starts at the top, as before); only Back from a title restores a position.
    val rowsState = remember(kind, gridCat?.id, pickKey) { androidx.compose.foundation.lazy.LazyListState(back?.listIndex ?: 0, back?.listOffset ?: 0) }
    val gridState = remember(kind, gridCat?.id, pickKey) { androidx.compose.foundation.lazy.grid.LazyGridState(back?.listIndex ?: 0, back?.listOffset ?: 0) }
    fun at(row: Any?, index: Int, rows: Boolean) =
        if (rows) VodViewModel.Reopen(kind, null, row, index, rowsState.firstVisibleItemIndex, rowsState.firstVisibleItemScrollOffset)
        else VodViewModel.Reopen(kind, gridCat?.id, null, index, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
    fun opened(row: Any?, index: Int, rows: Boolean) { vm.reopen = at(row, index, rows) }
    /** A poster got focus: where to come back to from another tab or playback. */
    fun seen(row: Any?, index: Int, rows: Boolean) { vm.lastSeen = at(row, index, rows) }

    // A new tab or category: the hero starts from its first title (Back from a title or another tab keeps the last).
    LaunchedEffect(kind, gridCat?.id, pickKey) {
        val scope = Triple(kind, gridCat?.id, pickKey)
        if (vm.heroScope != scope) { vm.heroScope = scope; vm.focused.value = null }
    }
    // Celestial Q: its column shows the categories; closing them with Left/Back goes to its menu.
    val qCats = org.imdtv.iptvtv.ui.celestialq.LocalQCategories.current
    var toMenu by remember { mutableStateOf(false) }
    LaunchedEffect(qCats?.openRail) { if (qCats?.openRail == true) { qCats.openRail = false; railOpen = true } }
    LaunchedEffect(refocus, railOpen, gridCat?.id, kind) {
        // A few frames: in Celestial Q the list (or the menu again) is drawn by the column, a frame or two later.
        for (i in 0 until 5) {
            withFrameNanos { }
            if (runCatching { if (railOpen) railFocus.requestFocus() else if (toMenu && qCats != null) qCats.menuFocus.requestFocus() else firstItem.requestFocus() }.isSuccess) break
        }
        toMenu = false
    }
    // Rows can move while away (Continue watching appears after playing), so the opened row is found by its key.
    LaunchedEffect(back) {
        val b = back?.takeIf { it.row != null && wantFirst.value } ?: return@LaunchedEffect
        val keys = buildList<Any> { if (favs.isNotEmpty()) add("fav"); cats.forEach { add(it.category.id) }; others.forEach { o -> o.categories.forEach { add("o${it.first.id}") } } }
        val at = keys.indexOf(b.row)
        if (at < 0) { back = null; vm.reopen = null; vm.lastSeen = null; withFrameNanos { }; runCatching { firstItem.requestFocus() } } else rowsState.scrollToItem(at)
    }
    val claim: @Composable () -> Unit = {
        LaunchedEffect(Unit) { if (wantFirst.value) { withFrameNanos { }; runCatching { firstItem.requestFocus(); wantFirst.value = false; vm.reopen = null } } }
    }

    // --- The hero: never empty ---
    // The focused poster; with focus on the menu, the search bar or the category tag, the last one focused here, else the
    // first title of the first row (the first search result while searching).
    var firstShown by remember(kind, gridCat?.id, pickKey) { mutableStateOf<VodItem?>(null) }
    val found = matches?.let { local -> local + addonFound.orEmpty().filter { a -> local.none { it.id == a.id } } }
    val heroItem = if (found != null) focused?.takeIf { f -> found.any { it.id == f.id } } ?: found.firstOrNull()
        else focused ?: if (gridCat != null) grid.firstOrNull() else firstShown
    // Rests a moment before it changes (a fast scroll loads nothing), then fades from one title to the next.
    var shownHero by remember { mutableStateOf(heroItem) }
    LaunchedEffect(heroItem?.id) { if (heroItem?.id != shownHero?.id) { delay(HERO_SETTLE_MS); shownHero = heroItem } }
    LaunchedEffect(shownHero?.id) { shownHero?.let { vm.loadDetail(it) } }
    // Nothing to show at all (no playlist rows, no add-on catalogs), once loading has had a moment.
    val updating = vm.updating.collectAsState().value
    val settled by produceState(false, kind) { delay(EMPTY_AFTER_MS); value = true }
    val empty = settled && !updating && found == null && gridCat == null && pick == null && favs.isEmpty() && cats.isEmpty() && others.isEmpty() && addonRows.isEmpty()

    val tagFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    /** Down from the category tag: the hero's title, else the first poster. */
    val heroReq = remember { FocusRequester() }
    // Up from the first row: back to whichever of the two on the category row was focused last.
    var searchLast by remember { mutableStateOf(false) }
    val links = RowLinks(heroItem?.id, heroReq, if (searchLast) searchFocus else tagFocus)
    /** Down from the category row: the hero's title, else the first poster. */
    val downToRows: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { k ->
        if (k.type != androidx.compose.ui.input.key.KeyEventType.KeyDown || k.key != androidx.compose.ui.input.key.Key.DirectionDown) false
        else { if (runCatching { heroReq.requestFocus() }.isFailure) runCatching { firstItem.requestFocus() }; true }
    }
    val container = (androidx.compose.ui.platform.LocalContext.current.applicationContext as org.imdtv.iptvtv.IptvApp).container

    Box(Modifier.fillMaxSize().themeBackground(LocalTheme.current.colors.vodBg)) {
        // The hero window (Home's): the title's backdrop, else its poster, faded into the background left and below.
        val bpRepo = LocalBetterPosters.current
        val onBpError: ((String) -> Unit)? = remember(bpRepo) { bpRepo?.let { r -> { url: String -> r.markImageFailed(url) } } }
        val heroBackdrop = shownHero?.let { h -> details[h.detailKey]?.backdrop }
        val heroFallbackPoster = rememberPreferredPoster(shownHero, enabled = heroBackdrop == null)
        val art = shownHero?.let { h ->
            (heroBackdrop ?: heroFallbackPoster).let { img ->
                org.imdtv.iptvtv.ui.HeroArt(
                    key = "vod/${h.id}/$img",
                    image = img,
                    channel = null,
                    name = null,
                    title = null,
                    fallbackImage = if (heroBackdrop == null) h.poster else null,
                    onPrimaryImageError = if (heroBackdrop == null) onBpError else null,
                )
            }
        }
        org.imdtv.iptvtv.ui.HeroMediaWindow(art, settings.logoOrder, container.playerManager, video = false, modifier = Modifier.align(Alignment.TopEnd))
        // Home's and the TV guide's top bar: branding logo, the menu, the time on its own at the right.
        org.imdtv.iptvtv.ui.live.AppTopBar(settings, nav, pingMs)
        LaunchedEffect(kind) { vm.warmSearch(); vm.refreshResume() }
        val heroModifier = Modifier.padding(start = org.imdtv.iptvtv.ui.screenStartPadding, top = HERO_TEXT_TOP).width(500.dp).heightIn(max = TAG_TOP - HERO_TEXT_TOP - 6.dp)
        when {
            found?.isEmpty() == true -> Text(stringResource(if (addonSearching) R.string.vod_searching_addons else R.string.vod_no_matches), fontSize = 20.sp, color = Color.White,
                modifier = heroModifier.padding(top = 24.dp).testTag("vodNoResults"))
            empty -> Text(stringResource(if (kind == Kind.MOVIE) R.string.vod_empty_movies else R.string.vod_empty_series), fontSize = 20.sp, color = Color.White,
                modifier = heroModifier.padding(top = 24.dp).testTag("vodEmpty"))
            else -> androidx.compose.animation.Crossfade(shownHero, heroModifier, animationSpec = androidx.compose.animation.core.tween(250), label = "vodHero") { h ->
                if (h != null) VodHeroText(h, details[h.detailKey], vm, settings.heroTitleScale) else HeroPlaceholder()
            }
        }
        // Category ◀ All Movies: above the first row, on the start line. OK (or Left from a row's first poster) opens the categories.
        Row(Modifier.padding(start = org.imdtv.iptvtv.ui.screenStartPadding, top = TAG_TOP), verticalAlignment = Alignment.CenterVertically) {
            FocusBox(onClick = { railOpen = true }, onFocused = { searchLast = false }, modifier = Modifier.focusRequester(tagFocus)
                .onPreviewKeyEvent(downToRows).onTouchTap { railOpen = true }.testTag("vodCategoryTag")) { f -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.vod_category), fontSize = 11.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(end = 4.dp))
                Text(stringResource(R.string.vod_category_pill, pick?.label ?: gridCat?.name ?: stringResource(if (kind == Kind.MOVIE) R.string.vod_all_movies else R.string.vod_all_series)), fontSize = 11.sp,
                    color = if (f) Color.Black else Color.White, fontWeight = FontWeight.Medium,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (f) Color.White else Color(0x1AFFFFFF)).padding(horizontal = 8.dp, vertical = 3.dp))
            } }
            // The in-category search, beside the tag in its style; it searches what the rows/grid show. Left goes back to the
            // tag, Right opens the categories (nothing else is to its right), Down to the rows, OK types.
            org.imdtv.iptvtv.ui.search.SearchBar(query, { vm.query.value = it },
                gridCat?.name?.let { stringResource(R.string.vod_search_in, it) } ?: stringResource(if (kind == Kind.MOVIE) R.string.vod_search_bar_movies else R.string.vod_search_bar_shows),
                Modifier.padding(start = 20.dp).widthIn(min = 170.dp, max = 420.dp)
                    .onFocusChanged { if (it.hasFocus) searchLast = true }.onPreviewKeyEvent(downToRows).testTag("vodSearch"),
                background = Color(0x1AFFFFFF), corner = 10.dp, textSp = 11f,
                padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 3.dp), fieldFocus = searchFocus,
                onSide = { if (it > 0) railOpen = true else focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Left) })
            if (updating) {
                org.imdtv.iptvtv.ui.Spinner(size = 14.dp, modifier = Modifier.padding(start = 12.dp))
                Text(stringResource(if (kind == Kind.MOVIE) R.string.vod_updating_movies else R.string.vod_updating_series), fontSize = 11.sp, color = Color.White,
                    modifier = Modifier.padding(start = 6.dp))
            }
        }

        val openRail = { railOpen = true }
        val railLeft = rememberRailLeft(openRail)
        val rowToTop = with(androidx.compose.ui.platform.LocalDensity.current) { remember { rowToTop(6.dp.toPx()) } }
        Box(Modifier.padding(start = org.imdtv.iptvtv.ui.screenStartPadding, top = ROWS_TOP).fillMaxSize()) {
            // The playlists' matches, then the add-ons' (their search catalogs answer a moment later).
            if (found != null) {
                if (found.isNotEmpty()) androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowToTop) { LazyVerticalGrid(GridCells.Fixed(7), verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, top = 6.dp, end = 42.dp, bottom = 20.dp),
                    modifier = Modifier.fillMaxSize().offset(x = (-8).dp)) {
                    // Back from detail refocuses the opened match (the screen's first-item focus lands here).
                    val home = found.indexOfFirst { it.id == focused?.id }.coerceAtLeast(0)
                    itemsIndexed(found, key = { _, it -> it.id }) { i, item ->
                        Poster(item, Modifier.then(if (i == home) Modifier.focusRequester(firstItem) else Modifier).linked(item, i < 7, links).onPreviewKeyEvent { if (i % 7 == 0 && leftKey(it)) { openRail(); true } else false }, onFocused = { vm.focused.value = item }, onClick = { onOpen(item) })
                    }
                } }
            } else if (gridCat != null || allOneList) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowToTop) { LazyVerticalGrid(GridCells.Fixed(7), verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, top = 6.dp, end = 42.dp, bottom = 20.dp),
                    state = gridState, modifier = Modifier.fillMaxSize().offset(x = (-8).dp)) {
                    val home = back?.index?.takeIf { it < grid.size } ?: 0
                    itemsIndexed(grid, key = { _, it -> it.id }) { i, item ->
                        if (i == home) claim()
                        Poster(item, Modifier.then(if (i == home) Modifier.focusRequester(firstItem) else Modifier).linked(item, i < 7, links)
                            .onPreviewKeyEvent { if (i % 7 == 0 && leftKey(it)) { openRail(); true } else false },
                            onFocused = { vm.focused.value = item; seen(null, i, rows = false) }, onClick = { opened(null, i, rows = false); onOpen(item) })
                    }
                } }
            } else if (pick is AddonPick.Catalog) {
                // One add-on catalog as a grid, paging (skip=) as it's scrolled; its first title is the hero's.
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowToTop) {
                    AddonGrid(pick as AddonPick.Catalog, vm, firstItem, claim, openRail, links, onFirst = { firstShown = it }, onOpen = onOpen)
                }
            } else if (pick is AddonPick.Genre) {
                // A genre: a row per catalog that takes it (of one add-on, or of all of them).
                val poster = if (twoRows) 90.dp else 165.dp
                val gap = if (twoRows) 8.dp else 18.dp
                val density = androidx.compose.ui.platform.LocalDensity.current
                val rowSpec = remember(density) { with(density) { rowToTop((ROW_TITLE + 12.dp).toPx()) } }
                val sideways = remember(density) { with(density) { rowToTop(8.dp.toPx()) } }
                val rows = (pick as AddonPick.Genre).rows
                BoxWithConstraints(Modifier.fillMaxSize()) { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowSpec) {
                    LazyColumn(Modifier.fillMaxSize(), state = rowsState, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = (maxHeight - rowHeight(poster, gap)).coerceAtLeast(0.dp))) {
                        itemsIndexed(rows, key = { _, r -> r.key }) { i, r ->
                            AddonPosterRow(r, vm, firstItem.takeIf { i == 0 }, onOpen, openRail, claim, poster, gap, sideways, links, i == 0, { firstShown = it })
                        }
                    }
                } }
            } else {
                // The focused row scrolls to the top, whole: the TV pivot left the row above half showing under the hero.
                // Bottom padding lets the last row reach the top too. Along a row, the focused poster comes to rest on
                // the screen's start line (as Home's rows).
                val poster = if (twoRows) 90.dp else 165.dp
                val gap = if (twoRows) 8.dp else 18.dp
                val density = androidx.compose.ui.platform.LocalDensity.current
                val rowSpec = remember(density) { with(density) { rowToTop((ROW_TITLE + 12.dp).toPx()) } }
                val sideways = remember(density) { with(density) { rowToTop(8.dp.toPx()) } }
                /** The first row reports its first title (the hero's default) and leads Up to the category tag. */
                val firstKey: Any? = when { favs.isNotEmpty() -> "fav"; cats.isNotEmpty() -> cats.first().category.id; others.any { it.categories.isNotEmpty() } -> "o${others.first { it.categories.isNotEmpty() }.categories.first().first.id}"
                    else -> addonRows.firstOrNull()?.let { "a${it.key}" } }
                val onFirst: (VodItem?) -> Unit = { firstShown = it }
                BoxWithConstraints(Modifier.fillMaxSize()) { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowSpec) {
                LazyColumn(Modifier.fillMaxSize(), state = rowsState, contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    bottom = (maxHeight - rowHeight(poster, gap)).coerceAtLeast(0.dp))) {
                    if (favs.isNotEmpty()) item(key = "fav") {
                        PosterRow(stringResource(R.string.vod_favourites_row), favs, firstItem.takeIf { back == null }, vm, onOpen, openRail, claim, poster = poster, gap = gap, sideways = sideways,
                            back = back?.takeIf { it.row == "fav" }?.index?.let { it to firstItem }, onOpened = { opened("fav", it, rows = true) },
                            links = links, first = firstKey == "fav", onFirst = onFirst, onSeen = { seen("fav", it, rows = true) })
                    }
                    itemsIndexed(cats, key = { _, c -> c.category.id }) { i, rc ->
                        val cont = rc.category.id == VodViewModel.CONTINUE_ID
                        val items by if (cont) vm.continueWatching.collectAsState()
                            else produceState<List<VodItem>?>(null, kind, rc.category.id, rc.count, updating, settings.vodSort) {
                                value = vm.inCategory(kind, rc.category.id)
                            }
                        val rows by vm.progress.collectAsState()
                        PosterRow(rc.category.name.ifEmpty { stringResource(R.string.vod_uncategorised) }, items, firstItem.takeIf { back == null && i == 0 && favs.isEmpty() }, vm, onOpen, openRail, claim,
                            progress = { if (cont) progressFraction(it, rows) else null }, poster = poster, gap = gap, sideways = sideways,
                            back = back?.takeIf { it.row == rc.category.id }?.index?.let { it to firstItem }, onOpened = { opened(rc.category.id, it, rows = true) },
                            links = links, first = firstKey == rc.category.id, onFirst = onFirst, onSeen = { seen(rc.category.id, it, rows = true) })
                    }
                    // All covers every playlist in use: the other playlists' categories follow, "Plex (Home) › Films".
                    others.forEach { o ->
                        items(o.categories, key = { "o${it.first.id}" }) { (cat, count) ->
                            val items by produceState<List<VodItem>?>(null, kind, cat.id, count, updating, settings.vodSort) {
                                value = vm.inCategory(kind, cat.id)
                            }
                            PosterRow("${o.provider.railTitle()} › ${cat.name.ifEmpty { stringResource(R.string.vod_uncategorised) }}", items, firstItem.takeIf { back == null && favs.isEmpty() && cats.isEmpty() && o === others.first() && cat == o.categories.first().first },
                                vm, onOpen, openRail, claim, poster = poster, gap = gap, sideways = sideways,
                                back = back?.takeIf { it.row == "o${cat.id}" }?.index?.let { it to firstItem }, onOpened = { opened("o${cat.id}", it, rows = true) },
                                links = links, first = firstKey == "o${cat.id}", onFirst = onFirst, onSeen = { seen("o${cat.id}", it, rows = true) })
                        }
                    }
                    // Stremio add-ons (Settings › Addons): each catalog a row, "Cinemeta – Popular", in add-on order.
                    itemsIndexed(addonRows, key = { _, r -> "a${r.key}" }) { i, r ->
                        AddonPosterRow(r, vm, firstItem.takeIf { i == 0 && favs.isEmpty() && cats.isEmpty() && others.isEmpty() }, onOpen, openRail, claim, poster, gap, sideways,
                            links, firstKey == "a${r.key}", onFirst)
                    }
                } } }
            }
        }
        var lockMenu by remember { mutableStateOf<CategoryEntity?>(null) }
        lockMenu?.let { cat -> org.imdtv.iptvtv.ui.ContextMenu(cat.name, listOf(
            stringResource(if (cat.parentalLock) R.string.live_menu_parental_off else R.string.live_menu_parental_on) to { vm.setParentalLock(cat, !cat.parentalLock); lockMenu = null })) { lockMenu = null } }
        val expanded by vm.expandedPlaylists.collectAsState()
        val activeTitle = vm.activeProvider.collectAsState().value?.railTitle()
        val rail = @Composable { inColumn: Boolean ->
            VodRail(cats, gridCat?.id.takeIf { pick == null }, railFocus, onLongPress = { c -> if (vm.parentalOn.value) lockMenu = c },
                onPick = { vm.pickAddon(null); vm.gridCategory.value = it; vm.lastSeen = null; railOpen = false },
                addonGroups = addonGroups, pick = pick, addonExpanded = vm.expandedAddon.collectAsState().value,
                onToggleAddon = { k -> vm.expandedAddon.value = vm.expandedAddon.value.let { if (k in it) it - k else it + k } },
                onPreviewAddon = { vm.pickAddon(it); vm.lastSeen = null }, onPickAddon = { vm.pickAddon(it); vm.lastSeen = null; railOpen = false },
                // Celestial Q: Left/Back fold the list back into the menu, as in its guide.
                onClose = { if (inColumn) toMenu = true; railOpen = false; refocus++ },
                others = others, expanded = expanded,
                onToggle = { id -> vm.expandedPlaylists.value = vm.expandedPlaylists.value.toggled(id) },
                onPickOther = { cat -> if (vm.openOther(cat)) onUsePlaylist(cat); railOpen = false },
                activeTitle = activeTitle, inColumn = inColumn)
        }
        if (qCats != null) {
            val heading = stringResource(if (kind == org.imdtv.iptvtv.data.model.Kind.SERIES) R.string.live_tab_series else R.string.live_tab_movies)
            androidx.compose.runtime.SideEffect {
                qCats.content = if (railOpen) { _ -> rail(true) } else null
                qCats.heading = heading
                qCats.onClose = { toMenu = true; railOpen = false; refocus++ }
            }
            androidx.compose.runtime.DisposableEffect(qCats) { onDispose { qCats.content = null } }
        } else if (railOpen) rail(false)
    }
}

private const val PLACEHOLDERS = 6

/** Top of the hero's text, the category tag and the rows (960×540 dp: the same at 720p and 1080p). */
private val HERO_TEXT_TOP = 70.dp
private val TAG_TOP = 232.dp
private val ROWS_TOP = 260.dp
/** The hero waits this long on a title before changing (a fast scroll loads nothing). */
private const val HERO_SETTLE_MS = 280L
/** No rows at all this long after opening (and no update running): the empty message. */
private const val EMPTY_AFTER_MS = 1_500L

/** What every poster needs to know: the hero's title (Down from the category tag goes to it) and the tag (Up from the first row). */
private class RowLinks(val heroId: Long?, val heroReq: FocusRequester, val tag: FocusRequester)

/** [item] is the hero's title: Down from the category tag lands on it. [first] row: Up goes to the category tag. */
private fun Modifier.linked(item: VodItem?, first: Boolean, links: RowLinks?): Modifier = if (links == null) this else this
    .then(if (item != null && item.id == links.heroId) Modifier.focusRequester(links.heroReq) else Modifier)
    // Up asks for it outright: a focusProperties redirect to the search bar's text field didn't move focus.
    .then(if (first) Modifier.onPreviewKeyEvent { k ->
        if (k.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && k.key == androidx.compose.ui.input.key.Key.DirectionUp) runCatching { links.tag.requestFocus() }.isSuccess else false
    } else Modifier)

/** The hero's text for a title: title, plot (2 lines), year · runtime or seasons · rating · genres, the picture's size as a badge. */
@Composable
private fun VodHeroText(item: VodItem, d: VodDetail?, vm: VodViewModel, titleScale: Float) {
    val seasons = d?.episodes?.map { it.season }?.distinct()?.size?.takeIf { it > 0 }
    val meta = listOfNotNull(
        item.year?.toString(),
        if (item.kind == Kind.MOVIE) d?.durationSecs?.takeIf { it > 0 }?.let { duration(it * 1000L) }
            else seasons?.let { androidx.compose.ui.res.pluralStringResource(R.plurals.vod_seasons, it, it) },
        item.rating?.takeIf { it > 0 }?.let { "★ ${"%.1f".format(it)}" },
        d?.genre?.replace(", ", " · "),
    ).joinToString("  ·  ")
    val badge = (d?.height ?: vm.learnedHeight(item))?.let { org.imdtv.iptvtv.player.resolutionLabel(it) }
    org.imdtv.iptvtv.ui.HeroText(item.name, d?.plot, meta, listOfNotNull(badge), titleScale, 2, Modifier, titleTag = "vodHeroTitle")
}

/** While the first row loads: soft shapes where the hero's text will be (no blank gap, nothing moves when it arrives). */
@Composable
private fun HeroPlaceholder() {
    val c = Color.White.copy(alpha = .08f)
    Column(Modifier.testTag("vodHeroPlaceholder")) {
        Box(Modifier.size(260.dp, 26.dp).clip(RoundedCornerShape(6.dp)).background(c))
        Box(Modifier.padding(top = 10.dp).size(440.dp, 12.dp).clip(RoundedCornerShape(4.dp)).background(c))
        Box(Modifier.padding(top = 8.dp).size(360.dp, 12.dp).clip(RoundedCornerShape(4.dp)).background(c))
        Box(Modifier.padding(top = 12.dp).size(170.dp, 10.dp).clip(RoundedCornerShape(4.dp)).background(c))
    }
}

/** Poster grids put the focused row at the top, whole; Android TV's default pivot left half a row above it. [padPx]: room for the focus scale. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun rowToTop(padPx: Float) = org.imdtv.iptvtv.ui.restAtStart(padPx)

private val ROW_TITLE = 18.dp
/** Title + gap + the LazyRow's 6dp focus padding top and bottom + poster with its 3dp frame + [gap] below. */
private fun rowHeight(poster: androidx.compose.ui.unit.Dp, gap: androidx.compose.ui.unit.Dp) = ROW_TITLE + 6.dp + 12.dp + poster + 6.dp + gap

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PosterRow(title: String, items: List<VodItem>?, focus: FocusRequester?, vm: VodViewModel, onOpen: (VodItem) -> Unit, openRail: () -> Unit, claim: @Composable () -> Unit,
                      progress: (VodItem) -> Float? = { null }, poster: androidx.compose.ui.unit.Dp = 165.dp, gap: androidx.compose.ui.unit.Dp = 18.dp,
                      sideways: androidx.compose.foundation.gestures.BringIntoViewSpec,
                      /** A poster at this index got focus (an add-on row loads its next page near the end). */ onFocusIndex: ((Int) -> Unit)? = null,
                      back: Pair<Int, FocusRequester>? = null, onOpened: (Int) -> Unit = {},
                      links: RowLinks? = null, first: Boolean = false, onFirst: (VodItem?) -> Unit = {}, onSeen: (Int) -> Unit = {}) {
    // [back]: the poster opened before (#55) takes the screen's first focus, with the row scrolled to it.
    val target = (back?.first ?: 0).let { if (items != null) it.coerceAtMost(items.lastIndex.coerceAtLeast(0)) else it }
    val req = back?.second ?: focus
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState(target)
    // A row still loading has only placeholders: scroll to the opened poster once its titles are in.
    if (back != null) LaunchedEffect(items != null) { if (items != null) rowState.scrollToItem(target) }
    // The first row's first title is the hero's when nothing has been focused yet.
    if (first) LaunchedEffect(items?.firstOrNull()?.id) { onFirst(items?.firstOrNull()) }
    Column(Modifier.padding(bottom = gap)) {
        // Fixed line height: the column's scroll-to-top offset counts on it ([ROW_TITLE]).
        Text(title, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.height(ROW_TITLE))
        Spacer(Modifier.height(6.dp))
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides sideways) {
        // Padding leaves room for the focused poster's 1.06× scale and outline, which a LazyRow would clip.
        LazyRow(horizontalArrangement = Arrangement.spacedBy(11.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, end = 50.dp, top = 6.dp, bottom = 6.dp),
            state = rowState, modifier = Modifier.padding(start = 0.dp).offset(x = (-8).dp)) {
            // While loading (null) the row shows focusable placeholders: an empty row has nothing to focus, so a fast
            // Down made the focus search lay out every remaining row in one key event (ANR). Keyed by position so the
            // placeholder that has focus becomes the real poster in the same slot and keeps it.
            itemsIndexed(items ?: List(PLACEHOLDERS) { null }, key = { i, _ -> i }) { i, item ->
                if (i == target && req != null) claim()
                Poster(item, Modifier.then(if (i == target && req != null) Modifier.focusRequester(req) else Modifier).linked(item, first, links)
                    .onPreviewKeyEvent { if (i == 0 && leftKey(it)) { openRail(); true } else false },
                    progress = item?.let(progress), height = poster, onFocused = { item?.let { vm.focused.value = it; onSeen(i) }; onFocusIndex?.invoke(i) }, onClick = { item?.let { onOpened(i); onOpen(it) } })
            }
        }
        }
    }
}

/**
 * A Stremio add-on catalog as a row: its first page, then the next (`skip=`) as focus nears the end. Its requests run
 * in the row's scope, so scrolling it away or leaving the screen cancels them. A catalog with nothing shows no row.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun AddonPosterRow(row: VodViewModel.AddonRow, vm: VodViewModel, focus: FocusRequester?, onOpen: (VodItem) -> Unit, openRail: () -> Unit,
                           claim: @Composable () -> Unit, poster: androidx.compose.ui.unit.Dp, gap: androidx.compose.ui.unit.Dp,
                           sideways: androidx.compose.foundation.gestures.BringIntoViewSpec, links: RowLinks? = null, first: Boolean = false, onFirst: (VodItem?) -> Unit = {}) {
    var items by remember(row.key) { mutableStateOf<List<VodItem>?>(null) }
    var loadingMore by remember(row.key) { mutableStateOf(false) }
    var done by remember(row.key) { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var failed by remember(row.key) { mutableStateOf(false) }
    LaunchedEffect(row.key) {
        val page = vm.addonPageOrNull(row, 0)
        if (page == null) { failed = true; return@LaunchedEffect }
        items = page
        done = page.isEmpty() || !row.catalog.skip
    }
    // An add-on that doesn't answer: its row says so (the others carry on).
    if (failed) {
        Column(Modifier.padding(bottom = gap)) {
            Text(row.title, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.height(ROW_TITLE))
            Text(stringResource(R.string.vod_addon_failed), fontSize = 13.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(top = 6.dp).testTag("vodAddonRowFailed"))
        }
        return
    }
    if (items?.isEmpty() == true) return
    PosterRow(row.title, items, focus, vm, onOpen, openRail, claim, poster = poster, gap = gap, sideways = sideways, links = links, first = first, onFirst = onFirst, onFocusIndex = { i ->
        val list = items
        if (list != null && !done && !loadingMore && i >= list.size - ADDON_PREFETCH) {
            loadingMore = true
            scope.launch {
                try {
                    val more = vm.addonPageOrNull(row, list.size)?.filter { m -> list.none { it.id == m.id } }
                    if (more.isNullOrEmpty()) done = true else items = list + more
                } finally { loadingMore = false }
            }
        }
    })
}

/** An add-on row asks for its next page when focus is this many posters from its end. */
private const val ADDON_PREFETCH = 6

/** [item] null = a placeholder card while its row loads. */
@Composable
/** [progress] 0–1 draws a watched-so-far bar along the bottom. */
fun Poster(item: VodItem?, modifier: Modifier = Modifier, caption: Boolean = false, progress: Float? = null,
           height: androidx.compose.ui.unit.Dp = 165.dp, onFocused: () -> Unit, onClick: () -> Unit) {
    val width = height * 2 / 3
    FocusBox(onClick = onClick, onFocused = onFocused, modifier = modifier) { f -> Column(Modifier.width(width + 6.dp)) {
        // A placeholder that already has focus becomes this item without a focus change: report it now.
        if (f && item != null) LaunchedEffect(item.detailKey) { onFocused() }
        Box(
            Modifier.graphicsLayer { val s = if (f) 1.06f else 1f; scaleX = s; scaleY = s }
                .border(2.dp, if (f) Color.White else Color.Transparent, RoundedCornerShape(8.dp)).padding(3.dp)
                .size(width, height).clip(RoundedCornerShape(6.dp)).background(LocalTheme.current.colors.vodCard),
            contentAlignment = Alignment.BottomStart,
        ) {
            if (item != null) {
                Text(item.name, fontSize = 11.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 3, modifier = Modifier.padding(7.dp))
                VodPosterImage(item, item.name, Modifier.fillMaxSize())
                if (progress != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color(0x66FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(LocalTheme.current.colors.accent))
                }
            }
        }
        if (caption && item != null) Text(item.name, fontSize = 12.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, lineHeight = 15.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 3.dp, top = 6.dp))
    } }
}

@Composable
fun Backdrop(url: String?, fallbackUrl: String? = null, onPrimaryError: ((String) -> Unit)? = null) {
    var primaryFailed by remember(url) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
        Box(Modifier.size(700.dp, 410.dp)) {
            if (fallbackUrl != null && (url == null || url != fallbackUrl)) {
                AsyncImage(fallbackUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (url != null && !primaryFailed) {
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = {
                        if (fallbackUrl != null && url != fallbackUrl) {
                            primaryFailed = true
                            onPrimaryError?.invoke(url)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to LocalTheme.current.colors.vodBg, .22f to LocalTheme.current.colors.vodBg.copy(alpha = .85f), .6f to LocalTheme.current.colors.vodBg.copy(alpha = .2f), 1f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.45f to Color.Transparent, .75f to LocalTheme.current.colors.vodBg.copy(alpha = .6f), 1f to LocalTheme.current.colors.vodBg)))
        }
    }
}

@Composable
private fun Meta(item: VodItem, d: VodDetail?, extra: String? = null, resolution: String? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 11.dp)) {
        item.year?.let { Text(it.toString(), fontSize = 12.sp, color = Color(0xFFDDDDDD)) }
        extra?.let { Text(it, fontSize = 12.sp, color = Color(0xFFDDDDDD)) }
        resolution?.let { Text(it, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
            modifier = Modifier.border(1.dp, Color(0xB3FFFFFF), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp)) }
        d?.durationSecs?.takeIf { it > 0 }?.let { Text(duration(it * 1000L), fontSize = 12.sp, color = Color(0xFFDDDDDD)) }
        item.rating?.takeIf { it > 0 }?.let { Text("★ ${"%.1f".format(it)}", fontSize = 12.sp, color = LocalTheme.current.colors.accent) }
        d?.genre?.let { Text(it.replace(", ", " · "), fontSize = 12.sp, color = Color(0xFFDDDDDD), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun Hero(item: VodItem, d: VodDetail?, modifier: Modifier, extra: String? = null, titleLines: Int = 2, resolution: String? = null) {
    Column(modifier) {
        Text(item.name, fontSize = 40.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, lineHeight = 42.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = titleLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("vodDetailTitle"))
        Meta(item, d, extra, resolution)
        d?.plot?.let {
            Text(it, fontSize = 12.5.sp, lineHeight = 18.sp, color = Color(0xFFD6D6D6), maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 10.dp))
        }
    }
}

/**
 * All and Continue watching (every playlist's) on top; then this playlist as a section header ([activeTitle], OK opens
 * or closes it) with its categories under it, then the other playlists' sections.
 */
@Composable
private fun VodRail(cats: List<RailCategory>, selectedId: Long?, focus: FocusRequester, onLongPress: (CategoryEntity) -> Unit, onPick: (CategoryEntity?) -> Unit, onClose: () -> Unit,
                    others: List<org.imdtv.iptvtv.data.repo.OtherPlaylist>, expanded: Set<Long>, onToggle: (Long) -> Unit, onPickOther: (CategoryEntity) -> Unit,
                    activeTitle: String?, /** Celestial Q: in its left column, under the column's own heading. */ inColumn: Boolean = false,
                    /** The add-on groups (Settings › Addons order): their catalogs and genres; [addonExpanded]: toggled sections. */
                    addonGroups: List<AddonGroup> = emptyList(), pick: AddonPick? = null, addonExpanded: Set<String> = emptySet(),
                    onToggleAddon: (String) -> Unit = {}, onPreviewAddon: (AddonPick) -> Unit = {}, onPickAddon: (AddonPick) -> Unit = {}) {
    var open by remember { mutableStateOf(true) }
    val (lead, own) = (listOf<RailCategory?>(null) + cats).partition { it == null || it.category.id == VodViewModel.CONTINUE_ID }
    fun key(rc: RailCategory?) = "v${rc?.category?.id ?: -1L}"
    val shownOwn = if (open || activeTitle == null) own else emptyList()
    // Hold Up/Down jumps by section: the top rows, this playlist, then each other playlist, as on the Live rail.
    // The add-on part: per add-on its catalogs (open) and a Genres list (closed); then every genre of every add-on.
    val addonItems = remember(addonGroups, addonExpanded) { addonRailItems(addonGroups, addonExpanded) }
    val keys = remember(cats, others, expanded, open, activeTitle, addonItems) {
        lead.map(::key) + listOfNotNull(activeTitle?.let { "pa" }) + shownOwn.map(::key) + org.imdtv.iptvtv.ui.live.otherPlaylistKeys(others, expanded) + addonItems.map { it.key }
    }
    val starts = remember(keys) { keys.indices.filter { it == 0 || keys[it].startsWith("p") } }
    val selectedKey = pick?.let { p -> addonItems.firstOrNull { it.pick?.encode() == p.encode() }?.key } ?: "v${selectedId ?: -1L}".takeIf { it in keys } ?: "v-1"
    val state = rememberLazyListState(keys.indexOf(selectedKey).coerceAtLeast(0))
    // Celestial Q's column: hold Right jumps down as well (as the guide's list there).
    val both = inColumn && org.imdtv.iptvtv.ui.LocalRailHoldJump.current
    val railKeys = org.imdtv.iptvtv.ui.live.rememberRailKeys(state, keys, starts, both)
    val sides = org.imdtv.iptvtv.ui.LocalRailHoldSides.current || both
    Column(
        Modifier.fillMaxHeight().width(if (inColumn) org.imdtv.iptvtv.ui.celestialq.QCOL - 22.dp else 260.dp).railFocusTrap(trapUp = !inColumn)
            .then(if (inColumn) Modifier else Modifier.shadow(30.dp).background(Color(0xF515171D)).padding(horizontal = 20.dp, vertical = 35.dp))
            .then(if (inColumn) Modifier else Modifier.keepsFocus()) // as the Live panel: Up on the first row doesn't reach the top menu with the panel open
            .onPreviewKeyEvent { e -> if (railKeys.onKey(e)) true else if (e.type == KeyEventType.KeyDown && e.key == Key.Back || e.railSide(Key.DirectionLeft, sides)) { onClose(); true } else false },
    ) {
        railKeys.Anchor()
        if (!inColumn) Text(stringResource(R.string.vod_categories_header), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = LocalTheme.current.colors.muted, letterSpacing = 2.sp, modifier = Modifier.padding(bottom = 12.dp))
        if (others.isNotEmpty() && org.imdtv.iptvtv.ui.LocalRailHoldJump.current && org.imdtv.iptvtv.ui.LocalRailHoldSides.current) Text(stringResource(R.string.live_rail_jump_hint_sides), fontSize = 11.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(bottom = 8.dp))
        @Composable
        fun CatRow(rc: RailCategory?, nested: Boolean) {
            val rowKey = key(rc)
            // Right picks, as on the Live rail; unhandled it moved focus behind the rail and left the rail open.
            FocusBox(onClick = { onPick(rc?.category) }, modifier = (if (rowKey == selectedKey) Modifier.focusRequester(focus) else Modifier).then(railKeys.track(rowKey))
                .then(rc?.category?.takeIf { it.id != VodViewModel.CONTINUE_ID }?.let { c -> Modifier.onLongOk { onLongPress(c) } } ?: Modifier)
                .onPreviewKeyEvent { e -> if (e.railSide(Key.DirectionRight, sides)) { onPick(rc?.category); true } else false }) { f ->
                val active = f || railKeys.scrollingKey == rowKey
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(if (active) Color.White else Color.Transparent)
                    .padding(start = if (nested) 25.dp else 11.dp, end = 11.dp, top = 8.dp, bottom = 8.dp)) {
                    val fg = if (active) Color.Black else Color.White
                    Text(rc?.category?.name?.ifEmpty { stringResource(R.string.vod_uncategorised) } ?: stringResource(R.string.vod_all), fontSize = 14.sp, color = fg, maxLines = 1,
                        overflow = if (f) TextOverflow.Clip else TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).then(if (f) Modifier.marquee(3) else Modifier)) // bounded, as the Live rail (#36)
                    rc?.let { Text(it.count.toString(), fontSize = 11.sp, color = if (active) fg else LocalTheme.current.colors.muted) }
                }
            }
        }
        LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(lead, key = ::key) { CatRow(it, nested = false) }
            if (activeTitle != null) item(key = "pa") {
                Box(railKeys.track("pa")) { SectionRowBox(activeTitle, if (open) "⌃" else "⌄", true, false, { open = !open }, Color.White, Color.Black, highlighted = railKeys.scrollingKey == "pa") }
            }
            items(shownOwn, key = ::key) { CatRow(it, nested = activeTitle != null) }
            otherPlaylistItems(others, expanded, onToggle, onPickOther, railKeys::track, railKeys.scrollingKey) { title, trailing, header, nested, highlighted, onClick ->
                SectionRowBox(title, trailing, header, nested, onClick, Color.White, Color.Black, highlighted = highlighted)
            }
            items(addonItems, key = { it.key }) { item ->
                val p = item.pick
                val isScrollHit = railKeys.scrollingKey == item.key
                if (p == null && item.header) Box(railKeys.track(item.key)) {
                    SectionRowBox(item.title ?: stringResource(item.titleRes), if (item.open) "⌃" else "⌄", true, false, { onToggleAddon(item.toggle!!) }, Color.White, Color.Black, highlighted = isScrollHit)
                } else if (p == null) AddonToggleRow(item.title ?: stringResource(item.titleRes), item.open, item.depth, railKeys.track(item.key), highlighted = isScrollHit) { onToggleAddon(item.toggle!!) }
                else AddonRailRow(item, p, item.key == selectedKey, focus, railKeys.track(item.key), onPreviewAddon, onPickAddon, highlighted = isScrollHit, scrolling = railKeys.isScrolling)
            }
        }
    }
}

/** A line of the panel's add-on part: a section ([toggle]: what OK opens or closes) or a choice ([pick]). */
private class AddonRailItem(val key: String, val title: String?, val titleRes: Int = 0, val pick: AddonPick? = null, val header: Boolean = false,
                            val toggle: String? = null, val open: Boolean = false, val depth: Int = 1)

/**
 * The add-on part's lines, as opened ([expanded]: sections toggled from how they start). Per add-on (open): each catalog
 * (a catalog that needs a genre isn't a choice itself), and under it its own Genres (closed); then "Genres (all sources)".
 */
private fun addonRailItems(groups: List<AddonGroup>, expanded: Set<String>): List<AddonRailItem> = buildList {
    groups.forEachIndexed { gi, g ->
        val gk = "pag$gi:${g.key}"
        val groupOpen = gk !in expanded // add-on groups start open
        add(AddonRailItem(gk, g.addon.name, header = true, toggle = gk, open = groupOpen))
        if (!groupOpen) return@forEachIndexed
        g.catalogs.forEach { c ->
            val whole = AddonPick.catalog(g, c)
            val genresKey = "gg$gi:${c.key}"
            val genresOpen = genresKey in expanded // genre lists start closed
            if (whole != null) add(AddonRailItem("xc$gi:${c.key}", c.name, pick = whole))
            if (c.genres.isNotEmpty()) {
                // "Popular › Genres", or for a catalog that only lists by genre, its name.
                add(AddonRailItem(genresKey, if (whole == null) c.name else null, R.string.vod_genres, toggle = genresKey, open = genresOpen, depth = if (whole == null) 1 else 2))
                if (genresOpen) c.genres.forEach { genre -> AddonPick.catalog(g, c, genre)?.let { add(AddonRailItem("xg$gi:${c.key}:$genre", genre, pick = it, depth = if (whole == null) 2 else 3)) } }
            }
        }
    }
    val all = allGenres(groups)
    if (all.isNotEmpty()) {
        val open = "pgall" in expanded
        add(AddonRailItem("pgall", null, R.string.vod_genres_all, header = true, toggle = "pgall", open = open))
        if (open) all.forEach { genre -> AddonPick.allGenre(groups, genre)?.let { add(AddonRailItem("xa:$genre", genre, pick = it)) } }
    }
}

/**
 * A catalog or genre in the panel. Resting on it a moment shows it behind the panel (as the TV guide's panel previews a
 * category; moving on cancels it, and its loads with it); OK or Right picks it and closes the panel.
 */
@Composable
private fun AddonRailRow(item: AddonRailItem, pick: AddonPick, selected: Boolean, focus: FocusRequester, track: Modifier,
                         onPreview: (AddonPick) -> Unit, onPick: (AddonPick) -> Unit, highlighted: Boolean = false, scrolling: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    if (focused && !scrolling) LaunchedEffect(pick.encode()) { delay(PANEL_PREVIEW_MS); onPreview(pick) }
    FocusBox(onClick = { onPick(pick) }, onFocused = { focused = true }, modifier = (if (selected) Modifier.focusRequester(focus) else Modifier).then(track)
        .onFocusChanged { if (!it.isFocused) focused = false }
        .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight) { onPick(pick); true } else false }) { f ->
        val active = f || highlighted
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(if (active) Color.White else Color.Transparent)
            .padding(start = (11 + 14 * item.depth).dp, end = 11.dp, top = 8.dp, bottom = 8.dp)) {
            Text(item.title.orEmpty(), fontSize = 14.sp, color = if (active) Color.Black else Color.White, maxLines = 1,
                overflow = if (f) TextOverflow.Clip else TextOverflow.Ellipsis, modifier = Modifier.weight(1f).then(if (f) Modifier.marquee(3) else Modifier))
        }
    }
}

/** A catalog's Genres (or a catalog that only lists by genre): OK or Right opens or closes its list; indented under its catalog. */
@Composable
private fun AddonToggleRow(title: String, open: Boolean, depth: Int, track: Modifier, highlighted: Boolean = false, onToggle: () -> Unit) {
    FocusBox(onClick = onToggle, modifier = track.onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight) { onToggle(); true } else false }) { f ->
        val active = f || highlighted
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(if (active) Color.White else Color.Transparent)
            .padding(start = (11 + 14 * depth).dp, end = 11.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val fg = if (active) Color.Black else Color.White
            Text(title, fontSize = 14.sp, color = fg.copy(alpha = if (depth > 1) .8f else 1f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(if (open) "⌃" else "⌄", fontSize = 14.sp, color = fg)
        }
    }
}

/** How long the panel rests on an add-on choice before showing it behind (a quick scroll past loads nothing). */
private const val PANEL_PREVIEW_MS = 450L

/**
 * One add-on catalog as a poster grid: its first page, then the next (`skip=`) as focus nears the end. "Couldn't load"
 * when the add-on doesn't answer. Its requests run in this composable: another choice or leaving cancels them.
 */
@Composable
private fun AddonGrid(pick: AddonPick.Catalog, vm: VodViewModel, firstItem: FocusRequester, claim: @Composable () -> Unit, openRail: () -> Unit,
                      links: RowLinks, onFirst: (VodItem?) -> Unit, onOpen: (VodItem) -> Unit) {
    val row = remember(pick) { VodViewModel.AddonRow(pick.encode(), pick.label, pick.addon, pick.catalog, pick.genre) }
    var items by remember(pick) { mutableStateOf<List<VodItem>?>(null) }
    var failed by remember(pick) { mutableStateOf(false) }
    var done by remember(pick) { mutableStateOf(false) }
    var loadingMore by remember(pick) { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(pick) {
        val page = vm.addonPageOrNull(row, 0)
        if (page == null) failed = true else { items = page; done = page.isEmpty() || !pick.catalog.skip }
    }
    LaunchedEffect(items?.firstOrNull()?.id) { onFirst(items?.firstOrNull()) }
    val list = items
    when {
        failed -> Text(stringResource(R.string.vod_addon_failed), fontSize = 15.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.testTag("vodAddonFailed"))
        list == null -> Text(stringResource(R.string.live_looking), fontSize = 15.sp, color = LocalTheme.current.colors.muted)
        list.isEmpty() -> Text(stringResource(R.string.vod_addon_empty), fontSize = 15.sp, color = LocalTheme.current.colors.muted)
        else -> LazyVerticalGrid(GridCells.Fixed(7), verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, top = 6.dp, end = 42.dp, bottom = 20.dp),
            modifier = Modifier.fillMaxSize().offset(x = (-8).dp).testTag("vodAddonGrid")) {
            itemsIndexed(list, key = { _, it -> it.id }) { i, item ->
                if (i == 0) claim()
                Poster(item, Modifier.then(if (i == 0) Modifier.focusRequester(firstItem) else Modifier).linked(item, i < 7, links)
                    .onPreviewKeyEvent { if (i % 7 == 0 && leftKey(it)) { openRail(); true } else false },
                    onFocused = {
                        vm.focused.value = item
                        // Near the end: the next page (skip = what's here).
                        if (!done && !loadingMore && i >= list.size - ADDON_GRID_PREFETCH) {
                            loadingMore = true
                            scope.launch {
                                try {
                                    val more = vm.addonPageOrNull(row, list.size)?.filter { m -> list.none { it.id == m.id } }
                                    if (more.isNullOrEmpty()) done = true else items = list + more
                                } finally { loadingMore = false }
                            }
                        }
                    }, onClick = { onOpen(item) })
            }
        }
    }
}

/** The grid asks for its next page when focus is this many posters (two lines) from its end. */
private const val ADDON_GRID_PREFETCH = 14

/** Play / Resume is one button whose label changes: swapping it for another once the details load drops its focus onto Favourite. */
@Composable
internal fun PlayButtons(label: String, focus: FocusRequester, onFromStart: (() -> Unit)?, /** Hold OK: the add-on title's source list. */ onHold: (() -> Unit)? = null, onPlay: () -> Unit) {
    val held = remember { BooleanArray(1) }
    Btn(label, Modifier.focusRequester(focus).then(if (onHold == null) Modifier else Modifier.onPreviewKeyEvent { e ->
        val ok = e.key == androidx.compose.ui.input.key.Key.DirectionCenter || e.key == androidx.compose.ui.input.key.Key.Enter || e.key == androidx.compose.ui.input.key.Key.NumPadEnter
        when {
            !ok -> false
            e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 1 -> { held[0] = true; onHold(); true }
            e.type == androidx.compose.ui.input.key.KeyEventType.KeyUp && held[0] -> { held[0] = false; true } // the hold's release isn't a press
            else -> held[0]
        }
    }), onPlay)
    if (onFromStart != null) Btn(stringResource(R.string.vod_btn_from_start), onClick = onFromStart)
}

@Composable
internal fun Btn(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FocusBox(onClick = onClick, modifier = modifier) { f ->
        Text(
            text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (f) Color.Black else Color.White,
            modifier = Modifier.graphicsLayer { val s = if (f) 1.05f else 1f; scaleX = s; scaleY = s }
                .clip(RoundedCornerShape(6.dp)).background(if (f) Color.White else Color(0x1FFFFFFF))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/** Movie detail (mockup 02 screen 3) and series detail with season tabs and episode cards (screen 2). */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
fun VodDetailScreen(vm: VodViewModel, item: VodItem, onPlay: (url: String, title: String, episode: String, startMs: Long) -> Unit, onOpen: (VodItem) -> Unit) {
    val details by vm.details.collectAsState()
    val favs by vm.favourites.collectAsState()
    val rows by vm.progress.collectAsState()
    val d = details[item.detailKey]
    val context = androidx.compose.ui.platform.LocalContext.current
    fun episodeTitle(ep: Episode) = context.getString(R.string.vod_episode_title, item.name, ep.season, ep.number)
    val play = remember { FocusRequester() }
    LaunchedEffect(item.id) { vm.loadDetail(item); withFrameNanos { }; runCatching { play.requestFocus() } }
    // Leaving the page stops a stream list still asking the add-ons.
    androidx.compose.runtime.DisposableEffect(item.id) { onDispose { vm.cancelStreams(); vm.stopPrefetch(item) } }
    StreamPicker(vm) // the page's own, as it always was (MainActivity draws it only over the other screens)
    // An add-on title (Settings › Addons) belongs to no playlist: no favourite or watched mark to keep.
    // With Settings › Movies & Series › Favourites for add-on titles on, they get them too (kept apart from the playlists').
    val own = !item.isAddon || vm.addonFavouritesOn.collectAsState().value
    val fav = favs.any { it.id == item.id }
    vm.learnedHeights.collectAsState().value // recompose when a height is learned
    val resolution = (d?.height ?: vm.learnedHeight(item))?.let { org.imdtv.iptvtv.player.resolutionLabel(it) }

    Box(Modifier.fillMaxSize().themeBackground(LocalTheme.current.colors.vodBg)) {
        val bpRepo = LocalBetterPosters.current
        val fallbackPoster = rememberPreferredPoster(item, enabled = d?.backdrop == null)
        Backdrop(
            url = d?.backdrop ?: fallbackPoster,
            fallbackUrl = if (d?.backdrop == null) item.poster else null,
            onPrimaryError = { failedUrl -> bpRepo?.markImageFailed(failedUrl) },
        )
        if (item.kind == Kind.MOVIE) {
            Column(Modifier.padding(start = org.imdtv.iptvtv.ui.screenStartPadding, top = 55.dp).width(430.dp)) {
                Hero(item, d, Modifier, resolution = resolution)
                listOfNotNull(d?.director?.let { stringResource(R.string.vod_director, it) }, d?.cast?.let { stringResource(R.string.vod_cast, it) }).takeIf { it.isNotEmpty() }?.let {
                    Text(it.joinToString("  ·  "), fontSize = 10.5.sp, color = LocalTheme.current.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 9.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp).wrapContentWidth(Alignment.Start, unbounded = true)) { // four buttons may run past the column
                    val row = rows.find { it.kind == item.kind && it.itemId == item.id && it.episode == "" }
                    val at = resumeAt(row)
                    // Find sources before you press Play (add-on titles): the movie's are looked up now.
                    LaunchedEffect(item.id) { vm.prefetchSources(item, item.streamUrl) }
                    PlayButtons(if (at > 0) stringResource(R.string.vod_btn_resume_from, duration(at)) else stringResource(R.string.vod_btn_play), play,
                        onFromStart = if (at > 0) ({ item.streamUrl?.let { onPlay(it, item.name, "", 0) } }) else null,
                        onHold = { vm.listNextPlay(); item.streamUrl?.let { onPlay(it, item.name, "", at) } }) { item.streamUrl?.let { onPlay(it, item.name, "", at) } }
                    if (own) Btn(stringResource(if (fav) R.string.vod_btn_favourited else R.string.vod_btn_favourite)) { vm.toggleFavourite(item) }
                    if (own) Btn(stringResource(if (row?.completed == true) R.string.vod_btn_watched else R.string.vod_btn_mark_watched)) { vm.setWatched(item, row?.completed != true) }
                }
            }
            // A playlist movie: the rest of its category. An add-on movie (movies only): suggestions from the add-ons,
            // asked once the details are in (null = loading: placeholder cards). Nothing to show hides the row.
            val more: List<VodItem>? = when {
                item.isAddon -> produceState<List<VodItem>?>(null, item.id) { vm.detailNow(item); value = vm.moreLikeThis(item) }.value
                item.categoryId != null -> produceState<List<VodItem>?>(null, item.id) { value = vm.inCategory(item.categoryId).filter { it.id != item.id } }.value
                else -> emptyList()
            }
            // Keyed: from one movie to the next the row starts at its first card again.
            if (more == null || more.isNotEmpty()) androidx.compose.runtime.key(item.id) { MoreLikeThisRow(more, play, onOpen, Modifier.align(Alignment.BottomStart).padding(bottom = 14.dp)) }
        } else {
            val eps = d?.episodes.orEmpty()
            val seasons = eps.map { it.season }.distinct().sorted()
            var season by remember(item.id) { mutableStateOf<Int?>(null) }
            val seriesRows = rows.filter { it.kind == item.kind && it.itemId == item.id }
            val next = nextEpisode(eps, seriesRows)
            val sel = season ?: next?.episode?.season ?: seasons.firstOrNull()
            var menuFor by remember(item.id) { mutableStateOf<Episode?>(null) }
            Column(Modifier.padding(start = org.imdtv.iptvtv.ui.screenStartPadding, top = 55.dp).width(430.dp)) {
                Hero(item, d, Modifier, extra = seasons.size.takeIf { it > 0 }?.let { androidx.compose.ui.res.pluralStringResource(R.plurals.vod_seasons, it, it) }, resolution = resolution)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp).wrapContentWidth(Alignment.Start, unbounded = true)) { // four buttons may run past the column
                    val ne = next?.episode
                    val ntitle = ne?.let { episodeTitle(it) }
                    // Find sources before you press Play: the episode Play points to.
                    LaunchedEffect(item.id, ne?.streamUrl) { ne?.let { vm.prefetchSources(item, it.streamUrl) } }
                    PlayButtons(when {
                        ne == null -> stringResource(R.string.vod_btn_play)
                        next.resume -> stringResource(R.string.vod_btn_resume_episode, ne.season, ne.number)
                        else -> stringResource(R.string.vod_btn_play_episode, ne.season, ne.number)
                    }, play, onFromStart = if (ne != null && next.resume) ({ onPlay(ne.streamUrl, ntitle!!, ne.remoteId, 0) }) else null,
                        onHold = { if (ne != null) { vm.listNextPlay(); onPlay(ne.streamUrl, ntitle!!, ne.remoteId, if (next.resume) next.startMs else 0) } }) {
                        if (ne != null) onPlay(ne.streamUrl, ntitle!!, ne.remoteId, if (next.resume) next.startMs else 0)
                    }
                    if (own) Btn(stringResource(if (fav) R.string.vod_btn_favourited else R.string.vod_btn_favourite)) { vm.toggleFavourite(item) }
                    if (own && ne != null) Btn(stringResource(R.string.vod_btn_mark_episode_watched, ne.number)) { vm.setWatched(item, true, ne.remoteId) }
                }
            }
            // The rows' left space is their content padding (not a margin), so a focused card's zoom and frame show in full
            // at the first card too, and it lines up with the title above; the focused card rests there as the row scrolls.
            val rowStart = org.imdtv.iptvtv.ui.screenStartPadding
            val restSpec = with(androidx.compose.ui.platform.LocalDensity.current) { remember(this) { org.imdtv.iptvtv.ui.restAtStart(rowStart.toPx()) } }
            Column(Modifier.padding(top = 300.dp)) {
                if (d == null) Text(stringResource(R.string.vod_loading_episodes), fontSize = 12.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(start = rowStart))
                // Scrolls (#73): in a plain Row the chips past the edge were squeezed to a sliver, whose tall wrapped text pushed the episodes off the screen.
                val seasonState = androidx.compose.foundation.lazy.rememberLazyListState()
                val selFocus = remember { FocusRequester() }
                // Up from an episode and Down from Play land on the season shown, not the nearest chip (focusing one picks it).
                LaunchedEffect(seasons, season == null, next?.episode?.season) { if (season == null && sel != null) seasonState.scrollToItem(seasons.indexOf(sel).coerceAtLeast(0)) }
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides restSpec) {
                LazyRow(state = seasonState, horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = rowStart, end = rowStart),
                    modifier = Modifier.padding(bottom = 5.dp).focusProperties { enter = { selFocus } }.focusGroup()) {
                    items(seasons, key = { it }) { s ->
                        FocusBox(onClick = { season = s }, onFocused = { season = s }, modifier = if (s == sel) Modifier.focusRequester(selFocus) else Modifier) { f ->
                            Text(stringResource(R.string.vod_season_tab, s), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                                color = if (s == sel) Color.Black else LocalTheme.current.colors.muted,
                                modifier = Modifier.border(1.5.dp, if (f) Color.White else Color.Transparent, RoundedCornerShape(17.dp)).padding(2.dp)
                                    .clip(RoundedCornerShape(15.dp)).background(if (s == sel) Color.White else Color(0x14FFFFFF))
                                    .padding(horizontal = 13.dp, vertical = 5.dp))
                        }
                    }
                }
                // Room above and below for the zoomed card (it doesn't reach the season pills or the text under it).
                LazyRow(horizontalArrangement = Arrangement.spacedBy(13.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = rowStart, end = rowStart, top = org.imdtv.iptvtv.ui.CardZoomRoom, bottom = org.imdtv.iptvtv.ui.CardZoomRoom)) {
                    items(eps.filter { it.season == sel }, key = { it.remoteId }) { ep ->
                        val r = seriesRows.find { it.episode == ep.remoteId }
                        FocusBox(onClick = { onPlay(ep.streamUrl, episodeTitle(ep), ep.remoteId, resumeAt(r)) },
                            modifier = Modifier.width(216.dp).then(if (own) Modifier.onLongOk { menuFor = ep } else Modifier)) { f ->
                            Column {
                                Box(
                                    Modifier.graphicsLayer { val s = if (f) 1.06f else 1f; scaleX = s; scaleY = s }
                                        .border(2.dp, if (f) Color.White else Color.Transparent, RoundedCornerShape(8.dp)).padding(3.dp)
                                        .size(210.dp, 118.dp).clip(RoundedCornerShape(6.dp)).background(LocalTheme.current.colors.vodCard),
                                ) {
                                    (ep.thumb ?: d?.backdrop)?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                                    Chip(stringResource(R.string.vod_episode_short, ep.number), Modifier.align(Alignment.BottomStart))
                                    ep.durationSecs?.takeIf { it > 0 }?.let { Chip(duration(it * 1000L), Modifier.align(Alignment.BottomEnd)) }
                                    if (r != null && !r.completed && r.durationMs > 0) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color(0x66FFFFFF))) {
                                        Box(Modifier.fillMaxHeight().fillMaxWidth((r.positionMs.toFloat() / r.durationMs).coerceIn(0f, 1f)).background(LocalTheme.current.colors.accent))
                                    }
                                    if (r?.completed == true) Chip("✓", Modifier.align(Alignment.TopEnd))
                                }
                                Text(ep.title, fontSize = 12.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, bottom = 3.dp))
                                ep.plot?.let { Text(it, fontSize = 9.5.sp, lineHeight = 13.sp, color = LocalTheme.current.colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                    }
                }
                }
            }
            menuFor?.let { ep ->
                val r = seriesRows.find { it.episode == ep.remoteId }
                val items = listOfNotNull<Pair<String, () -> Unit>>(
                    if (r != null && !r.completed && r.positionMs > 0) stringResource(R.string.vod_menu_play_from_start) to { menuFor = null; onPlay(ep.streamUrl, episodeTitle(ep), ep.remoteId, 0) } else null,
                    if (r?.completed == true) stringResource(R.string.vod_menu_mark_unwatched) to { menuFor = null; vm.setWatched(item, false, ep.remoteId) }
                    else stringResource(R.string.vod_btn_mark_watched) to { menuFor = null; vm.setWatched(item, true, ep.remoteId) },
                )
                ContextMenu(stringResource(R.string.vod_season_episode, ep.season, ep.number), items) { menuFor = null }
            }
        }
    }
}


/**
 * The details page's "More like this": portrait posters whose first card lines up with the title above (the row's
 * content padding, so a focused card's zoom and frame show in full), resting there as the row scrolls. Up goes back to
 * the Play button. [items] null: still loading (placeholder cards, which take no focus).
 */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun MoreLikeThisRow(items: List<VodItem>?, up: FocusRequester, onOpen: (VodItem) -> Unit, modifier: Modifier) {
    val start = org.imdtv.iptvtv.ui.screenStartPadding
    val spec = with(androidx.compose.ui.platform.LocalDensity.current) { remember(this) { org.imdtv.iptvtv.ui.restAtStart(start.toPx()) } }
    Column(modifier) {
        Text(stringResource(R.string.vod_more_like_this), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(start = start))
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides spec) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(11.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = start, end = start, top = org.imdtv.iptvtv.ui.CardZoomRoom, bottom = org.imdtv.iptvtv.ui.CardZoomRoom),
                modifier = Modifier.testTag("moreLikeThis").focusProperties { exit = { if (it == androidx.compose.ui.focus.FocusDirection.Up) up else FocusRequester.Default } }.focusGroup()) {
                if (items == null) items(6) {
                    Box(Modifier.padding(3.dp).size(110.dp, 165.dp).clip(RoundedCornerShape(6.dp)).background(LocalTheme.current.colors.vodCard))
                } else items(items, key = { it.id }) { m -> Poster(m, onFocused = {}, onClick = { onOpen(m) }) }
            }
        }
    }
}

@Composable
private fun Chip(text: String, modifier: Modifier) {
    Text(text, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.White,
        modifier = modifier.padding(7.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x99000000)).padding(horizontal = 5.dp, vertical = 1.5.dp))
}
