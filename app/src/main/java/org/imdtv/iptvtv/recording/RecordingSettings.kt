package org.imdtv.iptvtv.recording

import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.data.settings.END_LATE
import org.imdtv.iptvtv.data.source.uiText
import org.imdtv.iptvtv.data.settings.START_EARLY
import org.imdtv.iptvtv.ui.MenuFrame
import org.imdtv.iptvtv.ui.MenuItem
import org.imdtv.iptvtv.ui.settings.ChoiceRow
import org.imdtv.iptvtv.ui.settings.EditRow
import org.imdtv.iptvtv.ui.settings.SettingRow
import org.imdtv.iptvtv.ui.settings.SettingsHeading
import org.imdtv.iptvtv.ui.settings.SettingsViewModel
import org.imdtv.iptvtv.ui.settings.SwitchRow

/** Settings › Playback › Recording & live pause, as a page of its own (Back closes it). */
@Composable
fun RecordingPage(vm: SettingsViewModel, modifier: Modifier, first: FocusRequester, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.set_b_group_recording), fontSize = 20.sp, color = Color.White, modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
        RecordingGroupRows(vm, Modifier.focusRequester(first))
    }
}

/** Settings › Recording & live pause: both on one page, sharing one USB drive and one network share login (#131). */
@Composable
fun RecordingGroupRows(vm: SettingsViewModel, first: Modifier) {
    val s by vm.settings.collectAsState()
    val context = LocalContext.current
    var info by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    var free by remember { mutableStateOf<Long?>(null) }
    val drives = remember(s.recordTo, s.shiftTo) { usbDirs(context) }
    val str = { id: Int -> context.getString(id) }
    LaunchedEffect(s.recordingOn, s.recordTo, s.recordUsbPath, s.smbServer, s.smbShare, s.smbFolder, s.smbUser, s.smbPassword) {
        free = null
        if (s.recordingOn && (s.recordTo != RecStorage.SMB || s.smbServer.isNotBlank() && s.smbShare.isNotBlank())) free = vm.recordingFreeBytes(s)
    }
    val usbLabel = stringResource(if (drives.isEmpty()) R.string.vod_rec_usb_none else R.string.vod_rec_usb)
    val storeLabel: @Composable (RecStorage) -> String = { when (it) { RecStorage.INTERNAL -> stringResource(R.string.vod_rec_store_internal_title); RecStorage.USB -> usbLabel
        RecStorage.SMB -> stringResource(R.string.vod_rec_store_smb_title); RecStorage.SERVER -> stringResource(R.string.vod_rec_store_server_title) } }
    // Dispatcharr server is offered when there is a Dispatcharr playlist (or it's already chosen).
    val providers by vm.providers.collectAsState()
    val dispatcharr = providers.filter { it.type == org.imdtv.iptvtv.data.db.ProviderType.DISPATCHARR }
    val recordChoices = RecStorage.entries.filter { it != RecStorage.SERVER || dispatcharr.isNotEmpty() || s.recordTo == RecStorage.SERVER }
    SettingsHeading(R.string.set_h_recording, top = false)
    SwitchRow(stringResource(R.string.vod_rec_title), stringResource(R.string.vod_rec_switch_expl), s.recordingOn, first) { on ->
        if (on) info = true else confirmOff = true
    }
    if (s.recordingOn) ChoiceRow(stringResource(R.string.vod_rec_save_recordings_to), stringResource(R.string.vod_rec_save_to_expl), recordChoices, s.recordTo, storeLabel, default = AppSettings().recordTo) { to ->
        if (to == RecStorage.USB && drives.isEmpty()) vm.notice(str(R.string.vod_rec_plug_usb))
        else { vm.update { it.copy(recordTo = to) }; if (to == RecStorage.SERVER || s.recordTo == RecStorage.SERVER) vm.refreshServerRecordings() }
    }
    // Each Dispatcharr playlist: whether its server can record (API key, the user's DVR access); OK checks again.
    if (s.recordingOn && s.recordTo == RecStorage.SERVER) dispatcharr.forEach { p -> androidx.compose.runtime.key(p.id) { ServerStatusRow(vm, p) } }
    SettingsHeading(R.string.set_h_live_pause)
    ChoiceRow(stringResource(R.string.set_b_timeshift), stringResource(R.string.set_b_timeshift_expl), listOf(0, 15, 30, 60), s.timeshiftMinutes,
        { if (it == 0) stringResource(R.string.set_b_off) else stringResource(R.string.set_b_timeshift_min, it) },
        default = AppSettings().timeshiftMinutes) { v -> vm.update { it.copy(timeshiftMinutes = v) } }
    val shiftOn = s.timeshiftMinutes != 0
    // Dispatcharr: offered with a Dispatcharr playlist; usable once one has its API key ("Set up Dispatcharr first" until then).
    val keyed = dispatcharr.filter { it.dvrKey.isNotBlank() }
    val shiftChoices = RecStorage.entries.filter { it != RecStorage.SERVER || dispatcharr.isNotEmpty() || s.shiftTo == RecStorage.SERVER }
    val setUpFirst = stringResource(R.string.shift_srv_set_up_first)
    val shiftLabel: @Composable (RecStorage) -> String = { if (it == RecStorage.SERVER && keyed.isEmpty()) "${storeLabel(it)} · $setUpFirst" else storeLabel(it) }
    if (shiftOn) ChoiceRow(stringResource(R.string.set_b_save_shift_to), stringResource(R.string.set_b_shift_to_expl_srv), shiftChoices, s.shiftTo, shiftLabel, default = AppSettings().shiftTo) { to ->
        when {
            to == RecStorage.USB && drives.isEmpty() -> vm.notice(str(R.string.vod_rec_plug_usb))
            to == RecStorage.SERVER && keyed.isEmpty() -> vm.notice(setUpFirst)
            else -> vm.update { it.copy(shiftTo = to) }
        }
    }
    // Whether each server can keep it (API key, DVR access), unless Recording already shows the same rows.
    if (shiftOn && s.shiftTo == RecStorage.SERVER && !(s.recordingOn && s.recordTo == RecStorage.SERVER))
        keyed.forEach { p -> androidx.compose.runtime.key(p.id) { ServerStatusRow(vm, p) } }
    // One drive and one share for both, shown once when either uses it.
    val uses = { r: RecStorage -> s.recordingOn && s.recordTo == r || shiftOn && s.shiftTo == r }
    if (uses(RecStorage.INTERNAL) || uses(RecStorage.USB) || uses(RecStorage.SMB)) SettingsHeading(R.string.set_h_storage)
    if (uses(RecStorage.USB)) UsbDriveRow(vm, drives, s.recordUsbPath)
    if (uses(RecStorage.SMB)) SmbRows(vm)
    if (s.recordingOn) {
        if (s.recordTo != RecStorage.SERVER) SettingRow(stringResource(R.string.vod_rec_free_space_title), stringResource(R.string.vod_rec_free_space_expl), free?.let { freeSpaceText(context, it) } ?: "…") {}
        SettingsHeading(R.string.set_h_timing)
        ChoiceRow(stringResource(R.string.vod_rec_start_early), stringResource(R.string.vod_rec_start_early_expl), START_EARLY, s.startEarlyMin, { stringResource(R.string.vod_minutes_short, it) }, default = AppSettings().startEarlyMin) { m ->
            vm.update { it.copy(startEarlyMin = m) }
        }
        ChoiceRow(stringResource(R.string.vod_rec_end_late), stringResource(R.string.vod_rec_end_late_expl), END_LATE, s.endLateMin, { stringResource(R.string.vod_minutes_short, it) }, default = AppSettings().endLateMin) { m -> vm.update { it.copy(endLateMin = m) } }
        SwitchRow(stringResource(R.string.vod_rec_keep_awake), stringResource(R.string.vod_rec_keep_awake_expl), s.keepAwake) { on ->
            vm.update { it.copy(keepAwake = on) }
        }
    }

    if (info) MenuFrame(stringResource(R.string.vod_rec_before_title), onDismiss = { info = false }) { f ->
        Text(stringResource(R.string.vod_rec_info), fontSize = 14.sp, color = Color.White, modifier = Modifier.padding(bottom = 10.dp))
        MenuItem(stringResource(R.string.vod_ok), Modifier.focusRequester(f)) { info = false; vm.update { it.copy(recordingOn = true) } }
        MenuItem(stringResource(R.string.vod_cancel), Modifier) { info = false }
    }
    if (confirmOff) MenuFrame(stringResource(R.string.vod_rec_off_title), onDismiss = { confirmOff = false }) { f ->
        Text(stringResource(R.string.vod_rec_off_body), fontSize = 14.sp,
            color = Color.White, modifier = Modifier.padding(bottom = 10.dp))
        MenuItem(stringResource(R.string.vod_rec_turn_off), Modifier.focusRequester(f)) { confirmOff = false; vm.recordingOff() }
        MenuItem(stringResource(R.string.vod_cancel), Modifier) { confirmOff = false }
    }
}

