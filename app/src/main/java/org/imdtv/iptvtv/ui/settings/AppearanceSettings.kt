package org.imdtv.iptvtv.ui.settings

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import org.imdtv.iptvtv.data.settings.HERO_SCALES
import org.imdtv.iptvtv.data.settings.BRAND_SCALES
import org.imdtv.iptvtv.ui.theme.LocalTheme
import kotlinx.coroutines.delay
import coil.compose.AsyncImage
import androidx.tv.material3.Text
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import org.imdtv.iptvtv.R

import org.imdtv.iptvtv.data.settings.ThemeColour
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.imdtv.iptvtv.data.files.BrandLogo
import org.imdtv.iptvtv.data.files.canPickFile
import org.imdtv.iptvtv.data.files.pickFileIntent
import org.imdtv.iptvtv.ui.Field
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.DateFormat
import org.imdtv.iptvtv.data.settings.guideRowChoices
import org.imdtv.iptvtv.data.settings.HeaderSize
import org.imdtv.iptvtv.data.settings.PlayerClock
import org.imdtv.iptvtv.data.settings.DatePlace
import org.imdtv.iptvtv.data.settings.MenuDim
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.data.settings.TitleSize

private fun AppSettings.glass() = theme == ThemeId.CELESTIAL_GLASS
/** #86/#92: the themes that take Theme colour and mode (the others are their colours by design). */
private fun AppSettings.colourable() = glass() || theme == ThemeId.TV_FRIEND

