package org.imdtv.iptvtv.ui.settings

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import androidx.datastore.preferences.core.edit
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.settings.HomeRow
import org.imdtv.iptvtv.data.settings.HomeRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Settings › Home › Move, on the real Settings screen: Move picks the row up (focus stays on it, never back to the
 * Settings menu), Up/Down move it and save, OK drops it, Back puts it back; a long OK on Move doesn't leave the rows.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-xhdpi")
class HomeRowsMoveTest {
    val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<android.app.Application>()
            Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false) // a TV isn't in touch mode
            runCatching { androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build()) }
            // The settings store is shared by the tests in this process: the default rows, as a new install.
            runBlocking { (app as IptvApp).container.prefs.edit { it.clear() } }
        }
    }).around(rule)

    private val app get() = ApplicationProvider.getApplicationContext<IptvApp>()
    private fun order() = runBlocking { HomeRows.normalized(app.container.settings.settings.first().homeRows).map { it.id } }
    private fun focused(): String = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes()
        .joinToString { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: "" }
    private fun press(k: Key, n: Int = 1) = repeat(n) { rule.onRoot().performKeyInput { pressKey(k) }; rule.waitForIdle(); Thread.sleep(30); rule.waitForIdle() }
    private fun settle() { repeat(5) { Thread.sleep(40); rule.waitForIdle() } }

    @Test fun moveUpDownDropAndCancel() {
        val vm = SettingsViewModel(app)
        rule.setContent { SettingsScreen(vm, {}, {}, {}, {}, initialGroup = SettingsGroup.HOME) }
        settle()
        assertEquals(listOf("ON_NOW", "CONTINUE", "RECENT_CHANNELS"), order().take(3))
        val cont = rule.activity.getString(HomeRow.CONTINUE.labelRes)
        // Move on the second row (Continue watching).
        rule.onAllNodesWithText(rule.activity.getString(org.imdtv.iptvtv.R.string.set_h_move))[1].performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        press(Key.DirectionCenter); settle()
        assertTrue("focus: ${focused()}", focused().contains(cont))
        // Up: it moves first, saved at once; focus stays on it.
        press(Key.DirectionUp); settle()
        assertEquals("CONTINUE", order().first())
        assertTrue("focus: ${focused()}", focused().contains(cont))
        press(Key.DirectionUp); settle() // already first: stays
        assertEquals("CONTINUE", order().first())
        press(Key.DirectionDown, 2); settle()
        assertEquals(listOf("ON_NOW", "RECENT_CHANNELS", "CONTINUE"), order().take(3))
        // OK drops it where it is.
        press(Key.DirectionCenter); settle()
        assertEquals(listOf("ON_NOW", "RECENT_CHANNELS", "CONTINUE"), order().take(3))
        assertTrue("focus: ${focused()}", focused().contains(cont))
        // Pick it up again and move it, then Back: back where it was.
        press(Key.DirectionRight); settle() // its Move
        press(Key.DirectionCenter); settle()
        press(Key.DirectionUp, 2); settle()
        assertEquals("CONTINUE", order().first())
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; settle()
        assertEquals(listOf("ON_NOW", "RECENT_CHANNELS", "CONTINUE"), order().take(3))
        assertTrue("focus: ${focused()}", focused().contains(cont))
        // Reset Home layout restores the new default order (On now, Continue watching, Recent channels).
        vm.update { it.copy(homeRows = emptyList()) }
        settle()
        assertEquals(listOf("ON_NOW", "CONTINUE", "RECENT_CHANNELS"), order().take(3))
    }

    @Test fun longOkOnMoveStaysInTheRows() {
        val vm = SettingsViewModel(app)
        rule.setContent { SettingsScreen(vm, {}, {}, {}, {}, initialGroup = SettingsGroup.HOME) }
        settle()
        rule.onAllNodesWithText(rule.activity.getString(org.imdtv.iptvtv.R.string.set_h_move))[0].performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        // A held OK: down, repeats, up.
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis(); val c = android.view.KeyEvent.KEYCODE_DPAD_CENTER
            for (r in 0..4) rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t + r * 50, android.view.KeyEvent.ACTION_DOWN, c, r))
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t + 300, android.view.KeyEvent.ACTION_UP, c, 0))
        }
        settle()
        val onNow = rule.activity.getString(HomeRow.ON_NOW.labelRes)
        assertTrue("focus left the rows: ${focused()}", focused().contains(onNow))
        press(Key.DirectionDown); settle()
        assertEquals(listOf("CONTINUE", "ON_NOW"), order().take(2))
    }

    /** The focused row is inside the window (not scrolled out of sight). */
    private fun assertOnScreen(where: String) {
        val b = rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).getUnclippedBoundsInRoot()
        assertTrue("$where: focused row off screen ${b.top}..${b.bottom}", b.top.value >= -1f && b.bottom.value <= 541f)
    }

    /** The list is longer than the screen: the last row goes all the way to the top and back, focus on it at every step. */
    @Test fun bottomToTopAndBack() {
        val vm = SettingsViewModel(app)
        rule.setContent { SettingsScreen(vm, {}, {}, {}, {}, initialGroup = SettingsGroup.HOME) }
        settle()
        val sport = rule.activity.getString(HomeRow.SPORT_ON_NOW.labelRes)
        val moves = rule.onAllNodesWithText(rule.activity.getString(org.imdtv.iptvtv.R.string.set_h_move))
        moves[moves.fetchSemanticsNodes().size - 1].performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        press(Key.DirectionCenter); settle()
        val n = HomeRow.entries.size
        for (step in 1 until n) {
            press(Key.DirectionUp); settle()
            assertEquals("step $step", n - 1 - step, order().indexOf("SPORT_ON_NOW"))
            assertTrue("step $step focus: ${focused()}", focused().contains(sport))
            assertOnScreen("up $step")
        }
        press(Key.DirectionUp); settle() // at the top: stays, keeps focus
        assertEquals("SPORT_ON_NOW", order().first()); assertTrue(focused(), focused().contains(sport))
        for (step in 1 until n) { press(Key.DirectionDown); settle(); assertTrue("down $step focus: ${focused()}", focused().contains(sport)); assertOnScreen("down $step") }
        assertEquals("SPORT_ON_NOW", order().last())
        press(Key.DirectionCenter); settle()
        assertTrue(focused(), focused().contains(sport))
    }

    /** Settings › Top menu: the last item to the top and back, focused and on screen at every step. */
    @Test fun topMenuBottomToTopAndBack() {
        val vm = SettingsViewModel(app)
        rule.setContent { SettingsScreen(vm, {}, {}, {}, {}, initialGroup = SettingsGroup.TOP_MENU) }
        settle()
        val ids = { runBlocking { org.imdtv.iptvtv.data.settings.TopMenu.normalized(app.container.settings.settings.first().topMenu, org.imdtv.iptvtv.ui.Tab.entries.map { it.name }).map { it.id } } }
        val n = ids().size
        rule.onAllNodes(androidx.compose.ui.test.hasText("$n.")).onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        val last = ids().last()
        press(Key.DirectionCenter); settle() // OK on the item picks it up
        for (step in 1 until n) { press(Key.DirectionUp); settle(); assertEquals("up $step", n - 1 - step, ids().indexOf(last)); assertOnScreen("top menu up $step") }
        assertEquals(last, ids().first())
        for (step in 1 until n) { press(Key.DirectionDown); settle(); assertOnScreen("top menu down $step") }
        assertEquals(last, ids().last())
        press(Key.DirectionCenter); settle()
    }
}
