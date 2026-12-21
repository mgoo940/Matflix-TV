package org.imdtv.iptvtv.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.LastChannelOnStart

class StartStackTest {
    @Test fun defaultLastChannelOnStartOpensHomePreviewOrFallsBackToGuide() {
        assertEquals(LastChannelOnStart.HOME_PREVIEW, AppSettings().lastChannelOnStart)
        assertEquals(listOf(Screen.Home), startStack(true, AppSettings(lastLiveChannelId = 5), true, homeAvailable = true))
        assertEquals(listOf(Screen.Live), startStack(true, AppSettings(lastLiveChannelId = 5), true, homeAvailable = false))
    }

    @Test fun explicitFullScreenOpensFullScreenOverGuide() =
        assertEquals(listOf(Screen.Live, Screen.Player("", live = true)), startStack(true, AppSettings(lastChannelOnStart = LastChannelOnStart.FULL_SCREEN, lastLiveChannelId = 5), true))

    @Test fun lastChannelPreviewModesOpenGuideOrHomeWithoutPlayer() {
        assertEquals(listOf(Screen.Live), startStack(true, AppSettings(lastChannelOnStart = LastChannelOnStart.PREVIEW, lastLiveChannelId = 5), true))
        assertEquals(listOf(Screen.Home), startStack(true, AppSettings(lastChannelOnStart = LastChannelOnStart.HOME_PREVIEW, lastLiveChannelId = 5), true, homeAvailable = true))
        assertEquals(listOf(Screen.Live), startStack(true, AppSettings(lastChannelOnStart = LastChannelOnStart.HOME_PREVIEW, lastLiveChannelId = 5), true, homeAvailable = false))
    }

    @Test fun noLastChannelOrSettingOffShowsTheStartScreen() {
        val guide = org.imdtv.iptvtv.data.settings.StartScreen.GUIDE
        assertEquals(listOf(Screen.Live), startStack(true, AppSettings(lastLiveChannelId = null, startScreen = guide), true))
        assertEquals(listOf(Screen.Live), startStack(true, AppSettings(lastChannelOnStart = LastChannelOnStart.OFF, lastLiveChannelId = 5, startScreen = guide), true))
        assertEquals(listOf(Screen.Live), startStack(true, AppSettings(lastLiveChannelId = 5, startScreen = guide), lastChannelExists = false))
        // A new install's default: Home, without starting fullscreen playback when no last channel exists.
        assertEquals(listOf(Screen.Home), startStack(true, AppSettings(lastLiveChannelId = null), true))
    }

    @Test fun noProviderShowsSetup() = assertEquals(listOf(Screen.Setup()), startStack(false, AppSettings(lastLiveChannelId = 5), true))

    @Test fun theOpeningLogoOnlyWhereNoChannelStartsFullScreenAtOnce() {
        assertEquals(false, opensWithLogo(startStack(true, AppSettings(lastChannelOnStart = LastChannelOnStart.FULL_SCREEN, lastLiveChannelId = 5), true)))
        assertEquals(true, opensWithLogo(startStack(true, AppSettings(lastLiveChannelId = 5), true))) // default HOME_PREVIEW
        assertEquals(true, opensWithLogo(startStack(true, AppSettings(lastChannelOnStart = LastChannelOnStart.OFF, lastLiveChannelId = 5), true)))
        assertEquals(true, opensWithLogo(startStack(false, AppSettings(lastLiveChannelId = 5), true))) // first run
        assertEquals(true, opensWithLogo(startStack(true, AppSettings(lastLiveChannelId = null), true)))
    }
}