/** A Dispatcharr playlist under Save to: Dispatcharr server — ready, or why its server won't record. OK asks again. */
@Composable
private fun ServerStatusRow(vm: SettingsViewModel, p: org.imdtv.iptvtv.data.db.ProviderEntity) {
    var asked by remember { mutableStateOf(0) }
    val access by androidx.compose.runtime.produceState<Result<org.imdtv.iptvtv.data.source.DvrAccess>?>(null, p.id, p.dvrKey, asked) {
        value = null
        value = if (p.dvrKey.isBlank()) null else vm.dvrAccess(p)
    }
    val context = LocalContext.current
    val a = access?.getOrNull()
    val text = when {
        p.dvrKey.isBlank() -> stringResource(R.string.set_b_dp_rec_no_key)
        access == null -> stringResource(R.string.live_looking)
        a == null -> access?.exceptionOrNull()?.let { e -> if (e is org.imdtv.iptvtv.data.source.UiMessage) e.uiText(context) else null }
            ?: stringResource(R.string.vod_rec_srv_unreachable)
        a == org.imdtv.iptvtv.data.source.DvrAccess.VIEW -> stringResource(R.string.set_b_dp_rec_view_only)
        a == org.imdtv.iptvtv.data.source.DvrAccess.NONE -> stringResource(R.string.set_b_dp_rec_no_access)
        else -> stringResource(R.string.set_b_dp_rec_ready)
    }
    SettingRow(p.name, text, null) { asked++ }
}

