package org.imdtv.iptvtv.ui.live

import androidx.compose.ui.input.key.Key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-xhdpi")
class PlayerOsdTest {
    val rule = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()
    @get:Rule val chain: org.junit.rules.RuleChain = org.junit.rules.RuleChain.outerRule(object : org.junit.rules.ExternalResource() {
        override fun before() {
            val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
            org.robolectric.Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(android.content.ComponentName(app, androidx.activity.ComponentActivity::class.java))
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false) // a TV isn't in touch mode
            runCatching { androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build()) }
        }
    }).around(rule)
    private val calls = mutableListOf<String>()
    private fun actions() = OsdActions({ calls += "record" }, { calls += "stop" }, { calls += "play" }, { calls += "guide" }, { calls += "multi" },
        { calls += "more" }, { calls += "close" })
    private fun info(live: Boolean, record: Boolean, recording: Boolean = false) = OsdInfo(null, emptyList(), "Gangs of London", "S3:E1", listOf("18", "HD"),
        GuideProgramme("Gangs of London", null, null, System.currentTimeMillis() - 20 * 60_000, System.currentTimeMillis() + 40 * 60_000), "Sky Atlantic", recording, record, paused = false)

    @Test fun liveFocusesPlayAndButtonsActInOrder() {
        rule.setContent { PlayerOsd(info(live = true, record = true, recording = true), actions()) }
        rule.waitForIdle()
        rule.onNodeWithTag("osd_PLAY").assertIsFocused()
        rule.onNodeWithTag("osdRec").assertExists()
        rule.onNodeWithTag("osdEpisode").assertExists()
        fun key(k: Key) { rule.onRoot().performKeyInput { pressKey(k) }; rule.waitForIdle() }
        key(Key.DirectionCenter); key(Key.DirectionLeft); key(Key.DirectionCenter); key(Key.DirectionLeft); key(Key.DirectionCenter)
        key(Key.DirectionRight); key(Key.DirectionRight); key(Key.DirectionRight); key(Key.DirectionCenter); key(Key.DirectionRight); key(Key.DirectionCenter)
        // The label sits under the focused button (Multiview now), not the middle of the row.
        fun centre(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center.x
        assertEquals(centre("osd_MULTIVIEW"), centre("osdLabel_MULTIVIEW"), 1f)
        key(Key.DirectionLeft); key(Key.DirectionLeft); key(Key.DirectionLeft); key(Key.DirectionLeft)
        rule.mainClock.advanceTimeBy(300)
        assertEquals(centre("osd_RECORD"), centre("osdLabel_RECORD"), 1f)
        rule.onNodeWithTag("osdLabel_MULTIVIEW", useUnmergedTree = true).assertDoesNotExist()
        screenshot("osd-live")
        key(Key.DirectionDown)
        assertEquals(listOf("play", "stop", "record", "guide", "multi", "more"), calls)
    }

    /** A look at it (only with HOME_SCREENS set; not part of the checks). */
    private fun screenshot(name: String) = runCatching {
        val dir = System.getenv("HOME_SCREENS") ?: return@runCatching
        val v = rule.activity.window.decorView
        val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(android.graphics.Canvas(b).also { it.drawColor(0xFF6A7A8A.toInt()) }) }
        java.io.File(dir).mkdirs()
        java.io.File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun noRecordButtonWhenRecordingIsOff() {
        rule.setContent { PlayerOsd(info(live = true, record = false), actions()) }
        rule.waitForIdle()
        rule.onNodeWithTag("osd_RECORD").assertDoesNotExist()
        rule.onNodeWithTag("osd_PLAY").assertIsFocused()
        screenshot("osd-no-record")
    }

    @Test fun rewindAndForwardWithLivePauseAndLiveOnlyWhenBehind() {
        var behind by androidx.compose.runtime.mutableStateOf(0L)
        rule.setContent {
            PlayerOsd(OsdInfo(null, emptyList(), "Gangs of London", null, emptyList(), null, "Sky", recording = false, recordButton = false, paused = false,
                shift = true, behindMs = { behind }), OsdActions({}, {}, { calls += "play" }, {}, {}, {}, {}, onRewind = { calls += "rew" },
                onForward = { calls += "ff" }, onLive = { calls += "live" }))
        }
        rule.waitForIdle()
        rule.onNodeWithTag("osd_REWIND").assertExists()
        rule.onNodeWithTag("osd_FORWARD").assertExists()
        rule.onNodeWithTag("osd_LIVE").assertDoesNotExist() // at the live edge
        fun key(k: Key) { rule.onRoot().performKeyInput { pressKey(k) }; rule.waitForIdle() }
        key(Key.DirectionLeft); key(Key.DirectionCenter) // Rewind
        key(Key.DirectionRight); key(Key.DirectionRight); key(Key.DirectionCenter) // Fast-forward
        behind = 32_000L
        // Read on the OSD's once-a-second tick.
        rule.waitUntil(10_000) { rule.mainClock.advanceTimeBy(250); rule.onAllNodes(androidx.compose.ui.test.hasTestTag("osd_LIVE")).fetchSemanticsNodes().isNotEmpty() }
        key(Key.DirectionRight)
        screenshot("osd-live-rewind")
        key(Key.DirectionCenter) // LIVE
        assertEquals(listOf("rew", "ff", "live"), calls)
        rule.onNodeWithTag("osd_PLAY").assertIsFocused() // not left nowhere when LIVE goes
    }

    @Test fun noRewindWithoutLivePause() {
        rule.setContent { PlayerOsd(info(live = true, record = false), actions()) }
        rule.waitForIdle()
        rule.onNodeWithTag("osd_REWIND").assertDoesNotExist()
        rule.onNodeWithTag("osd_LIVE").assertDoesNotExist()
    }

    @Test fun seekStepsSpeedUpWhileHeldAndStopAtLiveAndTheOldestKept() {
        assertEquals(10_000L, seekStep(0)); assertEquals(30_000L, seekStep(10)); assertEquals(60_000L, seekStep(25)); assertEquals(300_000L, seekStep(60))
        assertEquals(70_000L, seekTo(60_000, 1, 0, 600_000))
        assertEquals("forward stops at live", 0L, seekTo(5_000, -1, 0, 600_000))
        assertEquals("back stops at the oldest kept", 600_000L, seekTo(595_000, 1, 0, 600_000))
    }

    @Test fun seekBarUpFromTheButtonsLeftRightThenOneJumpDownBack() {
        val seeks = mutableListOf<Long>()
        var busy = false
        val now = System.currentTimeMillis()
        val prog = GuideProgramme("Gangs of London", null, null, now - 20 * 60_000, now + 40 * 60_000)
        rule.setContent {
            PlayerOsd(OsdInfo(null, emptyList(), "Gangs of London", null, emptyList(), prog, "Sky", recording = false, recordButton = false, paused = true,
                shift = true, behindMs = { 120_000L }, kept = { 120_000L to 600_000L }, programmeAt = { prog }),
                OsdActions({}, {}, { calls += "play" }, {}, {}, {}, {}, onLive = { calls += "live" }, onSeekBehind = { seeks += it }, onBusy = { busy = it }))
        }
        rule.waitForIdle()
        fun key(k: Key) { rule.onRoot().performKeyInput { pressKey(k) }; rule.waitForIdle() }
        key(Key.DirectionUp)
        rule.onNodeWithTag("osdSeekBar").assertIsFocused()
        assertTrue("the OSD stays open on the bar", busy)
        key(Key.DirectionLeft); key(Key.DirectionLeft); key(Key.DirectionLeft); key(Key.DirectionRight)
        assertTrue("no jump while choosing", seeks.isEmpty())
        rule.onNodeWithTag("osdBehindLive", useUnmergedTree = true).assertExists()
        screenshot("osd-seek-bar-choosing")
        rule.mainClock.advanceTimeBy(SEEK_SETTLE_MS + 100); rule.waitForIdle()
        assertEquals("one jump, 3 back and 1 forward from 2 min behind", listOf(140_000L), seeks)
        key(Key.DirectionDown)
        rule.onNodeWithTag("osd_PLAY").assertIsFocused()
        screenshot("osd-seek-bar")
    }

    @Test fun noSeekBarWithNothingKept() {
        rule.setContent {
            PlayerOsd(OsdInfo(null, emptyList(), "Gangs of London", null, emptyList(), null, "Sky", recording = false, recordButton = false, paused = false,
                shift = true, kept = { 0L to 0L }), actions())
        }
        rule.waitForIdle()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }; rule.waitForIdle()
        rule.onNodeWithTag("osdSeekBar").assertDoesNotExist()
        rule.onNodeWithTag("osd_PLAY").assertIsFocused()
    }
}