/** Appearance › App: theme, its colour and mode, Date and time ›, Reset appearance. */
@Composable
fun AppearanceAppRows(vm: SettingsViewModel, first: FocusRequester, openers: Map<ChannelPage, FocusRequester>, onOpen: (ChannelPage) -> Unit) {
    val s by vm.settings.collectAsState()
    // Glass themes add two rows and padding: more than fits, so the page scrolls (as Live TV does).
    androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
    // Each theme keeps its own colour, mode, rows, header and fade (withTheme).
    SettingsHeading(R.string.set_h_theme, top = false)
    ChoiceRow(stringResource(R.string.set_a_theme), stringResource(R.string.set_a_theme_expl), ThemeId.entries, s.theme, { stringResource(it.labelRes) }, Modifier.focusRequester(first), default = AppSettings().theme,
        // NEW! on the new themes until each has been highlighted once (not picked): seen when focus lands on it.
        badge = { t -> if (t.isNew && t.name !in s.seenThemes) "NEW!" else null },
        onFocusOption = { t -> if (t.isNew && t.name !in s.seenThemes) vm.update { it.copy(seenThemes = it.seenThemes + t.name) } },
        preview = { t -> ThemePreview(t) },
        onPick = { t -> vm.update { it.withTheme(t) } })
    if (s.colourable()) {
        ChoiceRow(stringResource(R.string.set_a_theme_colour), stringResource(R.string.set_a_theme_colour_expl, stringResource(s.theme.labelRes)), ThemeColour.entries, s.themeColour, { stringResource(it.labelRes) }) { c -> vm.update { it.copy(themeColour = c) } }
        // #92: four hex colours; an empty one keeps the theme's own. Under their own row, folded until it's opened.
        var customOpen by remember { mutableStateOf(false) }
        if (s.themeColour == ThemeColour.CUSTOM) SettingRow(stringResource(R.string.set_a_colour_custom), stringResource(R.string.set_a_custom_colours_expl), if (customOpen) "▾" else "›") { customOpen = !customOpen }
        if (s.themeColour == ThemeColour.CUSTOM && customOpen) {
            val c = org.imdtv.iptvtv.data.settings.CustomColours.parse(s.customColours)
            listOf(R.string.set_a_custom_accent to c.accent, R.string.set_a_custom_background to c.background, R.string.set_a_custom_text to c.text,
                R.string.set_a_custom_accent_text to c.accentText).forEachIndexed { i, (label, v) ->
                val shown = v?.let { "#%06X".format(it and 0xFFFFFF) }
                EditRow(stringResource(label), stringResource(R.string.set_a_custom_colour_expl), shown ?: stringResource(R.string.set_a_colour_default), shown.orEmpty(), Modifier.padding(start = 24.dp)) { typed ->
                    val parsed = org.imdtv.iptvtv.data.settings.CustomColours.hex(typed)
                    if (typed.isBlank() || parsed != null) vm.update {
                        val now = org.imdtv.iptvtv.data.settings.CustomColours.parse(it.customColours)
                        it.copy(customColours = when (i) { 0 -> now.copy(accent = parsed); 1 -> now.copy(background = parsed); 2 -> now.copy(text = parsed); else -> now.copy(accentText = parsed) }.encode())
                    }
                }
            }
        }
        ChoiceRow(stringResource(R.string.set_a_theme_mode), stringResource(R.string.set_a_theme_mode_expl), listOf(false, true), s.themeDark, { if (it) stringResource(R.string.set_a_mode_dark) else stringResource(R.string.set_a_mode_light) }, default = AppSettings().themeDark, onPick = { d -> vm.update { it.copy(themeDark = d) } })
    }
    // Dim top menu (every screen with the menu), and how faint.
    SwitchRow(stringResource(R.string.set_d_dim_menu), stringResource(R.string.set_d_dim_menu_expl), s.dimTopMenu) { on -> vm.update { it.copy(dimTopMenu = on) } }
    if (s.dimTopMenu) ChoiceRow(stringResource(R.string.set_d_dim_level), stringResource(R.string.set_d_dim_level_expl), MenuDim.entries, s.menuDim, { stringResource(it.labelRes) },
        default = AppSettings().menuDim) { d -> vm.update { it.copy(menuDim = d) } }
    // TV Friend: its side menu can hide until used (this build's own themes keep the top bar, with Dim top menu above).
    if (s.theme == ThemeId.TV_FRIEND) SwitchRow(stringResource(R.string.set_a_auto_hide_menu), stringResource(R.string.set_a_auto_hide_menu_expl), s.autoHideMenu) { on -> vm.update { it.copy(autoHideMenu = on) } }
    // Not an AppSettings value: Android (13+) or AppLanguage keeps it, and the screen restarts in the new language.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val activity = remember(ctx) { generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().first() }
    ChoiceRow(stringResource(R.string.set_b_language), stringResource(R.string.set_b_language_expl), listOf("") + org.imdtv.iptvtv.ui.AppLanguage.TAGS,
        remember(activity) { org.imdtv.iptvtv.ui.AppLanguage.get(activity).substringBefore('-').substringBefore(',') },
        { if (it.isEmpty()) stringResource(R.string.set_b_system_default) else org.imdtv.iptvtv.ui.AppLanguage.nativeName(it) }, default = "") { tag ->
        org.imdtv.iptvtv.ui.AppLanguage.set(activity, tag)
    }
    val dt = ChannelPage.DATE_TIME
    SettingRow(stringResource(dt.titleRes), stringResource(dt.explanationRes), "›", Modifier.focusRequester(openers.getValue(dt))) { onOpen(dt) }
    SwitchRow(stringResource(R.string.set_b_show_ping), stringResource(R.string.set_b_show_ping_expl), s.showPing) { on -> vm.update { it.copy(showPing = on) } }
    var confirmReset by remember { mutableStateOf(false) }
    val resetNotice = stringResource(R.string.set_b_appearance_reset)
    SettingsHeading(R.string.set_h_reset)
    SettingRow(stringResource(R.string.set_a_reset_appearance), if (confirmReset) stringResource(R.string.set_a_reset_appearance_confirm) else stringResource(R.string.set_a_reset_appearance_expl), null) {
        if (confirmReset) { vm.update { it.resetAppearance() }; confirmReset = false; vm.notice.value = resetNotice } else confirmReset = true
    }
    }
}

