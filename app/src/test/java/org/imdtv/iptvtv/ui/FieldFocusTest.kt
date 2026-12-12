package org.imdtv.iptvtv.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import org.imdtv.iptvtv.ui.settings.PillButton
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Settings → Addons' URL box: the keyboard's Go, Down and Right at the text's end reach Check in one step. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class FieldFocusTest {
    @get:Rule val rule = createComposeRule()
    private var checks = 0

    private fun form() = rule.setContent {
        var text by remember { mutableStateOf("") }
        val check = remember { FocusRequester() }
        Column {
            Field("URL", text, openOnOk = true, modifier = Modifier.testTag("f"), next = check, imeAction = ImeAction.Go, onDone = { checks++ }) { text = it }
            Row {
                PillButton("Check", Modifier.focusRequester(check).testTag("check")) { }
                PillButton("Cancel", Modifier.testTag("cancel")) { }
            }
        }
    }

    private fun typed(): androidx.compose.ui.test.SemanticsNodeInteraction {
        val f = rule.onNodeWithTag("f")
        f.requestFocus(); f.performKeyInput { pressKey(Key.DirectionCenter) }
        f.performTextInput("https://example.org/manifest.json")
        return f
    }

    @Test fun goOnTheKeyboardChecksAndFocusesCheck() {
        form(); typed().performImeAction()
        rule.onNodeWithTag("check").assertIsFocused()
        assertEquals(1, checks)
    }

    @Test fun rightAtTheEndReachesCheckThenCancel() {
        form(); typed().performKeyInput { pressKey(Key.DirectionRight) }
        rule.onNodeWithTag("check").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        rule.onNodeWithTag("cancel").assertIsFocused()
    }

    @Test fun rightInsideTheTextStillMovesTheCursor() {
        form()
        val f = typed()
        f.performTextInputSelection(TextRange(3))
        f.performKeyInput { pressKey(Key.DirectionRight) }
        f.assertIsFocused()
    }

    @Test fun downReachesCheck() {
        form(); typed().performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithTag("check").assertIsFocused()
        assertEquals(0, checks)
    }
}
