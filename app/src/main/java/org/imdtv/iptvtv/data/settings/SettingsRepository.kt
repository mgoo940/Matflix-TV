package org.imdtv.iptvtv.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** AppSettings in the app's DataStore, alongside ProviderRepository's "active_provider_id". */
class SettingsRepository(private val prefs: DataStore<Preferences>) {
    private val theme = stringPreferencesKey("theme")
    private val themeColour = stringPreferencesKey("theme_colour")
    private val autoplay = booleanPreferencesKey("autoplay_on_scroll")
    private val okFullScreen = booleanPreferencesKey("ok_full_screen")
    private val decoder = stringPreferencesKey("audio_decoder")
    private val audioDelay = intPreferencesKey("audio_delay_ms")
    private val channelAudioDelays = stringPreferencesKey("channel_audio_delays")
    private val bufferSeconds = intPreferencesKey("buffer_seconds")
    private val oldLastChannelOnStart = booleanPreferencesKey("last_channel_on_start") // before 4-mode enum: true = FULL_SCREEN, false = OFF
    private val lastChannelOnStartMode = stringPreferencesKey("last_channel_on_start_mode")
    private val confirmExit = booleanPreferencesKey("confirm_exit")
    private val zapLeftRight = booleanPreferencesKey("zap_left_right")
    private val dpadKeys = stringPreferencesKey("dpad_keys")
    private val backToFullScreen = booleanPreferencesKey("back_to_full_screen")
    private val backToCategories = booleanPreferencesKey("back_to_categories")
    private val showChannelNumbers = booleanPreferencesKey("show_channel_numbers")
    private val themeDark = booleanPreferencesKey("theme_dark")
    private val clock24h = booleanPreferencesKey("clock_24h")
    private val oldPlayerClock = booleanPreferencesKey("player_clock") // before Live TV only / Universal: true = Universal
    private val playerClock = stringPreferencesKey("player_clock_mode")
    private val showDate = booleanPreferencesKey("show_date")
    private val datePlace = stringPreferencesKey("date_place")
    private val clockFollowsDevice = booleanPreferencesKey("clock_follows_device")
    private val dimTopMenu = booleanPreferencesKey("dim_top_menu")
    private val menuDim = stringPreferencesKey("menu_dim")
    private val heroProgress = booleanPreferencesKey("hero_progress")
    private val topMenu = stringPreferencesKey("top_menu")
    private val startScreen = stringPreferencesKey("start_screen")
    private val lastStartHome = booleanPreferencesKey("last_start_home")
    private val homeRows = stringPreferencesKey("home_rows")
    private val homeHeroImage = booleanPreferencesKey("home_hero_image")
    private val homeRowItems = androidx.datastore.preferences.core.intPreferencesKey("home_row_items")
    private val themeLooks = stringPreferencesKey("theme_looks")
    private val guidesOff = androidx.datastore.preferences.core.stringSetPreferencesKey("guides_off")
    private val seenThemes = androidx.datastore.preferences.core.stringSetPreferencesKey("seen_themes")
    private val sportsTab = booleanPreferencesKey("sports_tab")
    private val vodTabs = booleanPreferencesKey("vod_tabs")
    private val vodAllOneList = booleanPreferencesKey("vod_all_one_list")
    private val spoilerFree = booleanPreferencesKey("spoiler_free")
    private val sportsReminders = booleanPreferencesKey("sports_reminders")
    private val matchFrameRate = booleanPreferencesKey("match_frame_rate")
    private val homeLive = booleanPreferencesKey("home_live")
    private val homeVod = booleanPreferencesKey("home_vod")
    private val nameGuideAuto = booleanPreferencesKey("name_guide_auto")
    private val nameGuideChannels = androidx.datastore.preferences.core.stringSetPreferencesKey("name_guide_channels")
    private val sports = androidx.datastore.preferences.core.stringSetPreferencesKey("sports")
    /** The sports that existed when [sports] was saved: one added since starts switched on. */
    private val sportsKnown = androidx.datastore.preferences.core.stringSetPreferencesKey("sports_known")
    private val sportsSport = stringPreferencesKey("sports_sport")
    private val sportsLeagues = androidx.datastore.preferences.core.stringSetPreferencesKey("sports_leagues")
    private val sportsTeams = androidx.datastore.preferences.core.stringSetPreferencesKey("sports_teams")
    private val sportsPreviewFade = booleanPreferencesKey("sports_preview_fade")
    private val sportsTeamResults = booleanPreferencesKey("sports_team_results")
    private val sportsFocusPreview = booleanPreferencesKey("sports_focus_preview")
    private val liveSubtitlesOn = booleanPreferencesKey("live_subtitles_on")
    private val videoAspect = stringPreferencesKey("video_aspect")
    private val mergeChannels = booleanPreferencesKey("merge_channels")
    private val mergeAcross = booleanPreferencesKey("merge_across")
    private val mergeBy = stringPreferencesKey("merge_by")
    private val vodTwoRows = booleanPreferencesKey("vod_two_rows")
    private val addonFavourites = booleanPreferencesKey("addon_favourites_on")
    private val logoSize = stringPreferencesKey("logo_size")
    private val titleSize = stringPreferencesKey("title_size")
    private val cardCorners = stringPreferencesKey("card_corners")
    private val remindBeforeMin = androidx.datastore.preferences.core.intPreferencesKey("remind_before_min")
    private val topMenuPreview = booleanPreferencesKey("top_menu_preview")
    private val guideLogoBackground = booleanPreferencesKey("guide_logo_background")
    private val vodTitleSize = stringPreferencesKey("vod_title_size")
    private val epgTextSize = stringPreferencesKey("epg_text_size")
    private val guideLogos = booleanPreferencesKey("guide_logos") // read-only: the pre-"Channel display" switch
    private val guideDisplay = stringPreferencesKey("guide_display")
    private val vodSort = stringPreferencesKey("vod_sort")
    private val parentalOn = booleanPreferencesKey("parental_on")
    private val parentalPin = stringPreferencesKey("parental_pin")
    private val parentalWord = stringPreferencesKey("parental_word")
    private val ageLimit = stringPreferencesKey("age_limit")
    private val unlockFor = stringPreferencesKey("unlock_for")
    private val lockUnrated = booleanPreferencesKey("lock_unrated")
    private val lockSettings = booleanPreferencesKey("lock_settings")
    private val catchUpOn = booleanPreferencesKey("catch_up_on")
    private val holdBackOther = booleanPreferencesKey("hold_back_other")
    private val guideTimeoutMin = intPreferencesKey("guide_timeout_min")
    private val descScrollSec = intPreferencesKey("desc_scroll_sec")
    private val favouritesSortBy = stringPreferencesKey("favourites_sort_by")
    private val headerSize = stringPreferencesKey("header_size")
    private val previewFade = booleanPreferencesKey("preview_fade")
    private val showLiveIndicator = booleanPreferencesKey("show_live_indicator")
    private val autoPlayBest = booleanPreferencesKey("auto_play_first_stream") // the old option's key: its choice carries over
    private val prefetchSources = booleanPreferencesKey("prefetch_sources")
    private val sourceQuality = intPreferencesKey("source_quality")
    private val sourceSearchSec = intPreferencesKey("source_search_sec")
    private val sourceLanguage = stringPreferencesKey("source_language")
    private val audioLanguage = stringPreferencesKey("audio_language")
    private val brandLogoPath = stringPreferencesKey("brand_logo_path")
    private val brandLogoUrl = stringPreferencesKey("brand_logo_url")
    private val heroLogoScale = floatPreferencesKey("hero_logo_scale")
    private val homeLogoScale = floatPreferencesKey("home_logo_scale")
    private val heroTitleScale = floatPreferencesKey("hero_title_scale")
    private val brandLogoScale = floatPreferencesKey("brand_logo_scale")
    private val startOnBoot = booleanPreferencesKey("start_on_boot")
    private val interval = intPreferencesKey("epg_update_interval_hours")
    private val playlistHours = intPreferencesKey("playlist_update_hours")
    private val serverHours = intPreferencesKey("server_update_hours")
    private val epgOnStart = booleanPreferencesKey("epg_update_on_start")
    private val epgOnPlaylist = booleanPreferencesKey("epg_update_on_playlist_change")
    private val daysToKeep = intPreferencesKey("epg_days_to_keep")
    private val pastDays = intPreferencesKey("epg_past_days")
    private val lastChannel = longPreferencesKey("last_live_channel_id")
    private val lastEntry = stringPreferencesKey("last_live_entry_key")
    private val matchLanguage = booleanPreferencesKey("match_tv_language")
    private val logoOrder = stringPreferencesKey("logo_order")
    private val logoCountries = androidx.datastore.preferences.core.stringSetPreferencesKey("logo_countries")
    private val guideOrder = stringPreferencesKey("guide_order")
    /** Since "Your EPG sources" became a kind: an order here may leave it out on purpose; one under [guideOrder] predates it. */
    private val guideKinds = stringPreferencesKey("guide_kinds")
    // Single-choice settings before 2026-11-12, read once to seed the orders.
    private val oldLogoSource = stringPreferencesKey("logo_source")
    private val oldGuideSource = stringPreferencesKey("guide_source")
    private val borrowSibling = booleanPreferencesKey("borrow_sibling_guide")
    private val hideHeaders = booleanPreferencesKey("hide_header_channels")
    private val nameSymbols = booleanPreferencesKey("remove_name_symbols")
    private val showDateTime = booleanPreferencesKey("show_date_time")
    private val showPing = booleanPreferencesKey("show_ping")
    private val showRecent = booleanPreferencesKey("show_recent")
    private val showLiveBadge = booleanPreferencesKey("show_live_badge")
    private val railHoldJump = booleanPreferencesKey("rail_hold_jump")
    private val railHoldSides = booleanPreferencesKey("rail_hold_sides")
    private val genreGroups = booleanPreferencesKey("genre_groups")
    private val onlineSubs = stringPreferencesKey("online_subs")
    private val globalGroups = booleanPreferencesKey("global_groups")
    private val customColours = stringPreferencesKey("custom_colours")
    private val railOtherPlaylists = booleanPreferencesKey("rail_other_playlists")
    private val dateMonthFirst = booleanPreferencesKey("date_month_first") // before Date format: read once to carry month-first over
    private val dateFormat = stringPreferencesKey("date_format")
    private val clock12Colon = booleanPreferencesKey("clock_12_colon")
    private val categoriesAz = booleanPreferencesKey("categories_az")
    private val wideGuideNames = booleanPreferencesKey("wide_guide_names")
    private val multiPip = booleanPreferencesKey("multi_pip")
    private val timeshiftMinutes = intPreferencesKey("timeshift_minutes")
    private val markPlaying = booleanPreferencesKey("mark_playing")
    private val playlistInPlayer = booleanPreferencesKey("playlist_in_player")
    private val playlistInGuide = booleanPreferencesKey("playlist_in_guide")
    private val railDocked = booleanPreferencesKey("rail_docked")
    private val autoHideMenu = booleanPreferencesKey("auto_hide_menu")
    private val railOpenOnFocus = booleanPreferencesKey("rail_open_on_focus")
    private val autoplayNext = booleanPreferencesKey("autoplay_next_episode")
    private val externalPlayer = booleanPreferencesKey("external_player")
    private val guideRows = intPreferencesKey("guide_rows")
    private val multiLineGuide = booleanPreferencesKey("multi_line_guide")
    private val subtitlesOn = booleanPreferencesKey("subtitles_on")
    private val subtitleLanguage = stringPreferencesKey("subtitle_language")
    private val subAuto = stringPreferencesKey("sub_auto")
    private val subSize = intPreferencesKey("sub_size")
    private val subDelayMs = intPreferencesKey("sub_delay_ms")
    private val subColor = stringPreferencesKey("sub_color")
    private val subBgOpacity = intPreferencesKey("sub_bg_opacity")
    private val subEdge = stringPreferencesKey("sub_edge")
    private val subPosition = intPreferencesKey("sub_position")
    private val subBold = booleanPreferencesKey("sub_bold")
    private val subFont = stringPreferencesKey("sub_font")
    private val subFileStyle = booleanPreferencesKey("sub_file_style")
    private val backupFolder = stringPreferencesKey("backup_folder")
    private val recordingOn = booleanPreferencesKey("recording_on")
    private val recordTo = stringPreferencesKey("record_to")
    private val shiftTo = stringPreferencesKey("shift_to")
    private val recordUsbPath = stringPreferencesKey("record_usb_path")
    private val startEarly = intPreferencesKey("start_early_min")
    private val endLate = intPreferencesKey("end_late_min")
    private val keepAwake = booleanPreferencesKey("keep_awake")
    private val smbServer = stringPreferencesKey("smb_server")
    private val smbShare = stringPreferencesKey("smb_share")
    private val smbFolder = stringPreferencesKey("smb_folder")
    private val smbUser = stringPreferencesKey("smb_user")
    private val smbPassword = stringPreferencesKey("smb_password")
    private val tmdbKey = stringPreferencesKey("tmdb_key")
    private val onlineSubsKey = stringPreferencesKey("online_subs_key")
    private val posterSource = stringPreferencesKey("poster_source")