/** Appearance › Live TV: guide rows, header size, preview fade (glass themes), multi-line names, title size. */
@Composable
fun AppearanceLiveRows(vm: SettingsViewModel, first: FocusRequester) {
    val s by vm.settings.collectAsState()
    val f = Modifier.focusRequester(first)
    // Scrolls: with the header sizes and Brand logo the page is taller than the screen, and focus only moves to rows it can show.
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    SettingsHeading(R.string.set_h_guide_layout, top = false)
    if (s.glass()) {
        val rowChoices = guideRowChoices(s.headerSize)
        ChoiceRow(stringResource(R.string.set_a_guide_rows), stringResource(R.string.set_a_guide_rows_expl), rowChoices, s.guideRows, { "$it" }, f, default = rowChoices.first()) { n -> vm.update { it.copy(guideRows = n) } }
        ChoiceRow(stringResource(R.string.set_a_header_size), stringResource(R.string.set_a_header_size_expl), HeaderSize.entries, s.headerSize, { stringResource(it.labelRes) }, default = AppSettings().headerSize) { h -> vm.update { it.withHeader(h) } }
        // (Preview fade is gone from here: the guide's window is Home's, always faded into the background.)
        HeroSizeRows(vm, s)
        BrandLogoRow(vm, s)
        SwitchRow(stringResource(R.string.set_a_rail_docked), stringResource(R.string.set_a_rail_docked_expl), s.railDocked) { on -> vm.update { it.copy(railDocked = on) } }
    }
    if (s.theme == ThemeId.TV_FRIEND) SwitchRow(stringResource(R.string.set_a_rail_docked), stringResource(R.string.set_a_rail_docked_expl), s.railDocked, f) { on -> vm.update { it.copy(railDocked = on) } }
    SwitchRow(stringResource(R.string.set_a_live_indicator), stringResource(R.string.set_a_live_indicator_expl), s.showLiveIndicator, if (s.glass() || s.theme == ThemeId.TV_FRIEND) Modifier else f) { on -> vm.update { it.copy(showLiveIndicator = on) } }
    SwitchRow(stringResource(R.string.set_d_hero_progress), stringResource(R.string.set_d_hero_progress_expl), s.heroProgress) { on -> vm.update { it.copy(heroProgress = on) } }
    SwitchRow(stringResource(R.string.set_a_multi_line), stringResource(R.string.set_a_multi_line_expl), s.multiLineGuide) { on -> vm.update { it.copy(multiLineGuide = on) } }
    SettingsHeading(R.string.set_h_channel_names)
    SwitchRow(stringResource(R.string.set_a_wide_names), stringResource(R.string.set_a_wide_names_expl), s.wideGuideNames) { on -> vm.update { it.copy(wideGuideNames = on) } }
    SwitchRow(stringResource(R.string.set_a_mark_playing), stringResource(R.string.set_a_mark_playing_expl), s.markPlaying) { on -> vm.update { it.copy(markPlaying = on) } }
    SettingsHeading(R.string.set_h_playlist_name)
    SwitchRow(stringResource(R.string.set_a_playlist_guide), stringResource(R.string.set_a_playlist_guide_expl), s.playlistInGuide) { on -> vm.update { it.copy(playlistInGuide = on) } }
    SwitchRow(stringResource(R.string.set_a_playlist_player), stringResource(R.string.set_a_playlist_player_expl), s.playlistInPlayer) { on -> vm.update { it.copy(playlistInPlayer = on) } }
    SettingsHeading(R.string.set_h_text)
    ChoiceRow(stringResource(R.string.set_a_title_size), stringResource(R.string.set_a_title_size_live_expl), TitleSize.entries, s.titleSize, { stringResource(it.labelRes) }, default = AppSettings().titleSize, onPick = { v -> vm.update { it.copy(titleSize = v) } })
    ChoiceRow(stringResource(R.string.set_a_logo_size), stringResource(R.string.set_a_logo_size_expl), org.imdtv.iptvtv.data.settings.LogoSize.entries, s.logoSize, { stringResource(it.labelRes) }, default = AppSettings().logoSize, onPick = { v -> vm.update { it.copy(logoSize = v) } })
    ChoiceRow(stringResource(R.string.set_a_epg_text_size), stringResource(R.string.set_a_epg_text_size_expl), org.imdtv.iptvtv.data.settings.EpgTextSize.entries, s.epgTextSize, { stringResource(it.labelRes) }, default = AppSettings().epgTextSize, onPick = { v -> vm.update { it.copy(epgTextSize = v) } })
    SwitchRow(stringResource(R.string.set_a_logo_bg), stringResource(R.string.set_a_logo_bg_expl), s.guideLogoBackground) { on -> vm.update { it.copy(guideLogoBackground = on) } }
    ChoiceRow(stringResource(R.string.set_a_corners), stringResource(R.string.set_a_corners_expl), org.imdtv.iptvtv.data.settings.CardCorners.entries, s.cardCorners, { stringResource(it.labelRes) }, default = AppSettings().cardCorners, onPick = { v -> vm.update { it.copy(cardCorners = v) } })
    ChoiceRow(stringResource(R.string.set_a_desc_scroll), stringResource(R.string.set_a_desc_scroll_expl), listOf(5, 3, 2), s.descScrollSec, { stringResource(R.string.set_a_desc_scroll_sec, it) }, default = AppSettings().descScrollSec, onPick = { v -> vm.update { it.copy(descScrollSec = v) } })
    }
}

