package org.imdtv.iptvtv.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.intercept.Interceptor
import coil.request.ErrorResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.model.StreamFormat
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.LastChannelOnStart
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.data.settings.StartScreen
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.data.source.MatflixConfig
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.themeOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class HomeBrandedPreviewAndSetupNavTest {
    val rule = createComposeRule()

    @get:Rule val chain: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(rule)

    @After
    fun tearDown() {
        Coil.reset()
    }

    private fun installFailingCoil() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val interceptor = Interceptor { chain ->
            ErrorResult(null, chain.request, IOException("HTTP 404"))
        }
        Coil.setImageLoader(
            ImageLoader.Builder(app)
                .components { add(interceptor) }
                .build(),
        )
    }

    @Test
    fun brandedPlaceholderRendersLogoWithoutTvGuidePlaceholderText() {
        rule.setContent {
            CompositionLocalProvider(LocalTheme provides themeOf(ThemeId.CELESTIAL_GLASS)) {
                Box(Modifier.size(640.dp, 360.dp)) {
                    HeroArtView(
                        art = HeroArt.brandedPlaceholder(),
                        logoSource = listOf(LogoKind.PLAYLIST),
                    )
                }
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("heroBrandedPlaceholder").assertIsDisplayed()
        rule.onNodeWithTag("heroBrandedLogo").assertIsDisplayed()
        rule.onNodeWithText("TV Guide").assertDoesNotExist()
        rule.onNodeWithText("View all").assertDoesNotExist()
    }

    @Test
    fun heroMediaWindowFadesBetweenBrandedPlaceholderAndActiveVideoPlayback() {
        val app = ApplicationProvider.getApplicationContext<IptvApp>()
        var playing by mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(LocalTheme provides themeOf(ThemeId.CELESTIAL_GLASS)) {
                Box(Modifier.size(640.dp, 360.dp)) {
                    HeroMediaWindow(
                        art = HeroArt.brandedPlaceholder(),
                        logoSource = listOf(LogoKind.PLAYLIST),
                        player = app.container.playerManager,
                        video = playing,
                        fadeInto = ScreenBackground.HOME,
                    )
                }
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("heroBrandedPlaceholder").assertIsDisplayed()
        rule.onNodeWithTag("heroVideo").assertDoesNotExist()

        rule.runOnUiThread { playing = true }
        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithTag("heroVideo").assertIsDisplayed(); true }.getOrDefault(false)
        }

        rule.runOnUiThread { playing = false }
        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithTag("heroBrandedPlaceholder").assertIsDisplayed(); true }.getOrDefault(false)
        }
    }

    @Test
    fun vodArtWithBrokenPosterAndBrandedPlaceholderFallsBackToMatflixLogo() {
        installFailingCoil()
        val brokenPoster = "https://images.example/missing_poster.jpg"
        rule.setContent {
            CompositionLocalProvider(LocalTheme provides themeOf(ThemeId.CELESTIAL_GLASS)) {
                Box(Modifier.size(640.dp, 360.dp)) {
                    HeroArtView(
                        art = HeroArt(
                            key = "vod/1/$brokenPoster",
                            image = brokenPoster,
                            channel = null,
                            name = null,
                            title = null,
                            brandedPlaceholder = true,
                        ),
                        logoSource = listOf(LogoKind.PLAYLIST),
                    )
                }
            }
        }

        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithTag("heroBrandedPlaceholder").assertIsDisplayed(); true }.getOrDefault(false)
        }
        rule.onNodeWithTag("heroBrandedLogo").assertIsDisplayed()
    }

    @Test
    fun guideHeroArtPreservesChannelAndProgrammeNamesWhenNoArtworkExists() {
        rule.setContent {
            CompositionLocalProvider(LocalTheme provides themeOf(ThemeId.CELESTIAL_GLASS)) {
                Box(Modifier.size(640.dp, 360.dp)) {
                    HeroArtView(
                        art = HeroArt(
                            key = "ch/1",
                            image = null,
                            channel = null,
                            name = "BBC One",
                            title = "News at Ten",
                            brandedPlaceholder = false,
                        ),
                        logoSource = listOf(LogoKind.PLAYLIST),
                    )
                }
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("heroBrandedPlaceholder").assertDoesNotExist()
        rule.onNodeWithText("BBC One").assertIsDisplayed()
        rule.onNodeWithText("News at Ten").assertIsDisplayed()
    }

    @Test
    fun setupCompleteDestinationOpensHomeAfterFirstSetupWithoutBreakingReturningStartupPrefs() {
        // First-time setup always lands on Home when the active theme supports Home (even if startScreen is GUIDE).
        val (firstTab, firstStack) = setupCompleteDestination(
            isFirstSetup = true,
            settings = AppSettings(startScreen = StartScreen.GUIDE, theme = ThemeId.CELESTIAL_GLASS),
            homeAvailable = true,
        )
        assertEquals(Tab.HOME, firstTab)
        assertEquals(listOf(Screen.Home), firstStack)

        // Theme without Home (e.g. Celestial Retro) safely falls back to Live TV guide.
        val (retroTab, retroStack) = setupCompleteDestination(
            isFirstSetup = true,
            settings = AppSettings(theme = ThemeId.CELESTIAL_RETRO),
            homeAvailable = false,
        )
        assertEquals(Tab.LIVE, retroTab)
        assertEquals(listOf(Screen.Live), retroStack)

        // Adding another playlist from Settings respects the user's configured start screen preference.
        val (settingsGuideTab, settingsGuideStack) = setupCompleteDestination(
            isFirstSetup = false,
            settings = AppSettings(startScreen = StartScreen.GUIDE, theme = ThemeId.CELESTIAL_GLASS),
            homeAvailable = true,
        )
        assertEquals(Tab.LIVE, settingsGuideTab)
        assertEquals(listOf(Screen.Live), settingsGuideStack)

        // Returning users' startup preferences via startStack remain completely unaffected.
        assertEquals(
            listOf(Screen.Live),
            startStack(
                hasProvider = true,
                s = AppSettings(startScreen = StartScreen.GUIDE, lastChannelOnStart = LastChannelOnStart.OFF),
                lastChannelExists = true,
                homeAvailable = true,
            ),
        )
        assertEquals(
            listOf(Screen.Home),
            startStack(
                hasProvider = true,
                s = AppSettings(startScreen = StartScreen.HOME, lastChannelOnStart = LastChannelOnStart.HOME_PREVIEW),
                lastChannelExists = true,
                homeAvailable = true,
            ),
        )
    }

    @Test
    fun firstTimeSetupCompletionPersistsFavouritesClearsSetupStackAndLandsOnHomeWithoutAutoplay() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<IptvApp>()
        runCatching { androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build()) }
        val c = app.container
        c.prefs.edit { it.clear() }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { c.db.clearAllTables() }

        val providerId = c.providerRepository.add(
            ProviderEntity(
                name = MatflixConfig.XTREAM_PLAYLIST_NAME,
                type = ProviderType.XTREAM,
                url = MatflixConfig.XTREAM_SERVER_URL,
                username = "demo",
                password = "secret",
                userAgent = null,
                streamFormat = StreamFormat.TS,
                epgOverrideUrls = emptyList(),
                lastSync = System.currentTimeMillis(),
            ),
        )
        c.db.categoryDao().upsert(
            listOf(CategoryEntity(id = 10L, providerId = providerId, kind = Kind.LIVE, remoteId = "10", name = "UK")),
        )
        c.db.channelDao().upsert(
            listOf(
                ChannelEntity(id = 101L, providerId = providerId, categoryId = 10L, remoteId = "101", name = "BBC One", logo = null, number = 1, tvgId = null, streamUrl = "http://127.0.0.1:9/101.ts"),
                ChannelEntity(id = 102L, providerId = providerId, categoryId = 10L, remoteId = "102", name = "ITV 1", logo = null, number = 2, tvgId = null, streamUrl = "http://127.0.0.1:9/102.ts"),
            ),
        )

        val vm = AppViewModel(app)
        val deadlineInit = System.currentTimeMillis() + 5_000
        while (vm.stack.value == listOf(Screen.Loading) && System.currentTimeMillis() < deadlineInit) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }

        // Simulate being at the end of first-time setup after playlist load, picking favourites, then completing setup.
        vm.stack.value = listOf(Screen.Setup())
        vm.form.value = FormState(providerId = providerId, job = FormJob.ADD)
        vm.pickFavourites(listOf(101L, 102L))
        vm.done()

        val deadlineDone = System.currentTimeMillis() + 5_000
        while (vm.stack.value != listOf(Screen.Home) && System.currentTimeMillis() < deadlineDone) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }

        assertEquals(Tab.HOME, vm.tab.value)
        assertEquals(listOf(Screen.Home), vm.stack.value)
        // Setup wizard is completely removed from the back stack.
        assertFalse(vm.back())
        assertEquals(listOf(Screen.Home), vm.stack.value)
        // Active playlist and picked favourites were persisted before arriving on Home.
        assertEquals(providerId, c.providerRepository.activeProviderId.first())
        val savedFavs = c.db.favouriteDao().list(providerId, Kind.LIVE).map { it.itemId }
        assertEquals(setOf(101L, 102L), savedFavs.toSet())
        // No channel auto-play is triggered on setup completion.
        assertNull(vm.startChannel.value)
        assertNull(vm.player.playingUrl.value)

        // Also verify completing the optional Stremio onboarding step preserves the primary Xtream playlist and enters Home.
        val stremioId = c.providerRepository.add(
            ProviderEntity(
                name = "Stremio",
                type = ProviderType.STREMIO,
                url = "https://api.strem.io",
                username = "",
                password = "AUTH_KEY",
                userAgent = null,
                streamFormat = StreamFormat.TS,
                epgOverrideUrls = emptyList(),
                lastSync = System.currentTimeMillis(),
                contentOff = Kind.LIVE.name,
            ),
        )
        c.providerRepository.setActive(stremioId)
        vm.stack.value = listOf(Screen.Setup())
        vm.form.value = FormState(providerId = providerId, job = FormJob.ADD, stremioOffer = true)
        vm.completeStremioOnboarding()

        val deadlineStremio = System.currentTimeMillis() + 5_000
        while (vm.stack.value != listOf(Screen.Home) && System.currentTimeMillis() < deadlineStremio) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }

        assertEquals(Tab.HOME, vm.tab.value)
        assertEquals(listOf(Screen.Home), vm.stack.value)
        assertEquals(providerId, c.providerRepository.activeProviderId.first())
        assertNull(vm.startChannel.value)
        assertNull(vm.player.playingUrl.value)
    }
}