/** The drive Recording and Live pause use, when there is more than one. */
@Composable
private fun UsbDriveRow(vm: SettingsViewModel, drives: List<java.io.File>, path: String?) {
    if (drives.size < 2) return
    val context = LocalContext.current
    val current = drives.firstOrNull { it.path == path } ?: drives.first()
    ChoiceRow(stringResource(R.string.vod_rec_usb), stringResource(R.string.vod_rec_usb_expl), drives, current, { driveName(context, it) }) { d -> vm.update { it.copy(recordUsbPath = d.path) } }
}

/** The network share's rows, one login for Recording and Live pause (#131). */
@Composable
private fun SmbRows(vm: SettingsViewModel) {
    val s by vm.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var test by remember { mutableStateOf<String?>(null) }
    val str = { id: Int -> context.getString(id) }
    EditRow(stringResource(R.string.vod_rec_server), stringResource(R.string.vod_rec_server_expl), s.smbServer.ifEmpty { stringResource(R.string.vod_rec_not_set) }, s.smbServer, keyboard = KeyboardType.Uri) { v -> vm.update { it.copy(smbServer = v) } }
    EditRow(stringResource(R.string.vod_rec_share), stringResource(R.string.vod_rec_share_expl), s.smbShare.ifEmpty { stringResource(R.string.vod_rec_not_set) }, s.smbShare) { v -> vm.update { it.copy(smbShare = v) } }
    EditRow(stringResource(R.string.vod_rec_folder), stringResource(R.string.vod_rec_folder_expl), s.smbFolder.ifEmpty { stringResource(R.string.vod_rec_folder_top) }, s.smbFolder) { v -> vm.update { it.copy(smbFolder = v) } }
    EditRow(stringResource(R.string.vod_rec_username), stringResource(R.string.vod_rec_username_expl), s.smbUser.ifEmpty { stringResource(R.string.vod_rec_guest) }, s.smbUser, keyboard = KeyboardType.Password) { v -> vm.update { it.copy(smbUser = v) } }
    EditRow(stringResource(R.string.vod_rec_password), stringResource(R.string.vod_rec_password_expl), if (s.smbPassword.isEmpty()) stringResource(R.string.vod_rec_not_set) else "••••••", s.smbPassword,
        keyboard = KeyboardType.Password, secret = true) { v -> vm.update { it.copy(smbPassword = v) } }
    SettingRow(stringResource(R.string.vod_rec_test), stringResource(R.string.vod_rec_test_expl), test) {
        test = str(R.string.vod_rec_testing)
        scope.launch { test = vm.testShare(s)?.let { context.getString(R.string.vod_rec_test_failed, it) } ?: str(R.string.vod_ok) }
    }
}

/** A drive's name as Android shows it ("SanDisk", "USB drive"), from the volume holding [dir]. */
private fun driveName(context: android.content.Context, dir: java.io.File): String =
    context.getSystemService(android.os.storage.StorageManager::class.java).getStorageVolume(dir)?.getDescription(context) ?: dir.path
