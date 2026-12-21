package org.imdtv.iptvtv.ui.home

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import androidx.datastore.preferences.core.edit
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.MainActivity
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.EpgLinkEntity
import org.imdtv.iptvtv.data.db.EpgSourceEntity
import org.imdtv.iptvtv.data.db.FavouriteEntity
import org.imdtv.iptvtv.data.db.MovieEntity
import org.imdtv.iptvtv.data.db.ProgrammeEntity
import org.imdtv.iptvtv.data.db.ProgressEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.model.StreamFormat
import org.imdtv.iptvtv.ui.vod.VodViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Home in the real app on a seeded playlist (a new install: it opens on Home): rows with their cards, focus on the
 * first card, Left/Right along a row, Down to the next, Back to the top row, Up to the Home tab, OK on it changes nothing.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-xhdpi")
class HomeScreenTest {
    val rule = createAndroidComposeRule<MainActivity>()
    private val now = System.currentTimeMillis()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() = runBlocking {
            val app = ApplicationProvider.getApplicationContext<IptvApp>()
            // A TV box isn't in touch mode (Robolectric starts in it, where nothing takes focus before a key press).
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
            runCatching { androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build()) }
            val c = app.container
            // The settings store is shared by the tests in this process: start from a new install's (no last category, channel…).
            c.prefs.edit { it.clear() }
            // Recordings other app-level tests scheduled (shared process): Home here has no Recordings row.
            c.db.openHelper.writableDatabase.execSQL("DELETE FROM recording")
            val p = c.db.providerDao().insert(ProviderEntity(name = "Test", type = ProviderType.M3U, url = "http://127.0.0.1:9/x.m3u", username = null, password = null,
                userAgent = null, streamFormat = StreamFormat.TS, epgOverrideUrls = emptyList(), lastSync = now))
            c.db.categoryDao().upsert(listOf(CategoryEntity(id = 1, providerId = p, kind = Kind.LIVE, remoteId = "1", name = "UK Entertainment"),
                CategoryEntity(id = 2, providerId = p, kind = Kind.LIVE, remoteId = "2", name = "UK Sports", sortOrder = 1),
                CategoryEntity(id = 3, providerId = p, kind = Kind.MOVIE, remoteId = "3", name = "Films")))
            c.db.channelDao().upsert((1..12).map { ChannelEntity(id = it.toLong(), providerId = p, categoryId = if (it > 8) 2 else 1, remoteId = "$it",
                name = if (it > 8) "Sport $it" else "Channel $it", logo = null, number = it, tvgId = null, streamUrl = "http://127.0.0.1:9/$it.ts") })
            (1..8).forEach { c.db.favouriteDao().add(FavouriteEntity(p, Kind.LIVE, it.toLong(), now - it)) }
            listOf(3L, 4L).forEach { c.db.recentDao().record(p, it, now - it * 1000) }
            // A guide: half-hour programmes around now for every channel.
            val s = c.db.epgDao().insertSource(EpgSourceEntity(providerId = p, url = "http://127.0.0.1:9/g.xml", priority = 0))
            c.db.epgDao().upsertLinks((1..12).map { EpgLinkEntity(it.toLong(), s, "x$it", manual = false) })
            val half = 30 * 60_000L; val base = now - now % half - half
            c.db.programmeDao().insertAll((1..12).flatMap { ch -> (0 until 6).map { i -> ProgrammeEntity(sourceId = s, epgChannelKey = ProgrammeEntity.key(s, "x$ch"),
                start = base + i * half, stop = base + (i + 1) * half, title = "Show $ch.$i", desc = "About show $ch.$i", episodeNum = null, icon = null) } })
            c.db.movieDao().upsert((1..6).map { MovieEntity(id = it.toLong(), providerId = p, categoryId = 3, remoteId = "m$it", name = "Film $it", poster = null,
                year = 2020 + it, rating = null, streamUrl = "http://127.0.0.1:9/m$it.mp4", addedAt = it.toLong()) })
            c.db.progressDao().upsert(ProgressEntity(p, Kind.MOVIE, 2, 40 * 60_000L, 120 * 60_000L, now - 1000, false, title = "Film 2"))
            c.db.progressDao().upsert(ProgressEntity(VodViewModel.ADDONS_PROVIDER, Kind.MOVIE, VodViewModel.addonItemId(Kind.MOVIE, "tt1"), 10 * 60_000L,
                100 * 60_000L, now - 5000, false, title = "Addon Film", remoteId = "tt1"))
            c.providerRepository.setActive(p)
            // Seeded before the first start, so it reads as an existing install (TV guide): Home picked as in Settings.
            c.settings.update { it.copy(lastLiveChannelId = null, startScreen = org.imdtv.iptvtv.data.settings.StartScreen.HOME) }
        }
    }).around(rule)

    private fun focused(): String = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes()
        .joinToString { n -> (n.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: "") + "|" + (n.config.getOrNull(SemanticsProperties.TestTag) ?: "") }

    private fun waitFor(ms: Long, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (runCatching(cond).getOrDefault(false)) return
            runCatching { rule.waitUntil(250) { cond() } }
            Thread.sleep(20)
        }
        assertTrue("timed out; focus: ${focused()}", cond())
    }

    private fun press(k: Key, times: Int = 1) = repeat(times) { rule.onAllNodes(isRoot()).onLast().performKeyInput { pressKey(k) }; rule.waitForIdle() }
    private fun has(text: String) = rule.onAllNodes(SemanticsMatcher("t") { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }, true)
        .fetchSemanticsNodes().isNotEmpty()
    /** A card of the row whose keys start with [prefix] is on screen (the row has loaded). */
    private fun loaded(prefix: String) = rule.onAllNodes(SemanticsMatcher("c") { n -> n.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("card_$prefix") == true }, true)
        .fetchSemanticsNodes().isNotEmpty()
    /** Down once the next row's cards are there (a row still loading shows placeholders, which take no focus). */
    private fun downTo(prefix: String) { waitFor(30_000) { loaded(prefix) }; press(Key.DirectionDown); waitFor(20_000) { focused().contains("card_$prefix") } }
    private fun tagLeft(tag: String) = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag), true).fetchSemanticsNodes().first().let {
        rule.onNode(SemanticsMatcher("id") { n -> n.id == it.id }, true).getUnclippedBoundsInRoot().left }

    private fun bounds(tag: String) = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag), true).fetchSemanticsNodes().first().let {
        rule.onNode(SemanticsMatcher("id") { n -> n.id == it.id }, true).getUnclippedBoundsInRoot() }

    @Test fun homeRowsAndFocus() {
        // Open Home (not left to the start screen: the app-level tests share one process, and with it the settings store).
        val appVm0 = androidx.lifecycle.ViewModelProvider(rule.activity)[org.imdtv.iptvtv.ui.AppViewModel::class.java]
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 60_000 && appVm0.stack.value.firstOrNull() is org.imdtv.iptvtv.ui.Screen.Loading) { runCatching { rule.waitUntil(250) { false } }; Thread.sleep(20) }
        rule.runOnUiThread { appVm0.selectTab(org.imdtv.iptvtv.ui.Tab.HOME) }
        waitFor(90_000) { has("On now") && has("Continue watching") }
        // First visit: focus on the first card (TV Guide – View all tile in On now) and the hero filled, with no key pressed.
        waitFor(20_000) { focused().contains("card_on/guide") }
        assertTrue(has("TV Guide"))
        assertTrue(has("View all"))
        waitFor(20_000) { loaded("cw/") && runCatching { bounds("homeHeroTitle") }.isSuccess && runCatching { bounds("heroBrandedPlaceholder") }.isSuccess }
        assertTrue(runCatching { bounds("heroBrandedLogo") }.isSuccess)
        // Default row order: On now is first, Continue watching is second.
        assertTrue(bounds("rowTitle_ON_NOW").top < bounds("rowTitle_CONTINUE").top)
        // One start line: the branding logo's left edge = the hero's, the row titles' and each row's first card's.
        val start = bounds("topLogo").left
        for (tag in listOf("homeHeroTitle", "rowTitle_ON_NOW", "rowTitle_CONTINUE")) assertEquals(tag, start.value, bounds(tag).left.value, .6f)
        assertEquals(start.value, bounds("card_on/guide").left.value, .6f)
        assertEquals(start.value, bounds("card_cw/1/MOVIE/2").left.value, .6f)
        assertEquals(24f, start.value, .6f)
        // Home is the first top menu item.
        assertTrue(tagLeft("menu_HOME") < tagLeft("menu_SEARCH"))
        // Along On now (TV Guide tile + 8 live channel cards), the focused card comes to rest on the start line.
        press(Key.DirectionRight, 3)
        waitFor(20_000) { focused().contains("card_on/3") }
        waitFor(20_000) { kotlin.math.abs(bounds("card_on/3").left.value - 24f) < 1f }
        Thread.sleep(500); rule.waitForIdle()
        screenshot("home-rows")
        // Down: the second row (Continue watching: Film 2 with 80m left, then Addon Film).
        downTo("cw/")
        assertTrue(focused(), focused().contains("Film 2"))
        assertTrue(has("1h 20m left"))
        // The hero follows the card once the highlight rests.
        waitFor(20_000) { rule.onAllNodes(SemanticsMatcher("t") { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Film 2" } == true }, true).fetchSemanticsNodes().size >= 2 }
        press(Key.DirectionRight)
        assertTrue(focused(), focused().contains("Addon Film"))
        // OK on a Continue watching add-on title: its add-ons are asked and the stream list shows over Home (its own window).
        val vod = androidx.lifecycle.ViewModelProvider(rule.activity)[VodViewModel::class.java]
        press(Key.DirectionCenter)
        waitFor(20_000) { vod.streamChoice.value?.title == "Addon Film" && rule.onAllNodes(isRoot()).fetchSemanticsNodes().size == 2 }
        // Closed as Back closes it (a key sent to a dialog's window doesn't reach its Back handling here).
        rule.runOnUiThread { vod.cancelStreams() }
        waitFor(20_000) { rule.onAllNodes(isRoot()).fetchSemanticsNodes().size == 1 && focused().contains("Addon Film") }
        // Down: the third row (Recent channels), then Coming up, Favourite channels (empty Recordings hidden), Recently added movies.
        downTo("rc/")
        assertTrue(has("Recent channels"))
        downTo("up/") // Coming up
        assertTrue(runCatching { bounds("rowTitle_RECORDINGS") }.isFailure) // the row, not the menu's Recordings item
        downTo("fav/") // Favourite channels (no recordings row in between)
        downTo("nm/") // Recently added movies
        press(Key.DirectionUp, 4)
        waitFor(20_000) { focused().contains("card_cw/") }
        // Back: back to the top row's first card (TV Guide tile); again: the top menu (the app's usual Back).
        back()
        waitFor(20_000) { focused().contains("card_on/guide") }
        // Up from the top row: the Home tab. OK on it while on Home doesn't reload it: it goes back down into the rows.
        press(Key.DirectionUp)
        waitFor(20_000) { focused().contains("menu_HOME") }
        val app = androidx.lifecycle.ViewModelProvider(rule.activity)[org.imdtv.iptvtv.ui.AppViewModel::class.java]
        val stack = app.stack.value
        press(Key.DirectionCenter)
        waitFor(20_000) { focused().contains("card_on/guide") }
        assertTrue("Home reloaded: $stack -> ${app.stack.value}", stack === app.stack.value)
        assertEquals(listOf(org.imdtv.iptvtv.ui.Screen.Home), app.stack.value)
        // Down from the menu: back into the rows too, on the top row's first card.
        press(Key.DirectionUp)
        waitFor(20_000) { focused().contains("menu_HOME") }
        press(Key.DirectionDown)
        waitFor(20_000) { focused().contains("card_on/guide") }
        // Selecting the TV Guide tile without active playback opens the Live TV guide cleanly.
        press(Key.DirectionCenter)
        waitFor(20_000) { app.stack.value == listOf(org.imdtv.iptvtv.ui.Screen.Live) && app.tab.value == org.imdtv.iptvtv.ui.Tab.LIVE }
        // The guide's hero window (Home's, shared) shows the highlighted channel's art once focus rests: here its names
        // (no picture or logo in this playlist), so "Show 1.1" is there three times: header, grid cell and window.
        waitFor(20_000) { rule.onAllNodes(SemanticsMatcher("t") { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Show 1.1" } == true }, true).fetchSemanticsNodes().size >= 3 }
        screenshot("guide")
        // Return to Home through the top menu: focus stays on the menu; Down returns to the remembered card (card_on/guide).
        press(Key.DirectionUp)
        waitFor(20_000) { focused().contains("menu_") }
        while (!focused().contains("menu_HOME")) press(Key.DirectionLeft)
        press(Key.DirectionCenter)
        waitFor(20_000) { app.stack.value == listOf(org.imdtv.iptvtv.ui.Screen.Home) && has("TV Guide") }
        Thread.sleep(500); rule.waitForIdle()
        assertTrue(focused(), focused().contains("menu_HOME"))
        waitFor(20_000) { runCatching { bounds("homeHeroTitle") }.isSuccess }
        press(Key.DirectionDown)
        waitFor(20_000) { focused().contains("card_on/guide") }

        // A live channel playing (as after Back from full screen or HOME_PREVIEW startup): its video in the hero window, without a Now playing overlay.
        val live = androidx.lifecycle.ViewModelProvider(rule.activity)[org.imdtv.iptvtv.ui.live.LiveViewModel::class.java]
        val ch3 = runBlocking { ApplicationProvider.getApplicationContext<IptvApp>().container.db.channelDao().get(3)!! }
        rule.runOnUiThread { live.preview(ch3) }
        waitFor(20_000) { live.previewingId.value == 3L }
        waitFor(20_000) { runCatching { bounds("heroVideo") }.isSuccess }
        assertTrue(runCatching { bounds("heroNowPlaying") }.isFailure)
        org.junit.Assert.assertFalse(has(rule.activity.getString(org.imdtv.iptvtv.R.string.home_now_playing, "Channel 3")))
        waitFor(20_000) { live.player.playingUrl.value != null }
        val url = live.player.playingUrl.value
        // Focusing the TV Guide tile while live video plays must NOT stop playback or change the stream.
        press(Key.DirectionRight)
        waitFor(20_000) { focused().contains("card_on/1") }
        press(Key.DirectionLeft)
        waitFor(20_000) { focused().contains("card_on/guide") }
        assertEquals(3L, live.previewingId.value)
        assertEquals(url, live.player.playingUrl.value)
        // Selecting TV Guide – View all while a live stream plays opens the guide preview seamlessly (no fullscreen, no restart).
        press(Key.DirectionCenter)
        waitFor(20_000) { app.stack.value == listOf(org.imdtv.iptvtv.ui.Screen.Live) && app.tab.value == org.imdtv.iptvtv.ui.Tab.LIVE }
        assertEquals(3L, live.previewingId.value)
        assertEquals(url, live.player.playingUrl.value)
        waitFor(20_000) { runCatching { bounds("heroVideo") }.isSuccess }
        // Return to Home: live video still plays without restart; OK on its card (Recent channels) goes full screen on the same stream.
        rule.runOnUiThread { app.selectTab(org.imdtv.iptvtv.ui.Tab.HOME) }
        waitFor(20_000) { app.stack.value == listOf(org.imdtv.iptvtv.ui.Screen.Home) && runCatching { bounds("heroVideo") }.isSuccess }
        assertEquals(url, live.player.playingUrl.value)
        downTo("cw/")
        downTo("rc/")
        while (!focused().contains("card_rc/3")) press(Key.DirectionLeft)
        press(Key.DirectionCenter)
        waitFor(20_000) { app.stack.value.lastOrNull() is org.imdtv.iptvtv.ui.Screen.Player }
        assertEquals(url, live.player.playingUrl.value)
        // Back: Home again, the video still in the window without Now playing overlay.
        back()
        waitFor(20_000) { app.stack.value == listOf(org.imdtv.iptvtv.ui.Screen.Home) && runCatching { bounds("heroVideo") }.isSuccess }
        assertTrue(runCatching { bounds("heroNowPlaying") }.isFailure)
        assertEquals(url, live.player.playingUrl.value)
        // Playback stops: the window goes back to the picture.
        rule.runOnUiThread { live.player.stop() }
        waitFor(20_000) { runCatching { bounds("heroVideo") }.isFailure && runCatching { bounds("heroNowPlaying") }.isFailure }
    }

    /** Back as the remote's (test key input doesn't reach the activity's Back handling). */
    private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }

    /** Draws the window into a PNG for a look (not part of the checks). */
    private fun screenshot(name: String) = runCatching {
        val dir = System.getenv("HOME_SCREENS") ?: return@runCatching
        val v = rule.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
