package org.imdtv.iptvtv.ui.vod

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
import kotlinx.coroutines.flow.first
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

/** An add-on title's page: Play lists its streams; picking one plays it full screen. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-xhdpi")
class VodDetailStreamTest {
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

    @Test fun pickedStreamPlays() {
        val appVm = androidx.lifecycle.ViewModelProvider(rule.activity)[org.imdtv.iptvtv.ui.AppViewModel::class.java]
        val vod = androidx.lifecycle.ViewModelProvider(rule.activity)[VodViewModel::class.java]
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 60_000 && appVm.stack.value.firstOrNull() is org.imdtv.iptvtv.ui.Screen.Loading) { runCatching { rule.waitUntil(250) { false } }; Thread.sleep(20) }
        val item = VodItem(VodViewModel.addonItemId(Kind.MOVIE, "tt1"), Kind.MOVIE, "tt1", "Addon Film", null, null, null, null,
            "${org.imdtv.iptvtv.data.source.STREMIO_PLAY}movie/tt1", VodViewModel.ADDONS_PROVIDER)
        rule.runOnUiThread { appVm.open(item) }
        waitFor(20_000) { appVm.stack.value.last() is org.imdtv.iptvtv.ui.Screen.Detail }
        waitFor(20_000) { focused().isNotEmpty() }
        val c = ApplicationProvider.getApplicationContext<IptvApp>().container
        val stream = org.imdtv.iptvtv.data.addons.AddonStream("Stream 1", null, "http://127.0.0.1:9/picked.mp4", null, emptyList())
        /** OK on Play, an add-on answers with one stream, OK on it in the list (real key presses, as on the remote). */
        fun pick() {
            press(Key.DirectionCenter) // Play
            waitFor(20_000) { vod.streamChoice.value != null && rule.onAllNodes(isRoot()).fetchSemanticsNodes().size == 2 }
            rule.runOnUiThread {
                val groups = listOf(org.imdtv.iptvtv.data.addons.StreamGroup("A", org.imdtv.iptvtv.data.addons.StreamGroup.State.DONE, listOf(stream)))
                vod.streamChoice.value = vod.streamChoice.value!!.copy(groups = groups, asked = true,
                    ranked = org.imdtv.iptvtv.data.addons.SourceRanking.rank(groups, org.imdtv.iptvtv.data.addons.SourcePrefs()))
            }
            Thread.sleep(500); rule.waitForIdle()
            press(Key.DirectionCenter)
            waitFor(20_000) { vod.streamChoice.value == null }
        }
        // Playback › External player on: the picked stream goes to the other app, never played here behind the page
        // (it was: sound with no picture, the page still showing). Here no app can open it: a notice, nothing plays.
        runBlocking { c.settings.update { it.copy(externalPlayer = true) } }
        waitFor(5_000) { runBlocking { c.settings.settings.first().externalPlayer } }
        pick()
        Thread.sleep(2500); rule.waitForIdle()
        assertTrue(appVm.stack.value.last() is org.imdtv.iptvtv.ui.Screen.Detail)
        assertTrue(c.playerManager.playingUrl.value != "http://127.0.0.1:9/picked.mp4")
        // Off: full screen in the app's player.
        runBlocking { c.settings.update { it.copy(externalPlayer = false) } }
        waitFor(20_000) { focused().isNotEmpty() && rule.onAllNodes(isRoot()).fetchSemanticsNodes().size == 1 }
        pick()
        waitFor(20_000) { appVm.stack.value.last() is org.imdtv.iptvtv.ui.Screen.Player }
        assertEquals("http://127.0.0.1:9/picked.mp4", c.playerManager.playingUrl.value)
    }
}