/** Appearance › Movies & Series: rows, poster source and title size. */
@Composable
fun AppearanceVodRows(vm: SettingsViewModel, first: FocusRequester) {
    val s by vm.settings.collectAsState()
    ChoiceRow(stringResource(R.string.set_a_vod_rows), stringResource(R.string.set_a_vod_rows_expl), listOf(false, true), s.vodTwoRows, { if (it) stringResource(R.string.set_a_vod_rows_2) else stringResource(R.string.set_a_vod_rows_1) }, Modifier.focusRequester(first), default = AppSettings().vodTwoRows, onPick = { v -> vm.update { it.copy(vodTwoRows = v) } })
    ChoiceRow(stringResource(R.string.set_a_title_size), stringResource(R.string.set_a_title_size_vod_expl), TitleSize.entries, s.vodTitleSize, { stringResource(it.labelRes) }, default = AppSettings().vodTitleSize, onPick = { v -> vm.update { it.copy(vodTitleSize = v) } })
    PosterSourceSection(vm)
}

/** Settings › Appearance: Movie & Series Poster Source choice and live BetterPosters availability status. */
@Composable
fun PosterSourceSection(vm: SettingsViewModel) {
    val s by vm.settings.collectAsState()
    val status by vm.betterPostersStatus.collectAsState()
    val colors = LocalTheme.current.colors
    LaunchedEffect(Unit) { vm.refreshBetterPosters() }
    ChoiceRow(
        stringResource(R.string.set_a_poster_source),
        stringResource(R.string.set_a_poster_source_expl),
        org.imdtv.iptvtv.data.settings.PosterSource.entries,
        s.posterSource,
        { stringResource(it.labelRes) },
        Modifier.testTag("poster_source_row"),
        default = AppSettings().posterSource,
        onPick = { v -> vm.update { it.copy(posterSource = v) } },
    )
    val (statusRes, dotColor) = when (status) {
        org.imdtv.iptvtv.data.addons.BetterPostersStatus.DETECTED -> R.string.set_a_poster_status_detected to Color(0xFF4ADE80)
        org.imdtv.iptvtv.data.addons.BetterPostersStatus.NOT_INSTALLED -> R.string.set_a_poster_status_not_installed to Color(0xFFFBBF24)
        org.imdtv.iptvtv.data.addons.BetterPostersStatus.NOT_CONNECTED -> R.string.set_a_poster_status_not_connected to colors.muted
        org.imdtv.iptvtv.data.addons.BetterPostersStatus.CHECKING -> R.string.set_a_poster_status_checking to colors.accent
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(start = 14.dp, top = 2.dp, bottom = 6.dp).testTag("poster_source_status"),
    ) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(dotColor))
        Text(stringResource(statusRes), fontSize = 12.sp, color = colors.muted)
    }
}

/** Appearance › Date and time. */
@Composable
fun DateTimeRows(vm: SettingsViewModel, first: FocusRequester) {
    val s by vm.settings.collectAsState()
    SettingsHeading(R.string.set_h_clock, top = false)
    SwitchRow(stringResource(R.string.set_a_clock), stringResource(R.string.set_a_clock_expl), s.showDateTime, Modifier.focusRequester(first)) { on -> vm.update { it.copy(showDateTime = on) } }
    // Show date: Off / Under the time / In the Today cell (null = off; other screens show it beside the time either way).
    val place = s.datePlace.takeIf { s.showDate }
    ChoiceRow(stringResource(R.string.set_d_show_date), stringResource(R.string.set_d_show_date_expl), listOf(null, DatePlace.UNDER_TIME, DatePlace.TODAY_CELL), place,
        { stringResource(when (it) { null -> R.string.set_d_date_off; DatePlace.UNDER_TIME -> R.string.set_d_date_under; DatePlace.TODAY_CELL -> R.string.set_d_date_today }) },
        default = AppSettings().datePlace) { p -> vm.update { if (p == null) it.copy(showDate = false) else it.copy(showDate = true, datePlace = p) } }
    // Time format: Follow the TV (null) / 24-hour (true) / 12-hour (false).
    val format = s.clock24h.takeIf { !s.clockFollowsDevice }
    ChoiceRow(stringResource(R.string.set_d_time_format), stringResource(R.string.set_d_time_format_expl), listOf(null, true, false), format,
        { stringResource(when (it) { null -> R.string.set_d_time_device; true -> R.string.set_d_time_24; false -> R.string.set_d_time_12 }) }, default = null) { h ->
        vm.update { if (h == null) it.copy(clockFollowsDevice = true) else it.copy(clockFollowsDevice = false, clock24h = h) }
    }
    // #116: the 12-hour style only matters on a 12-hour clock.
    if (!s.clockFollowsDevice && !s.clock24h) SwitchRow(stringResource(R.string.set_a_clock_colon), stringResource(R.string.set_a_clock_colon_expl), s.clock12Colon) { on -> vm.update { it.copy(clock12Colon = on) } }
    // Each with today's date as the example: the codes alone mean little to most people.
    val today = java.time.LocalDate.now()
    SettingsHeading(R.string.set_h_date)
    ChoiceRow(stringResource(R.string.set_a_date_format), stringResource(R.string.set_a_date_format_expl), DateFormat.entries, s.dateFormat,
        // "dd/mm - 15/12 (Default)" (user, 15 Dec).
        { f -> f.code + " - " + java.time.format.DateTimeFormatter.ofPattern(f.pattern, org.imdtv.iptvtv.ui.namesLocale).format(today) }, default = AppSettings().dateFormat) { f ->
        vm.update { it.copy(dateFormat = f) }
    }
    SettingsHeading(R.string.set_h_full_screen)
    ChoiceRow(stringResource(R.string.set_a_player_clock), stringResource(R.string.set_a_player_clock_expl), PlayerClock.entries, s.playerClock, { stringResource(it.labelRes) }, default = AppSettings().playerClock) { c ->
        vm.update { it.copy(playerClock = c) }
    }
}

