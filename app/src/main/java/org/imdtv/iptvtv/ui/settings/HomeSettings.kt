@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package org.imdtv.iptvtv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.settings.HOME_ROW_ITEMS
import org.imdtv.iptvtv.data.settings.HomeRow
import org.imdtv.iptvtv.data.settings.HomeRowEntry
import org.imdtv.iptvtv.data.settings.HomeRows
import org.imdtv.iptvtv.data.settings.StartScreen

/**
 * Settings › Home: Start screen, the rows (OK shows or hides one; Move picks it up: Up/Down move it, OK drops it, Back
 * puts it back, as Settings › Top menu), Reset, Background image, Items per row, and clearing Continue watching and the
 * recent channels (each asks once more first).
 */
@Composable
fun HomeSettingsRows(vm: SettingsViewModel, first: Modifier) {
    val s by vm.settings.collectAsState()
    val saved = HomeRows.normalized(s.homeRows)
    fun save(list: List<HomeRowEntry>) = vm.update { it.copy(homeRows = list) }
    var moving by remember { mutableStateOf<String?>(null) }
    // While a row is picked up the page moves its own copy, saving each step (fast presses mustn't move from an old order).
    var draft by remember { mutableStateOf<List<HomeRowEntry>?>(null) }
    val rows = draft ?: saved
    var before by remember { mutableStateOf<List<HomeRowEntry>>(emptyList()) }
    // Each row's focus: Move hands focus to its row before the Move buttons go (a focused button removed from the
    // screen left focus nowhere, and the next key put it on the Settings menu: the bug where Move did nothing).
    val rowFocus = remember { HashMap<String, FocusRequester>() }
    fun focusOf(id: String) = rowFocus.getOrPut(id) { FocusRequester() }
    // ...and its scroll: a row moved by a key (not by a focus move) isn't scrolled to by itself, so after a few steps up it
    // went out of the page's view, still focused but unseen (moving looked stuck after two steps).
    val rowView = remember { HashMap<String, androidx.compose.foundation.relocation.BringIntoViewRequester>() }
    fun viewOf(id: String) = rowView.getOrPut(id) { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    var confirm by remember { mutableStateOf<String?>(null) } // "reset", "continue" or "recent": OK again to do it
    BackHandler(enabled = moving != null) { save(before); moving = null; draft = null }
    // The moved row keeps focus as it changes place.
    LaunchedEffect(moving, rows.indexOfFirst { it.id == moving }) {
        moving?.let { id -> withFrameNanos { }; runCatching { focusOf(id).requestFocus() }; runCatching { viewOf(id).bringIntoView() } }
    }

    ChoiceRow(stringResource(R.string.set_h_start), stringResource(R.string.set_h_start_expl), StartScreen.entries, s.startScreen, { stringResource(it.labelRes) }, first) { v ->
        vm.update { it.copy(startScreen = v) }
    }
    Text(stringResource(R.string.set_h_rows), fontSize = 15.sp, color = Color.White, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
    rows.forEach { e -> androidx.compose.runtime.key(e.id) { // by row, not place: focus follows a row as it moves or goes back
        val row = HomeRow.entries.first { it.name == e.id }
        val isMoving = moving == e.id
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingRow(stringResource(row.labelRes), stringResource(if (isMoving) R.string.set_e_moving else if (e.on) R.string.set_h_shown else R.string.set_h_hidden),
                null, Modifier.weight(1f).bringIntoViewRequester(viewOf(e.id)).focusRequester(focusOf(e.id)).onPreviewKeyEvent { k ->
                    if (!isMoving || k.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (k.key) {
                        Key.DirectionUp -> { val n = HomeRows.move(rows, e.id, -1); draft = n; save(n); true }
                        Key.DirectionDown -> { val n = HomeRows.move(rows, e.id, 1); draft = n; save(n); true }
                        Key.DirectionLeft, Key.DirectionRight -> true
                        else -> false
                    }
                }, toggle = if (isMoving) null else e.on, moving = isMoving) {
                when {
                    isMoving -> { moving = null; draft = null } // drop: already saved step by step
                    moving == null -> save(rows.map { if (it.id == e.id) it.copy(on = !it.on) else it })
                }
            }
            if (moving == null) PillButton(stringResource(R.string.set_h_move)) {
                runCatching { focusOf(e.id).requestFocus() } // first: this button is about to go
                before = rows; draft = rows; moving = e.id; confirm = null
            }
        }
    } }
    SettingRow(stringResource(R.string.set_h_reset_home), stringResource(if (confirm == "reset") R.string.set_h_confirm else R.string.set_h_reset_expl), null) {
        if (confirm == "reset") { save(emptyList()); confirm = null; moving = null } else confirm = "reset"
    }
    SwitchRow(stringResource(R.string.set_h_hero_image), stringResource(R.string.set_h_hero_image_expl), s.homeHeroImage) { on -> vm.update { it.copy(homeHeroImage = on) } }
    // Home's own logo size; the TV guide's is Appearance › Live TV › Header channel logo.
    ChoiceRow(stringResource(R.string.set_h_logo_size), stringResource(R.string.set_h_logo_size_expl), org.imdtv.iptvtv.data.settings.HERO_SCALES, s.homeLogoScale,
        { org.imdtv.iptvtv.ui.settings.scaleLabel(it) }, default = org.imdtv.iptvtv.data.settings.AppSettings().homeLogoScale) { v -> vm.update { it.copy(homeLogoScale = v) } }
    SettingRow(stringResource(R.string.set_h_logo_reset), stringResource(R.string.set_h_logo_reset_expl), null,
        enabled = s.homeLogoScale != org.imdtv.iptvtv.data.settings.AppSettings().homeLogoScale) { vm.update { it.copy(homeLogoScale = org.imdtv.iptvtv.data.settings.AppSettings().homeLogoScale) } }
    ChoiceRow(stringResource(R.string.set_h_items), stringResource(R.string.set_h_items_expl), HOME_ROW_ITEMS, s.homeRowItems, { it.toString() }) { n ->
        vm.update { it.copy(homeRowItems = n) }
    }
    SettingRow(stringResource(R.string.set_h_clear_continue), stringResource(if (confirm == "continue") R.string.set_h_confirm else R.string.set_h_clear_continue_expl), null) {
        if (confirm == "continue") { vm.clearContinueWatching(); confirm = null } else confirm = "continue"
    }
    SettingRow(stringResource(R.string.set_h_clear_recent), stringResource(if (confirm == "recent") R.string.set_h_confirm else R.string.set_h_clear_recent_expl), null) {
        if (confirm == "recent") { vm.clearRecentChannels(); confirm = null } else confirm = "recent"
    }
}