    val settings: Flow<AppSettings> = prefs.data.map { it.toSettings() }.distinctUntilChanged()

    /**
     * Once per install, before the first screen: Start screen for a box that has none saved yet. A new install (nothing
     * saved at all) opens on Home; one updated from a version without Home keeps opening on the TV guide.
     */
    suspend fun ensureStartScreen() {
        prefs.edit { p -> if (p[startScreen] == null) p[startScreen] = (if (p.asMap().isEmpty()) StartScreen.HOME else StartScreen.GUIDE).name }
    }

    suspend fun update(change: (AppSettings) -> AppSettings) {
        prefs.edit { p -> p.write(change(p.toSettings()).clamped()) }
    }

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            theme = themeIdOf(this[theme]),
            themeColour = ThemeColour.entries.find { it.name == this[themeColour] } ?: d.themeColour,
            autoplayOnScroll = this[autoplay] ?: d.autoplayOnScroll, okFullScreen = this[okFullScreen] ?: d.okFullScreen,
            audioDecoder = this[decoder]?.let { n -> AudioDecoder.entries.find { it.name == n } } ?: d.audioDecoder,
            audioDelayMs = this[audioDelay] ?: d.audioDelayMs,
            channelAudioDelays = this[channelAudioDelays] ?: d.channelAudioDelays,
            bufferSeconds = this[bufferSeconds] ?: d.bufferSeconds,
            lastChannelOnStart = LastChannelOnStart.entries.find { it.name == this[lastChannelOnStartMode] }
                ?: this[oldLastChannelOnStart]?.let { if (it) LastChannelOnStart.FULL_SCREEN else LastChannelOnStart.OFF }
                ?: d.lastChannelOnStart,
            confirmExit = this[confirmExit] ?: d.confirmExit,
            zapLeftRight = this[zapLeftRight] ?: d.zapLeftRight,
            dpadKeys = this[dpadKeys] ?: d.dpadKeys,
            backToFullScreen = this[backToFullScreen] ?: d.backToFullScreen,
            backToCategories = this[backToCategories] ?: d.backToCategories,
            showChannelNumbers = this[showChannelNumbers] ?: d.showChannelNumbers,
            themeDark = this[themeDark] ?: d.themeDark,
            clock24h = this[clock24h] ?: d.clock24h,
            playerClock = PlayerClock.entries.find { it.name == this[playerClock] }
                ?: this[oldPlayerClock]?.let { if (it) PlayerClock.ALL else PlayerClock.OFF } ?: d.playerClock,
            showDate = this[showDate] ?: d.showDate,
            datePlace = DatePlace.entries.find { it.name == this[datePlace] } ?: d.datePlace,
            // Before this setting: a 12-hour clock picked by hand stays; the 24-hour default now follows the TV.
            clockFollowsDevice = this[clockFollowsDevice] ?: (this[clock24h] != false),
            dimTopMenu = this[dimTopMenu] ?: d.dimTopMenu,
            menuDim = MenuDim.entries.find { it.name == this[menuDim] } ?: d.menuDim,
            heroProgress = this[heroProgress] ?: d.heroProgress,
            topMenu = TopMenu.decode(this[topMenu]),
            // Not saved yet: nothing saved at all is a new install (Home); anything else is a box updated from before Home (TV guide).
            startScreen = StartScreen.entries.find { it.name == this[startScreen] } ?: if (asMap().isEmpty()) StartScreen.HOME else StartScreen.GUIDE,
            lastStartHome = this[lastStartHome] ?: d.lastStartHome,
            homeRows = HomeRows.decode(this[homeRows]),
            homeHeroImage = this[homeHeroImage] ?: d.homeHeroImage,
            homeRowItems = this[homeRowItems]?.takeIf { it in HOME_ROW_ITEMS } ?: d.homeRowItems,
            guidesOff = this[guidesOff].orEmpty(),
            seenThemes = this[seenThemes].orEmpty(),
            sportsTab = this[sportsTab] ?: d.sportsTab, vodTabs = this[vodTabs] ?: d.vodTabs, vodAllOneList = this[vodAllOneList] ?: d.vodAllOneList, spoilerFree = this[spoilerFree] ?: d.spoilerFree, sportsReminders = this[sportsReminders] ?: d.sportsReminders, matchFrameRate = this[matchFrameRate] ?: d.matchFrameRate, homeLive = this[homeLive] ?: d.homeLive, homeVod = this[homeVod] ?: d.homeVod, nameGuideAuto = this[nameGuideAuto] ?: d.nameGuideAuto, nameGuideChannels = this[nameGuideChannels] ?: d.nameGuideChannels, sports = this[sports]?.let { it + (d.sports - (this[sportsKnown] ?: SPORTS_0_7)) } ?: d.sports, sportsSport = this[sportsSport] ?: d.sportsSport,
            sportsLeagues = this[sportsLeagues] ?: d.sportsLeagues, sportsTeams = this[sportsTeams] ?: d.sportsTeams,
            sportsPreviewFade = this[sportsPreviewFade] ?: d.sportsPreviewFade, sportsTeamResults = this[sportsTeamResults] ?: d.sportsTeamResults,
            sportsFocusPreview = this[sportsFocusPreview] ?: d.sportsFocusPreview,
            themeLooks = this[themeLooks]?.split('|')?.mapNotNull { e -> e.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }?.toMap().orEmpty(),
            liveSubtitlesOn = this[liveSubtitlesOn] ?: d.liveSubtitlesOn,
            videoAspect = VideoAspect.entries.find { it.name == this[videoAspect] } ?: d.videoAspect,
            mergeChannels = this[mergeChannels] ?: d.mergeChannels,
            mergeAcross = this[mergeAcross] ?: d.mergeAcross,
            mergeBy = MergeBy.entries.find { it.name == this[mergeBy] } ?: d.mergeBy,
            vodTwoRows = this[vodTwoRows] ?: d.vodTwoRows,
            addonFavourites = this[addonFavourites] ?: d.addonFavourites,
            logoSize = LogoSize.entries.find { it.name == this[logoSize] } ?: d.logoSize,
            titleSize = TitleSize.entries.find { it.name == this[titleSize] } ?: d.titleSize,
            cardCorners = CardCorners.entries.find { it.name == this[cardCorners] } ?: d.cardCorners,
            topMenuPreview = this[topMenuPreview] ?: d.topMenuPreview,
            guideLogoBackground = this[guideLogoBackground] ?: d.guideLogoBackground,
            remindBeforeMin = this[remindBeforeMin]?.takeIf { it in org.imdtv.iptvtv.reminder.REMIND_BEFORE } ?: d.remindBeforeMin,
            vodTitleSize = TitleSize.entries.find { it.name == this[vodTitleSize] } ?: d.vodTitleSize,
            epgTextSize = EpgTextSize.entries.find { it.name == this[epgTextSize] } ?: d.epgTextSize,
            guideDisplay = GuideChannelDisplay.entries.find { it.name == this[guideDisplay] } ?: if (this[guideLogos] == true) GuideChannelDisplay.LOGO else d.guideDisplay,
            vodSort = VodSort.entries.find { it.name == this[vodSort] } ?: d.vodSort,
            parentalOn = this[parentalOn] ?: d.parentalOn,
            parentalPin = this[parentalPin], parentalWord = this[parentalWord],
            ageLimit = org.imdtv.iptvtv.data.parental.AgeLimit.entries.find { it.name == this[ageLimit] } ?: d.ageLimit,
            unlockFor = org.imdtv.iptvtv.data.parental.UnlockFor.entries.find { it.name == this[unlockFor] } ?: d.unlockFor,
            lockUnrated = this[lockUnrated] ?: d.lockUnrated, lockSettings = this[lockSettings] ?: d.lockSettings,
            catchUpOn = this[catchUpOn] ?: d.catchUpOn,
            holdBackOther = this[holdBackOther] ?: d.holdBackOther,
            guideTimeoutMin = this[guideTimeoutMin] ?: d.guideTimeoutMin,
            descScrollSec = this[descScrollSec] ?: d.descScrollSec,
            favouritesSortBy = this[favouritesSortBy]?.let { n -> org.imdtv.iptvtv.data.db.SortBy.entries.find { it.name == n } },
            headerSize = HeaderSize.entries.find { it.name == this[headerSize] } ?: d.headerSize,
            previewFade = this[previewFade] ?: d.previewFade,
            showLiveIndicator = this[showLiveIndicator] ?: d.showLiveIndicator,
            autoPlayBest = this[autoPlayBest] ?: d.autoPlayBest, prefetchSources = this[prefetchSources] ?: d.prefetchSources,
            sourceQuality = this[sourceQuality] ?: d.sourceQuality, sourceSearchSec = this[sourceSearchSec] ?: d.sourceSearchSec,
            sourceLanguage = this[sourceLanguage] ?: d.sourceLanguage, audioLanguage = this[audioLanguage] ?: d.audioLanguage,
            brandLogoPath = this[brandLogoPath],
            brandLogoUrl = this[brandLogoUrl],
            heroLogoScale = this[heroLogoScale] ?: d.heroLogoScale,
            // Not saved yet (an update from when Home used the guide's size): starts at the guide's, so nothing changes.
            // The next save of any setting stores it, and from then on the two are separate.
            homeLogoScale = this[homeLogoScale] ?: this[heroLogoScale] ?: d.homeLogoScale,
            heroTitleScale = this[heroTitleScale] ?: d.heroTitleScale,
            brandLogoScale = this[brandLogoScale] ?: d.brandLogoScale,
            startOnBoot = this[startOnBoot] ?: d.startOnBoot,
            epgUpdateIntervalHours = this[interval] ?: d.epgUpdateIntervalHours,
            playlistUpdateHours = this[playlistHours] ?: d.playlistUpdateHours,
            serverUpdateHours = this[serverHours] ?: this[playlistHours] ?: d.serverUpdateHours,
            epgUpdateOnStart = this[epgOnStart] ?: d.epgUpdateOnStart,
            epgUpdateOnPlaylistChange = this[epgOnPlaylist] ?: d.epgUpdateOnPlaylistChange,
            epgDaysToKeep = this[daysToKeep] ?: d.epgDaysToKeep,
            epgPastDays = this[pastDays] ?: d.epgPastDays,
            lastLiveChannelId = this[lastChannel],
            lastLiveEntryKey = this[lastEntry],
            matchTvLanguage = this[matchLanguage] ?: d.matchTvLanguage,
            logoOrder = order(this[logoOrder] ?: this[oldLogoSource]?.let(OLD_LOGO::get), LogoKind.entries) ?: d.logoOrder,
            logoCountries = this[logoCountries],
            guideOrder = order(this[guideKinds], GuideKind.entries)
                ?: order(this[guideOrder] ?: this[oldGuideSource]?.let(OLD_GUIDE::get), GuideKind.entries)?.let(::withUserGuides)
                ?: d.guideOrder,
            borrowSiblingGuide = this[borrowSibling] ?: d.borrowSiblingGuide,
            hideHeaderChannels = this[hideHeaders] ?: d.hideHeaderChannels,
            removeNameSymbols = this[nameSymbols] ?: d.removeNameSymbols,
            showDateTime = this[showDateTime] ?: d.showDateTime,
            showPing = this[showPing] ?: d.showPing,
            showRecent = this[showRecent] ?: d.showRecent,
            showLiveBadge = this[showLiveBadge] ?: d.showLiveBadge,
            railHoldJump = this[railHoldJump] ?: d.railHoldJump,
            railHoldSides = this[railHoldSides] ?: d.railHoldSides,
            genreGroups = this[genreGroups] ?: d.genreGroups,
            onlineSubs = this[onlineSubs] ?: d.onlineSubs,
            globalGroups = this[globalGroups] ?: d.globalGroups,
            customColours = this[customColours] ?: d.customColours,
            railOtherPlaylists = this[railOtherPlaylists] ?: d.railOtherPlaylists,
            dateFormat = this[dateFormat]?.let { n -> DateFormat.entries.find { it.name == n } } ?: if (this[dateMonthFirst] == true) DateFormat.MD else d.dateFormat,
            clock12Colon = this[clock12Colon] ?: d.clock12Colon,
            categoriesAz = this[categoriesAz] ?: d.categoriesAz,
            wideGuideNames = this[wideGuideNames] ?: d.wideGuideNames,
            multiPip = this[multiPip] ?: d.multiPip,
            timeshiftMinutes = this[timeshiftMinutes] ?: d.timeshiftMinutes,
            markPlaying = this[markPlaying] ?: d.markPlaying,
            playlistInPlayer = this[playlistInPlayer] ?: d.playlistInPlayer, playlistInGuide = this[playlistInGuide] ?: d.playlistInGuide, railDocked = this[railDocked] ?: d.railDocked, autoHideMenu = this[autoHideMenu] ?: d.autoHideMenu, railOpenOnFocus = this[railOpenOnFocus] ?: d.railOpenOnFocus,
            autoplayNext = this[autoplayNext] ?: d.autoplayNext, externalPlayer = this[externalPlayer] ?: d.externalPlayer,
            guideRows = this[guideRows] ?: d.guideRows,
            multiLineGuide = this[multiLineGuide] ?: d.multiLineGuide,
            subtitlesOn = this[subtitlesOn] ?: d.subtitlesOn,
            // "tv" = the TV's language (chosen); nothing saved = English.
            subtitleLanguage = this[subtitleLanguage].let { if (it == "tv") null else it ?: d.subtitleLanguage },
            // The old on/off carries over (on = always, off = never); a new install starts with "for foreign-language audio".
            subAuto = this[subAuto] ?: this[subtitlesOn]?.let { if (it) "ALWAYS" else "NEVER" } ?: d.subAuto,
            subSize = this[subSize] ?: d.subSize, subDelayMs = this[subDelayMs] ?: d.subDelayMs, subColor = this[subColor] ?: d.subColor,
            subBgOpacity = this[subBgOpacity] ?: d.subBgOpacity, subEdge = this[subEdge] ?: d.subEdge, subPosition = this[subPosition] ?: d.subPosition,
            subBold = this[subBold] ?: d.subBold, subFont = this[subFont] ?: d.subFont, subFileStyle = this[subFileStyle] ?: d.subFileStyle,
            backupFolder = this[backupFolder],
            recordingOn = this[recordingOn] ?: d.recordingOn,
            recordTo = org.imdtv.iptvtv.recording.RecStorage.entries.find { it.name == this[recordTo] } ?: d.recordTo,
            shiftTo = org.imdtv.iptvtv.recording.RecStorage.entries.find { it.name == this[shiftTo] } ?: d.shiftTo,
            recordUsbPath = this[recordUsbPath],
            startEarlyMin = this[startEarly] ?: d.startEarlyMin,
            endLateMin = this[endLate] ?: d.endLateMin,
            keepAwake = this[keepAwake] ?: d.keepAwake,
            smbServer = this[smbServer] ?: "",
            smbShare = this[smbShare] ?: "",
            smbFolder = this[smbFolder] ?: "",
            smbUser = this[smbUser] ?: "",
            smbPassword = org.imdtv.iptvtv.data.security.Secrets.decrypt(this[smbPassword]) ?: "",
            tmdbKey = org.imdtv.iptvtv.data.security.Secrets.decrypt(this[tmdbKey]) ?: "",
            onlineSubsKey = org.imdtv.iptvtv.data.security.Secrets.decrypt(this[onlineSubsKey]) ?: "",
            posterSource = PosterSource.entries.find { it.name == this[posterSource] } ?: d.posterSource,
        ).clamped()
    }

    private fun MutablePreferences.write(s: AppSettings) {
        this[theme] = s.theme.name
        this[themeColour] = s.themeColour.name
        this[autoplay] = s.autoplayOnScroll
        this[okFullScreen] = s.okFullScreen
        this[decoder] = s.audioDecoder.name
        this[audioDelay] = s.audioDelayMs
        this[channelAudioDelays] = s.channelAudioDelays
        this[bufferSeconds] = s.bufferSeconds
        this[lastChannelOnStartMode] = s.lastChannelOnStart.name
        this[oldLastChannelOnStart] = s.lastChannelOnStart == LastChannelOnStart.FULL_SCREEN
        this[confirmExit] = s.confirmExit
        this[zapLeftRight] = s.zapLeftRight
        this[dpadKeys] = s.dpadKeys
        this[backToFullScreen] = s.backToFullScreen
        this[backToCategories] = s.backToCategories
        this[showChannelNumbers] = s.showChannelNumbers
        this[themeDark] = s.themeDark
        this[clock24h] = s.clock24h
        this[playerClock] = s.playerClock.name
        this[showDate] = s.showDate
        this[datePlace] = s.datePlace.name
        this[clockFollowsDevice] = s.clockFollowsDevice
        this[dimTopMenu] = s.dimTopMenu
        this[menuDim] = s.menuDim.name
        this[heroProgress] = s.heroProgress
        if (s.topMenu.isEmpty()) remove(topMenu) else this[topMenu] = TopMenu.encode(s.topMenu)
        this[startScreen] = s.startScreen.name
        this[lastStartHome] = s.lastStartHome
        if (s.homeRows.isEmpty()) remove(homeRows) else this[homeRows] = HomeRows.encode(s.homeRows)
        this[homeHeroImage] = s.homeHeroImage
        this[homeRowItems] = s.homeRowItems
        this[guidesOff] = s.guidesOff
        this[seenThemes] = s.seenThemes
        this[sportsTab] = s.sportsTab; this[vodTabs] = s.vodTabs; this[vodAllOneList] = s.vodAllOneList; this[spoilerFree] = s.spoilerFree; this[sportsReminders] = s.sportsReminders; this[matchFrameRate] = s.matchFrameRate; this[homeLive] = s.homeLive; this[homeVod] = s.homeVod; this[nameGuideAuto] = s.nameGuideAuto; this[nameGuideChannels] = s.nameGuideChannels; this[sports] = s.sports; this[sportsKnown] = AppSettings().sports; this[sportsSport] = s.sportsSport
        this[sportsLeagues] = s.sportsLeagues; this[sportsTeams] = s.sportsTeams; this[sportsPreviewFade] = s.sportsPreviewFade; this[sportsTeamResults] = s.sportsTeamResults; this[sportsFocusPreview] = s.sportsFocusPreview
        this[themeLooks] = s.themeLooks.entries.joinToString("|") { "${it.key}=${it.value}" }
        this[liveSubtitlesOn] = s.liveSubtitlesOn
        this[videoAspect] = s.videoAspect.name
        this[mergeChannels] = s.mergeChannels
        this[mergeAcross] = s.mergeAcross
        this[mergeBy] = s.mergeBy.name
        this[vodTwoRows] = s.vodTwoRows
        this[addonFavourites] = s.addonFavourites
        this[titleSize] = s.titleSize.name
        this[cardCorners] = s.cardCorners.name
        this[remindBeforeMin] = s.remindBeforeMin
        this[topMenuPreview] = s.topMenuPreview
        this[guideLogoBackground] = s.guideLogoBackground
        this[logoSize] = s.logoSize.name
        this[vodTitleSize] = s.vodTitleSize.name
        this[epgTextSize] = s.epgTextSize.name
        this[guideDisplay] = s.guideDisplay.name
        this[vodSort] = s.vodSort.name
        this[parentalOn] = s.parentalOn
        if (s.parentalPin != null) this[parentalPin] = s.parentalPin else remove(parentalPin)
        if (s.parentalWord != null) this[parentalWord] = s.parentalWord else remove(parentalWord)
        this[ageLimit] = s.ageLimit.name
        this[unlockFor] = s.unlockFor.name
        this[lockUnrated] = s.lockUnrated
        this[lockSettings] = s.lockSettings
        this[catchUpOn] = s.catchUpOn
        this[holdBackOther] = s.holdBackOther
        this[guideTimeoutMin] = s.guideTimeoutMin
        this[descScrollSec] = s.descScrollSec
        s.favouritesSortBy?.let { this[favouritesSortBy] = it.name } ?: remove(favouritesSortBy)
        this[headerSize] = s.headerSize.name
        this[previewFade] = s.previewFade
        this[showLiveIndicator] = s.showLiveIndicator
        this[autoPlayBest] = s.autoPlayBest; this[prefetchSources] = s.prefetchSources; this[sourceQuality] = s.sourceQuality
        this[sourceSearchSec] = s.sourceSearchSec; this[sourceLanguage] = s.sourceLanguage; this[audioLanguage] = s.audioLanguage
        s.brandLogoPath?.let { this[brandLogoPath] = it } ?: remove(brandLogoPath)
        s.brandLogoUrl?.let { this[brandLogoUrl] = it } ?: remove(brandLogoUrl)
        this[heroLogoScale] = s.heroLogoScale
        this[homeLogoScale] = s.homeLogoScale
        this[heroTitleScale] = s.heroTitleScale
        this[brandLogoScale] = s.brandLogoScale
        this[startOnBoot] = s.startOnBoot
        this[interval] = s.epgUpdateIntervalHours
        this[playlistHours] = s.playlistUpdateHours
        this[serverHours] = s.serverUpdateHours
        this[epgOnStart] = s.epgUpdateOnStart
        this[epgOnPlaylist] = s.epgUpdateOnPlaylistChange
        this[daysToKeep] = s.epgDaysToKeep
        this[pastDays] = s.epgPastDays
        this[matchLanguage] = s.matchTvLanguage
        this[logoOrder] = s.logoOrder.joinToString(",") { it.name }
        s.logoCountries?.let { this[logoCountries] = it } ?: this.remove(logoCountries)
        this[guideKinds] = s.guideOrder.joinToString(",") { it.name }
        this[borrowSibling] = s.borrowSiblingGuide
        this[hideHeaders] = s.hideHeaderChannels
        this[nameSymbols] = s.removeNameSymbols
        this[showDateTime] = s.showDateTime
        this[showPing] = s.showPing
        this[showRecent] = s.showRecent
        this[showLiveBadge] = s.showLiveBadge
        this[railHoldJump] = s.railHoldJump
        this[railHoldSides] = s.railHoldSides
        this[genreGroups] = s.genreGroups
        this[onlineSubs] = s.onlineSubs
        this[globalGroups] = s.globalGroups
        this[customColours] = s.customColours
        this[railOtherPlaylists] = s.railOtherPlaylists
        this[dateFormat] = s.dateFormat.name
        this[clock12Colon] = s.clock12Colon
        this[categoriesAz] = s.categoriesAz
        this[wideGuideNames] = s.wideGuideNames
        this[markPlaying] = s.markPlaying
        this[playlistInPlayer] = s.playlistInPlayer; this[playlistInGuide] = s.playlistInGuide; this[railDocked] = s.railDocked; this[autoHideMenu] = s.autoHideMenu; this[railOpenOnFocus] = s.railOpenOnFocus
        this[timeshiftMinutes] = s.timeshiftMinutes
        this[multiPip] = s.multiPip
        this[autoplayNext] = s.autoplayNext; this[externalPlayer] = s.externalPlayer
        this[subtitlesOn] = s.subAuto == "ALWAYS"
        this[subAuto] = s.subAuto; this[subSize] = s.subSize; this[subDelayMs] = s.subDelayMs; this[subColor] = s.subColor
        this[subBgOpacity] = s.subBgOpacity; this[subEdge] = s.subEdge; this[subPosition] = s.subPosition; this[subBold] = s.subBold
        this[subFont] = s.subFont; this[subFileStyle] = s.subFileStyle
        this[guideRows] = s.guideRows
        this[multiLineGuide] = s.multiLineGuide
        this[subtitleLanguage] = s.subtitleLanguage ?: "tv"
        s.backupFolder?.let { this[backupFolder] = it } ?: remove(backupFolder)
        s.lastLiveChannelId?.let { this[lastChannel] = it } ?: remove(lastChannel)
        s.lastLiveEntryKey?.let { this[lastEntry] = it } ?: remove(lastEntry)
        this[recordingOn] = s.recordingOn
        this[recordTo] = s.recordTo.name
        this[shiftTo] = s.shiftTo.name
        s.recordUsbPath?.let { this[recordUsbPath] = it } ?: remove(recordUsbPath)
        this[startEarly] = s.startEarlyMin
        this[endLate] = s.endLateMin
        this[keepAwake] = s.keepAwake
        this[smbServer] = s.smbServer
        this[smbShare] = s.smbShare
        this[smbFolder] = s.smbFolder
        this[smbUser] = s.smbUser
        // Re-encrypt only when changed: Secrets.encrypt of the same text gives a new ciphertext each time.
        if (org.imdtv.iptvtv.data.security.Secrets.decrypt(this[smbPassword]).orEmpty() != s.smbPassword) {
            this[smbPassword] = org.imdtv.iptvtv.data.security.Secrets.encrypt(s.smbPassword).orEmpty()
        }
        if (org.imdtv.iptvtv.data.security.Secrets.decrypt(this[tmdbKey]).orEmpty() != s.tmdbKey) {
            this[tmdbKey] = org.imdtv.iptvtv.data.security.Secrets.encrypt(s.tmdbKey).orEmpty()
        }
        if (org.imdtv.iptvtv.data.security.Secrets.decrypt(this[onlineSubsKey]).orEmpty() != s.onlineSubsKey) {
            this[onlineSubsKey] = org.imdtv.iptvtv.data.security.Secrets.encrypt(s.onlineSubsKey).orEmpty()
        }
        this[posterSource] = s.posterSource.name
    }

    private companion object {
        val OLD_LOGO = mapOf("PLAYLIST" to "PLAYLIST", "PLAYLIST_FILLED" to "PLAYLIST,OPEN_SOURCE", "TV_LOGOS" to "OPEN_SOURCE",
            "MY_PACK" to "PACK,PLAYLIST", "MY_PACK_FILLED" to "PACK,OPEN_SOURCE,PLAYLIST")
        val OLD_GUIDE = mapOf("PLAYLIST" to "PLAYLIST", "PLAYLIST_FILLED" to "PLAYLIST,OPEN_SOURCE", "EPGSHARE" to "OPEN_SOURCE")

        /** Known names in order, no repeats; null when nothing usable is left (the first priority can't be empty). */
        fun <T : Enum<T>> order(s: String?, all: List<T>): List<T>? =
            s?.split(',')?.mapNotNull { n -> all.find { it.name == n.trim() } }?.distinct()?.takeIf { it.isNotEmpty() }
    }
}

/** The sports before "sports_known" was saved (0.7.x). */
private val SPORTS_0_7 = setOf("soccer", "football", "basketball", "hockey", "rugby", "cricket")