private const val IMAGE = "image/*"

/** "0.75×", "1×", "1.5×". */
internal fun scaleLabel(f: Float) = (if (f % 1f == 0f) f.toInt().toString() else f.toString()) + "×"

/** Header channel logo / Header title size and their reset (the guide header's top left). */
@Composable
private fun HeroSizeRows(vm: SettingsViewModel, s: AppSettings) {
    val d = AppSettings()
    ChoiceRow(stringResource(R.string.set_a_hero_logo_size), stringResource(R.string.set_a_hero_logo_size_expl), HERO_SCALES, s.heroLogoScale, { scaleLabel(it) }, default = d.heroLogoScale) { v -> vm.update { it.copy(heroLogoScale = v) } }
    ChoiceRow(stringResource(R.string.set_a_hero_title_size), stringResource(R.string.set_a_hero_title_size_expl), HERO_SCALES, s.heroTitleScale, { scaleLabel(it) }, default = d.heroTitleScale) { v -> vm.update { it.copy(heroTitleScale = v) } }
    // Greyed (still focusable, so the list scrolls past it) while both are at their default.
    SettingRow(stringResource(R.string.set_a_hero_reset), stringResource(R.string.set_a_hero_reset_expl), null,
        enabled = s.heroLogoScale != d.heroLogoScale || s.heroTitleScale != d.heroTitleScale) {
        vm.update { it.copy(heroLogoScale = d.heroLogoScale, heroTitleScale = d.heroTitleScale) }
    }
}

/**
 * Brand logo: a Logo image URL box (typed with the remote's on-screen keyboard), a preview of it, Apply and Reset to
 * default. Apply downloads it into app storage (BrandLogo); a failure says why and keeps the logo in use.
 * Choose from files shows only when an app can really take the request (canPickFile), so Android TV's "You don't have
 * an app that can do that" never appears.
 */
