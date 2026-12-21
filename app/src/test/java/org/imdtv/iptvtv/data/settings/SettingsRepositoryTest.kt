package org.imdtv.iptvtv.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    // Own scope, not runTest's: DataStore keeps a coroutine alive that runTest would wait on.
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val prefs by lazy { PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("t.preferences_pb") } }
    private val repo by lazy { SettingsRepository(prefs) }

    @After fun tearDown() = scope.cancel()

    @Test fun defaultsMatchSpec() = runTest { assertEquals(AppSettings(), repo.settings.first()) }

    @Test fun updateRoundTripsEveryField() = runTest {
        val s = AppSettings(ThemeId.CELESTIAL_GLASS, true, AudioDecoder.HARDWARE, LastChannelOnStart.PREVIEW, false, true, 24, true, false, 14, 0, 42L, true)
            .copy(logoSize = LogoSize.LARGE, multiPip = true, timeshiftMinutes = 30, subtitlesOn = true, subAuto = "ALWAYS", subtitleLanguage = "fr", zapLeftRight = true, backToFullScreen = true, showChannelNumbers = false, themeDark = true, clock24h = false, playerClock = PlayerClock.LIVE, liveSubtitlesOn = true, headerSize = HeaderSize.SMALL, previewFade = false, topMenu = listOf(org.imdtv.iptvtv.data.settings.TopMenuEntry("SETTINGS", "Setup", true), org.imdtv.iptvtv.data.settings.TopMenuEntry("LIVE")), brandLogoScale = 1.5f, showLiveIndicator = false, brandLogoPath = "/data/brand_logo/logo_1.png", brandLogoUrl = "https://e.com/l.png", heroLogoScale = 1.5f, heroTitleScale = .75f, vodTwoRows = true,
                showDate = false, themeLooks = mapOf("CELESTIAL_GLASS" to "TEAL;true;7;MEDIUM;false"), guidesOff = setOf("https://g/ie1.xml.gz"), wideGuideNames = true, dpadKeys = "LEFT=GUIDE")
        repo.update { s }
        assertEquals(s, repo.settings.first())
    }

    @Test fun cardCornersDefaultSubtleAndPersist() = runTest {
        assertEquals(CardCorners.SUBTLE, repo.settings.first().cardCorners)
        repo.update { it.copy(cardCorners = CardCorners.ROUNDED) }
        // A new repository on the same file: what the app reads after a restart.
        assertEquals(CardCorners.ROUNDED, SettingsRepository(prefs).settings.first().cardCorners)
        assertEquals(CardCorners.SUBTLE, repo.settings.first().resetAppearance().cardCorners)
        assertEquals(2f to 2f, CardCorners.SUBTLE.channel to CardCorners.SUBTLE.programme)
        assertEquals(5f to 4f, CardCorners.ROUNDED.channel to CardCorners.ROUNDED.programme) // as before commit a6e4214
    }

    @Test fun homeLogoSizeStartsAtTheGuidesThenIsSeparate() = runTest {
        // An update from when Home used the guide's size: Home starts where the guide is.
        prefs.edit { it[androidx.datastore.preferences.core.floatPreferencesKey("hero_logo_scale")] = 1.5f }
        assertEquals(1.5f, repo.settings.first().homeLogoScale)
        // The guide changes: Home keeps its size (stored with that save).
        repo.update { it.copy(heroLogoScale = 2f) }
        repo.settings.first().let { assertEquals(2f, it.heroLogoScale); assertEquals(1.5f, it.homeLogoScale) }
        // Home changes: the guide keeps its size; both survive a new repository (a restart).
        repo.update { it.copy(homeLogoScale = .75f) }
        SettingsRepository(prefs).settings.first().let { assertEquals(2f, it.heroLogoScale); assertEquals(.75f, it.homeLogoScale) }
    }

    @Test fun oldPlayerClockOnReadsUniversal() = runTest {
        prefs.edit { it[androidx.datastore.preferences.core.booleanPreferencesKey("player_clock")] = true }
        assertEquals(PlayerClock.ALL, repo.settings.first().playerClock)
    }

    @Test fun oldMonthFirstReadsAsMonthDayFormat() = runTest {
        prefs.edit { it[androidx.datastore.preferences.core.booleanPreferencesKey("date_month_first")] = true }
        assertEquals(DateFormat.MD, repo.settings.first().dateFormat)
        repo.update { it.copy(dateFormat = DateFormat.D_MON_Y) }
        assertEquals(DateFormat.D_MON_Y, repo.settings.first().dateFormat)
    }

    @Test fun dateFormatsShowTheWeekdayOnce() {
        val d = java.time.LocalDate.of(2026, 12, 15)
        fun f(x: DateFormat) = java.time.format.DateTimeFormatter.ofPattern(org.imdtv.iptvtv.ui.dayDatePattern(x), java.util.Locale.UK).format(d)
        assertEquals("Tue 15/12", f(DateFormat.DM))
        assertEquals("Tue 12/15/26", f(DateFormat.MDY))
        assertEquals("Tuesday 15 December 2026", f(DateFormat.FULL))
    }

    @Test fun aSportAddedSinceIsSwitchedOnButAHiddenOneStaysHidden() = runTest {
        // Saved by 0.7.x (no "sports_known"), with cricket switched off.
        prefs.edit { it[androidx.datastore.preferences.core.stringSetPreferencesKey("sports")] = setOf("soccer", "football", "basketball", "hockey", "rugby") }
        val s = repo.settings.first().sports
        assertEquals(true, "racing" in s)
        assertFalse("cricket" in s)
        repo.update { it.copy(sports = it.sports - "racing") }
        assertFalse("racing" in repo.settings.first().sports)
    }

    @Test fun eachThemeKeepsItsOwnLook() {
        val plus = AppSettings().copy(headerSize = HeaderSize.MEDIUM, themeColour = ThemeColour.TEAL).withTheme(ThemeId.CELESTIAL_PLUS)
        assertEquals(HeaderSize.LARGE, plus.headerSize) // Celestial Glass's Medium doesn't carry over
        assertEquals(ThemeColour.DEFAULT, plus.themeColour)
        val back = plus.copy(guideRows = 8).withTheme(ThemeId.CELESTIAL_GLASS)
        assertEquals(HeaderSize.MEDIUM, back.headerSize)
        assertEquals(ThemeColour.TEAL, back.themeColour)
        assertEquals(5, back.guideRows)
        assertEquals(8, back.withTheme(ThemeId.CELESTIAL_PLUS).guideRows)
        assertEquals(AppSettings().copy(confirmExit = false), back.copy(confirmExit = false, wideGuideNames = true).resetAppearance())
    }

    @Test fun channelsInGuideFollowsHeaderSize() {
        val med = AppSettings().withHeader(HeaderSize.MEDIUM)
        assertEquals(7, med.guideRows)                        // 5 at Large ≈ 6.6 at Medium on a 1080p TV
        assertEquals(5, med.withHeader(HeaderSize.LARGE).guideRows)
        assertEquals((8..14).toList(), guideRowChoices(HeaderSize.SMALL))
        assertEquals(14, AppSettings(guideRows = 9).withHeader(HeaderSize.SMALL).guideRows)
    }

    @Test fun subtitleLanguageClearsToNull() = runTest {
        repo.update { it.copy(subtitleLanguage = "fr") }
        repo.update { it.copy(subtitleLanguage = null) }
        assertEquals(null, repo.settings.first().subtitleLanguage)
    }

    @Test fun unknownHeaderSizeFallsBackToLarge() = runTest {
        prefs.edit { it[stringPreferencesKey("header_size")] = "HUGE" }
        assertEquals(HeaderSize.LARGE, repo.settings.first().headerSize)
    }

    @Test fun themeRoundTrips() = runTest {
        repo.update { it.copy(theme = ThemeId.CELESTIAL_GLASS) }
        assertEquals(ThemeId.CELESTIAL_GLASS, repo.settings.first().theme)
        prefs.edit { it[stringPreferencesKey("theme")] = "MIDNIGHT" }
        assertEquals(ThemeId.CELESTIAL_GLASS, repo.settings.first().theme)
    }

    @Test fun themeColourRoundTripsAndUnknownReadsDefault() = runTest {
        repo.update { it.copy(themeColour = ThemeColour.TEAL) }
        assertEquals(ThemeColour.TEAL, repo.settings.first().themeColour)
        prefs.edit { it[stringPreferencesKey("theme_colour")] = "nonsense" }
        assertEquals(ThemeColour.DEFAULT, repo.settings.first().themeColour)
    }

    @Test fun outOfRangeValuesAreClamped() = runTest {
        repo.update { it.copy(epgDaysToKeep = 30, epgPastDays = -1, epgUpdateIntervalHours = 5) }
        val s = repo.settings.first()
        assertEquals(14, s.epgDaysToKeep); assertEquals(0, s.epgPastDays); assertEquals(12, s.epgUpdateIntervalHours)
    }

    @Test fun clearingLastChannel() = runTest {
        repo.update { it.copy(lastLiveChannelId = 7) }; repo.update { it.copy(lastLiveChannelId = null) }
        assertNull(repo.settings.first().lastLiveChannelId)
    }

    @Test fun logoAndGuideOrdersRoundTrip() = runTest {
        repo.update { it.copy(logoOrder = listOf(LogoKind.OPEN_SOURCE, LogoKind.PLAYLIST), guideOrder = listOf(GuideKind.OPEN_SOURCE, GuideKind.PLAYLIST), borrowSiblingGuide = false) }
        val s = repo.settings.first()
        assertEquals(listOf(LogoKind.OPEN_SOURCE, LogoKind.PLAYLIST), s.logoOrder)
        assertEquals(listOf(GuideKind.OPEN_SOURCE, GuideKind.PLAYLIST), s.guideOrder); assertFalse(s.borrowSiblingGuide)
    }

    @Test fun logoCountriesRoundTripAndGoBackToAutomatic() = runTest {
        assertNull(repo.settings.first().logoCountries)
        repo.update { it.copy(logoCountries = setOf("spain")) }; assertEquals(setOf("spain"), repo.settings.first().logoCountries)
        repo.update { it.copy(logoCountries = emptySet()) }; assertEquals(emptySet<String>(), repo.settings.first().logoCountries)
        repo.update { it.copy(logoCountries = null) }; assertNull(repo.settings.first().logoCountries)
    }

    @Test fun defaultsArePlaylistUserThenOpenSource() = runTest {
        assertEquals(listOf(LogoKind.PLAYLIST, LogoKind.OPEN_SOURCE), repo.settings.first().logoOrder)
        assertEquals(listOf(GuideKind.PLAYLIST, GuideKind.USER, GuideKind.OPEN_SOURCE), repo.settings.first().guideOrder)
    }

    /** Settings saved by the single-choice options before 2026-11-12 keep their meaning. */
    @Test fun oldChoicesMigrate() = runTest {
        prefs.edit { it[stringPreferencesKey("logo_source")] = "MY_PACK_FILLED"; it[stringPreferencesKey("guide_source")] = "EPGSHARE" }
        assertEquals(listOf(LogoKind.PACK, LogoKind.OPEN_SOURCE, LogoKind.PLAYLIST), repo.settings.first().logoOrder)
        assertEquals(listOf(GuideKind.OPEN_SOURCE, GuideKind.USER), repo.settings.first().guideOrder)
        prefs.edit { it[stringPreferencesKey("logo_source")] = "TV_LOGOS"; it[stringPreferencesKey("guide_source")] = "PLAYLIST" }
        assertEquals(listOf(LogoKind.OPEN_SOURCE), repo.settings.first().logoOrder)
        assertEquals(listOf(GuideKind.PLAYLIST, GuideKind.USER), repo.settings.first().guideOrder)
    }

    @Test fun badOrdersFallBack() = runTest {
        prefs.edit { it[stringPreferencesKey("logo_order")] = "BOGUS,,PLAYLIST,PLAYLIST"; it[stringPreferencesKey("guide_order")] = "" }
        assertEquals(listOf(LogoKind.PLAYLIST), repo.settings.first().logoOrder)
        assertEquals(DEFAULT_GUIDE_ORDER, repo.settings.first().guideOrder)
    }

    private suspend fun oldGuideOrder(v: String) = prefs.edit { it[stringPreferencesKey("guide_order")] = v }.let { repo.settings.first().guideOrder }

    @Test fun oldGuideOrdersGainUserSources() = runTest {
        val P = GuideKind.PLAYLIST; val U = GuideKind.USER; val O = GuideKind.OPEN_SOURCE
        assertEquals(listOf(P, U, O), oldGuideOrder("PLAYLIST,OPEN_SOURCE"))
        assertEquals(listOf(O, P, U), oldGuideOrder("OPEN_SOURCE,PLAYLIST"))
        assertEquals(listOf(O, U), oldGuideOrder("OPEN_SOURCE"))
    }

    @Test fun leavingUserSourcesOutIsKept() = runTest {
        val order = listOf(GuideKind.PLAYLIST, GuideKind.OPEN_SOURCE)
        repo.update { it.copy(guideOrder = order) }
        assertEquals(order, repo.settings.first().guideOrder)
    }

    @Test fun guideSettingsRoundTripAndClamp() = runTest {
        assertEquals(5, repo.settings.first().guideRows); assertFalse(repo.settings.first().multiLineGuide)
        repo.update { it.copy(guideRows = 9, multiLineGuide = true) }
        assertEquals(9, repo.settings.first().guideRows); assertEquals(true, repo.settings.first().multiLineGuide)
        assertEquals(10, AppSettings(guideRows = 10).clamped().guideRows) // valid with a smaller header
        assertEquals(15, AppSettings(guideRows = 40).clamped().guideRows)
    }

    @Test fun hideHeaderChannelsRoundTrip() = runTest {
        assertFalse(repo.settings.first().hideHeaderChannels)
        repo.update { it.copy(hideHeaderChannels = true) }
        assertEquals(true, repo.settings.first().hideHeaderChannels)
    }

    @Test fun recordingSettingsRoundTripAndClamp() = runTest {
        val s = AppSettings(recordingOn = true, recordTo = org.imdtv.iptvtv.recording.RecStorage.SMB, recordUsbPath = "/storage/AB/x",
            startEarlyMin = 5, endLateMin = 30, keepAwake = false, smbServer = "nas", smbShare = "tv", smbFolder = "Rec", smbUser = "me", smbPassword = "pw")
        repo.update { s }
        assertEquals(s, repo.settings.first())
        repo.update { it.copy(startEarlyMin = 7, endLateMin = 99) }
        repo.settings.first().let { assertEquals(2, it.startEarlyMin); assertEquals(5, it.endLateMin) }
    }

    @Test fun oldSubtitlesOnCarriesOverAndNewInstallsStartForForeignAudioInEnglish() = runTest {
        assertEquals("FOREIGN", repo.settings.first().subAuto)
        assertEquals("en", repo.settings.first().subtitleLanguage)
        prefs.edit { it[androidx.datastore.preferences.core.booleanPreferencesKey("subtitles_on")] = true }
        assertEquals("ALWAYS", SettingsRepository(prefs).settings.first().subAuto)
        prefs.edit { it[androidx.datastore.preferences.core.booleanPreferencesKey("subtitles_on")] = false }
        assertEquals("NEVER", SettingsRepository(prefs).settings.first().subAuto)
        // The TV's language, chosen, stays chosen (not English).
        repo.update { it.copy(subtitleLanguage = null, subAuto = "ALWAYS", subSize = 150, subColor = "YELLOW", subFont = "LATO", subDelayMs = -300) }
        SettingsRepository(prefs).settings.first().let {
            assertEquals(null, it.subtitleLanguage); assertEquals("ALWAYS", it.subAuto); assertEquals(150, it.subSize)
            assertEquals("YELLOW", it.subColor); assertEquals("LATO", it.subFont); assertEquals(-300, it.subDelayMs)
        }
    }

    @Test fun lastChannelOnStartMigratesLegacyBooleanAndRoundTripsModes() = runTest {
        assertEquals(LastChannelOnStart.HOME_PREVIEW, repo.settings.first().lastChannelOnStart)
        prefs.edit { it[androidx.datastore.preferences.core.booleanPreferencesKey("last_channel_on_start")] = false }
        assertEquals(LastChannelOnStart.OFF, SettingsRepository(prefs).settings.first().lastChannelOnStart)
        prefs.edit { it[androidx.datastore.preferences.core.booleanPreferencesKey("last_channel_on_start")] = true }
        assertEquals(LastChannelOnStart.FULL_SCREEN, SettingsRepository(prefs).settings.first().lastChannelOnStart)
        for (mode in LastChannelOnStart.entries) {
            repo.update { it.copy(lastChannelOnStart = mode) }
            assertEquals(mode, SettingsRepository(prefs).settings.first().lastChannelOnStart)
        }
    }

    @Test fun guideDisplayDefaultsToBothAndPreservesSavedChoice() = runTest {
        assertEquals(GuideChannelDisplay.BOTH, repo.settings.first().guideDisplay)
        repo.update { it.copy(guideDisplay = GuideChannelDisplay.NAME) }
        assertEquals(GuideChannelDisplay.NAME, SettingsRepository(prefs).settings.first().guideDisplay)
        assertEquals(GuideChannelDisplay.BOTH, repo.settings.first().resetAppearance().guideDisplay)
    }

    @Test fun posterSourceDefaultsToBetterPostersAndPersists() = runTest {
        assertEquals(PosterSource.BETTER_POSTERS, repo.settings.first().posterSource)
        repo.update { it.copy(posterSource = PosterSource.PLAYLIST) }
        assertEquals(PosterSource.PLAYLIST, SettingsRepository(prefs).settings.first().posterSource)
        assertEquals(PosterSource.BETTER_POSTERS, repo.settings.first().resetAppearance().posterSource)
    }
}
