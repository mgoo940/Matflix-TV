package org.imdtv.iptvtv.ui.vod

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.foundation.layout.fillMaxSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The movie/series player's controls: title block, buttons, seek bar (one seek once Left/Right stop), menus, Next and Sources. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-xhdpi")
class VodOsdTest {
    val rule = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()
    @get:Rule val chain: org.junit.rules.RuleChain = org.junit.rules.RuleChain.outerRule(object : org.junit.rules.ExternalResource() {
        override fun before() {
            val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
            org.robolectric.Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(android.content.ComponentName(app, androidx.activity.ComponentActivity::class.java))
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        }
    }).around(rule)

    private val calls = mutableListOf<String>()
    private val seeks = mutableListOf<Long>()
    private val clock = VodClock(3_252_000, 10_463_000, 3_600_000, playing = true, badges = listOf(VodBadge("1080p"), VodBadge("HDR10", gold = true), VodBadge("5.1 EAC3"), VodBadge("EN")))
    private fun actions() = VodOsdActions(onPlayPause = { calls += "play" }, onSeekTo = { seeks += it }, onNext = { calls += "next" },
        onAudio = { calls += "audio" }, onSubtitles = { calls += "subs" }, onSources = { calls += "sources" }, onSettings = { calls += "settings" })
    private fun screenshot(name: String) = runCatching {
        val dir = System.getenv("HOME_SCREENS") ?: return@runCatching
        val v = rule.activity.window.decorView
        val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(android.graphics.Canvas(b).also { it.drawColor(0xFF4A5866.toInt()) }) }
        java.io.File(dir).mkdirs()
        java.io.File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun key(k: Key) { rule.onRoot().performKeyInput { pressKey(k) }; rule.waitForIdle() }

    @Test fun titleBlockButtonsAndOneSeekFromTheBar() {
        rule.setContent {
            VodOsd(VodOsdInfo("The Pacific Shore", "SERIES · SEASON 2", "S2:E4 · You Can See Everything", "2024 · Drama · ★ 8.1", hasNext = true, hasSources = true),
                { clock }, actions())
        }
        rule.waitForIdle()
        rule.onNodeWithTag("vodTitle").assertTextContains("The Pacific Shore")
        rule.onNodeWithTag("vodEpisode").assertTextContains("S2:E4", substring = true)
        rule.onNodeWithTag("vodBadges").assertExists()
        rule.onNodeWithTag("vod_PLAY").assertIsFocused()
        screenshot("vod-osd")
        rule.onNodeWithTag("vod_NEXT").assertExists(); rule.onNodeWithTag("vod_SOURCES").assertExists()
        key(Key.DirectionCenter) // Pause
        key(Key.DirectionLeft); key(Key.DirectionCenter) // −10
        key(Key.DirectionRight); key(Key.DirectionRight); key(Key.DirectionCenter) // +30
        assertEquals(listOf("play"), calls)
        assertEquals(listOf(3_242_000L, 3_282_000L), seeks)
        // Up to the bar: Left ×3, Right ×1 → one seek 20 s back, once the keys stop.
        seeks.clear()
        key(Key.DirectionUp)
        rule.onNodeWithTag("vodSeekBar").assertIsFocused()
        key(Key.DirectionLeft); key(Key.DirectionLeft); key(Key.DirectionLeft); key(Key.DirectionRight)
        assertTrue("no seek while choosing", seeks.isEmpty())
        rule.onNodeWithTag("vodSeekTime", useUnmergedTree = true).assertTextContains("53:52")
        screenshot("vod-osd-seeking")
        rule.mainClock.advanceTimeBy(org.imdtv.iptvtv.ui.live.SEEK_SETTLE_MS + 100); rule.waitForIdle()
        assertEquals(listOf(3_232_000L), seeks)
        key(Key.DirectionDown)
        rule.onNodeWithTag("vod_PLAY").assertIsFocused()
        // Right along the row: Forward, Next, Audio, Subtitles, Sources, Settings.
        repeat(2) { key(Key.DirectionRight) }; key(Key.DirectionCenter)
        repeat(1) { key(Key.DirectionRight) }; key(Key.DirectionCenter)
        key(Key.DirectionRight); key(Key.DirectionCenter)
        key(Key.DirectionRight); key(Key.DirectionCenter)
        key(Key.DirectionRight); key(Key.DirectionCenter)
        assertEquals(listOf("play", "next", "audio", "subs", "sources", "settings"), calls)
    }

    @Test fun noNextOrSourcesForAMovieFromAPlaylistAndUpNextOnlyWhenGiven() {
        rule.setContent { VodOsd(VodOsdInfo("Film", "MOVIE"), { clock }, actions()) }
        rule.waitForIdle()
        rule.onNodeWithTag("vod_NEXT").assertDoesNotExist()
        rule.onNodeWithTag("vod_SOURCES").assertDoesNotExist()
        rule.onNodeWithTag("vodUpNext").assertDoesNotExist()
        rule.onNodeWithTag("vodLeft").assertTextContains("-2:00:11")
    }

    @Test fun openedByLeftFocusesTheBarWithAStepBack() {
        rule.setContent { VodOsd(VodOsdInfo("Film"), { clock }, actions(), seekFirst = -1) }
        rule.waitForIdle()
        rule.onNodeWithTag("vodSeekBar").assertIsFocused()
        rule.mainClock.advanceTimeBy(org.imdtv.iptvtv.ui.live.SEEK_SETTLE_MS + 100); rule.waitForIdle()
        assertEquals(listOf(3_242_000L), seeks)
    }

    @Test fun badgesFromTheFormats() {
        val v = androidx.media3.common.Format.Builder().setHeight(1080).setSampleMimeType(androidx.media3.common.MimeTypes.VIDEO_H265)
            .setColorInfo(androidx.media3.common.ColorInfo.Builder().setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_ST2084).build()).build()
        val a = androidx.media3.common.Format.Builder().setChannelCount(6).setSampleMimeType(androidx.media3.common.MimeTypes.AUDIO_E_AC3).setLanguage("eng").build()
        assertEquals(listOf("1080p", "HDR10", "HEVC", "5.1 EAC3", "EN", "CC"), vodBadges(v, a, hasSubtitles = true).map { it.text })
        assertEquals("54:12", duration(3_252_000)); assertEquals("2:00:11", duration(7_211_000))
    }

    @Test fun episodesButtonAndPanelOpenOnTheOnePlayingAndPlayAPick() {
        var picked: String? = null
        val eps = (1..6).map { n -> org.imdtv.iptvtv.data.model.Episode("e$n", if (n <= 4) 1 else 2, if (n <= 4) n else n - 4, "Episode title $n", "Plot $n", null, null, "stremio:series/tt:$n") }
        rule.setContent {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                VodOsd(VodOsdInfo("Show", hasEpisodes = true), { clock }, actions())
                EpisodesPanel(eps, "e3", onPick = { picked = it.remoteId }, modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.CenterEnd))
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("vod_EPISODES").assertExists()
        rule.onNodeWithTag("episode_e3").assertIsFocused() // opens on the one playing
        key(Key.DirectionDown); key(Key.DirectionCenter)
        assertEquals("e4", picked)
        rule.onNodeWithTag("episodesSeason_2").assertExists()
    }
}