@Composable
private fun BrandLogoRow(vm: SettingsViewModel, s: AppSettings) {
    val context = LocalContext.current
    val colors = LocalTheme.current.colors
    val status by vm.brandStatus.collectAsState()
    var canPick by remember { mutableStateOf(canPickFile(context, IMAGE)) }
    var draft by remember(s.brandLogoUrl) { mutableStateOf(s.brandLogoUrl.orEmpty()) }
    val fieldFocus = remember { FocusRequester() }
    val applyFocus = remember { FocusRequester() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> r.data?.data?.let(vm::setBrandLogo) }
    val current = BrandLogo.existing(s.brandLogoPath)
    // The preview follows the box once typing pauses and the text is an address; until then it shows the logo in use.
    var previewUrl by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(draft) { delay(600); previewUrl = BrandLogo.validUrl(draft)?.toString() }
    var previewFailed by remember(previewUrl) { mutableStateOf(false) }
    val badUrl = stringResource(R.string.set_a_brand_logo_bad_url)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingRow(stringResource(R.string.set_a_brand_logo), stringResource(R.string.set_a_brand_logo_expl),
            if (current != null) stringResource(R.string.set_a_brand_logo_custom) else stringResource(R.string.set_a_brand_logo_default)) {
            runCatching { fieldFocus.requestFocus() }
        }
        // Size first: it applies to the default logo and a custom one alike, straight away.
        val d = AppSettings().brandLogoScale
        ChoiceRow(stringResource(R.string.set_a_brand_logo_size), stringResource(R.string.set_a_brand_logo_size_expl), BRAND_SCALES, s.brandLogoScale, { scaleLabel(it) }, default = d) { v ->
            vm.update { it.copy(brandLogoScale = v) }
        }
        SettingRow(stringResource(R.string.set_a_brand_logo_size_reset), stringResource(R.string.set_a_brand_logo_size_reset_expl), null, enabled = s.brandLogoScale != d) {
            vm.update { it.copy(brandLogoScale = d) }
        }
        Field(stringResource(R.string.set_a_brand_logo_url), draft, KeyboardType.Uri, modifier = Modifier.focusRequester(fieldFocus), openOnOk = true, next = applyFocus) { draft = it }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The guide's slot, on the guide's background: the same Fit and left alignment.
            Box(Modifier.size(200.dp, 48.dp).clip(RoundedCornerShape(8.dp)).background(Brush.linearGradient(colors.bg)).padding(horizontal = 8.dp, vertical = 6.dp)) {
                val m = Modifier.fillMaxSize()
                val url = previewUrl?.takeIf { it != s.brandLogoUrl || current == null }
                when {
                    url != null -> AsyncImage(url, null, m, alignment = Alignment.CenterStart, contentScale = ContentScale.Fit,
                        onError = { previewFailed = true }, onSuccess = { previewFailed = false })
                    // The logo in use, as every screen shows it (the custom one, else the app's own).
                    else -> org.imdtv.iptvtv.ui.AppLogo(m)
                }
            }
            Text(status ?: if (previewFailed) stringResource(R.string.set_a_brand_logo_preview_failed) else stringResource(R.string.set_a_brand_logo_preview),
                fontSize = 13.sp, color = if (status != null || previewFailed) Color.White else colors.muted, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
            PillButton(stringResource(R.string.set_a_brand_logo_apply), Modifier.focusRequester(applyFocus)) {
                if (BrandLogo.validUrl(draft) == null) vm.brandStatus.value = badUrl else vm.setBrandLogoUrl(draft)
            }
            if (current != null) PillButton(stringResource(R.string.set_a_brand_logo_reset)) {
                runCatching { applyFocus.requestFocus() } // this button goes: focus must not fall out of the page
                vm.resetBrandLogo(); draft = ""
            }
            if (canPick) PillButton(stringResource(R.string.set_a_brand_logo_choose)) {
                try { pick.launch(pickFileIntent(IMAGE)) }
                catch (e: android.content.ActivityNotFoundException) { runCatching { applyFocus.requestFocus() }; canPick = false }
            }
        }
    }
}

/** A picture of [t]'s guide beside the theme list. */
@Composable
private fun ThemePreview(t: ThemeId) = androidx.compose.foundation.Image(
    androidx.compose.ui.res.painterResource(when (t) {
        ThemeId.CELESTIAL_GLASS -> R.drawable.theme_preview_celestial_glass
        ThemeId.CELESTIAL_PLUS -> R.drawable.theme_preview_celestial_plus
        ThemeId.CELESTIAL_RETRO -> R.drawable.theme_preview_celestial_retro
        ThemeId.TV_FRIEND -> R.drawable.theme_preview_tv_friend
        ThemeId.CELESTIAL_Q -> R.drawable.theme_preview_celestial_q
    }),
    contentDescription = null,
    modifier = androidx.compose.ui.Modifier.width(480.dp).height(270.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
)

/** Settings › System › Language. Not an AppSettings value: Android (13+) or AppLanguage keeps it, and the screen restarts in the new language. */
@Composable
fun LanguageChoiceRow() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val activity = remember(ctx) { generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().first() }
    ChoiceRow(stringResource(R.string.set_b_language), stringResource(R.string.set_b_language_expl), listOf("") + org.imdtv.iptvtv.ui.AppLanguage.TAGS,
        remember(activity) { org.imdtv.iptvtv.ui.AppLanguage.get(activity).substringBefore('-').substringBefore(',') },
        { if (it.isEmpty()) stringResource(R.string.set_b_system_default) else org.imdtv.iptvtv.ui.AppLanguage.nativeName(it) }) { tag -> // no "(Default)": the option is already called System default
        org.imdtv.iptvtv.ui.AppLanguage.set(activity, tag)
    }
}

