package org.imdtv.iptvtv.ui

import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.pointerInput
import org.imdtv.iptvtv.data.settings.delta
import org.imdtv.iptvtv.ui.hasCatchUp
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.viewinterop.AndroidView
import android.view.ViewGroup
import androidx.core.view.updateLayoutParams
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import org.imdtv.iptvtv.data.settings.VideoAspect
import kotlinx.coroutines.delay
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.player.PlayerManager
import androidx.tv.material3.Text
import org.imdtv.iptvtv.ui.live.LiveOverlay
import org.imdtv.iptvtv.ui.live.LiveViewModel

private val OK = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/**
 * Full-screen playback. Live ([liveVm] set): OK opens the OSD (PlayerOsd: Record, Stop, Play/Pause, Guide, Multi-Watch;
 * Back or 5 s without a key closes it); Down on its buttons, or the Info arrow action, opens the info overlay (recent
 * channels, Settings, rewind / fast-forward / LIVE with live pause). Not live: the player's own controls.
 */
@Composable
fun PlayerScreen(player: PlayerManager, title: String, liveVm: LiveViewModel? = null, onGuide: () -> Unit = {}, matchFrameRate: Boolean = false, showClock: Boolean = false,
                 aspect: VideoAspect = VideoAspect.AUTO, onCategories: () -> Unit = onGuide, onSettings: () -> Unit = {},
                 /** Where the episode's intro is, in ms: Skip intro shows while inside it (#71). */ intro: LongRange? = null,
                 /** The episode playing has one after it (#71): its button shows near the end. */ next: NextUp? = null,
                 onStop: () -> Unit = {}, recordingOn: Boolean = false,
                 /** Movies/series: the title block of the player's controls (VodOsd); null = just [title]. */ vodInfo: org.imdtv.iptvtv.ui.vod.VodOsdInfo? = null,
                 /** An add-on title: the controls' Sources button shows its stream list again from where it is. */ onSources: (() -> Unit)? = null,
                 /** A series episode: its series' episodes for the Episodes panel (empty = no button), the one playing, and a pick. */
                 episodes: List<org.imdtv.iptvtv.data.model.Episode> = emptyList(), playingEpisode: String? = null,
                 onEpisode: (org.imdtv.iptvtv.data.model.Episode) -> Unit = {}) {
    val live = liveVm != null
    val context = androidx.compose.ui.platform.LocalContext.current
    if (matchFrameRate) MatchFrameRate(player, context as? android.app.Activity)
    val zapLeftRight = liveVm?.settings?.collectAsState()?.value?.zapLeftRight == true
    val dpadKeys = liveVm?.settings?.collectAsState()?.value?.dpadKeys.orEmpty()
    val dpad = remember(dpadKeys) { org.imdtv.iptvtv.data.settings.parseDpadKeys(dpadKeys) }
    val focused = liveVm?.focused?.collectAsState()?.value
    val name = focused?.displayName(liveVm.strip.collectAsState().value) ?: title
    // Kept with the channel it is for: a stream that fails inside play() reports before a zap's effects run.
    var failure by remember { mutableStateOf<Pair<Long?, String>?>(null) }
    val shownName by androidx.compose.runtime.rememberUpdatedState(if (live) name else title) // the zapped-to channel, not the first
    // The view model's value, not the composed one: a zap sets it, then plays, before the next recomposition.
    LaunchedEffect(Unit) { player.errors.collect { failure = liveVm?.focused?.value?.id to context.getString(R.string.live_err_cant_play, shownName, org.imdtv.iptvtv.player.playErrorText(context, it)) } }
    val error = failure?.takeIf { it.first == focused?.id }?.second

    var overlay by remember { mutableStateOf(false) }
    var osd by remember { mutableStateOf(false) }
    var lastKey by remember { mutableLongStateOf(0L) }
    var menuOpen by remember { mutableStateOf(false) }
    var stopRecAsk by remember { mutableStateOf<Long?>(null) }
    // The OSD's seek bar has focus or a seek is being chosen: no auto-hide meanwhile; the 5 s start again after.
    var osdBusy by remember { mutableStateOf(false) }
    val keys = remember { FocusRequester() }
    val leftHeld = remember { BooleanArray(1) }
    val c = (context.applicationContext as org.imdtv.iptvtv.IptvApp).container
    fun notice(res: Int) { c.recordings.prompt.value = org.imdtv.iptvtv.recording.Prompt.Notice("", res = res) }
    // Live paused without live pause (it's off, or the stream can't be kept): the stream let go, rejoined at the live edge.
    val liveHeld by player.liveHeld.collectAsState()
    // Live pause on (Settings › Playback): Play/Pause holds the picture and carries on from the buffer.
    var shiftPaused by remember { mutableStateOf(false) }
    // Live pause on a Dispatcharr server: kept on this box for other channels (said once), or the server failed (back to live?).
    if (live) LaunchedEffect(player) { player.shiftNotes.collect { n -> when (n) {
        org.imdtv.iptvtv.player.ShiftNote.NotServerChannel -> notice(R.string.shift_srv_not_channel)
        org.imdtv.iptvtv.player.ShiftNote.ServerEnded -> notice(R.string.shift_srv_ended)
        is org.imdtv.iptvtv.player.ShiftNote.ServerFailed -> c.recordings.prompt.value = org.imdtv.iptvtv.recording.Prompt.LivePauseFailed(n.text) { shiftPaused = false; player.shiftToLive() }
    } } }
    val scanSpeed by player.scan.collectAsState()
    // Movies/series: a menu of the controls (Audio, Subtitles, Settings) open over them; Left/Right that opened them (a first seek step).
    var vodMenu by remember { mutableStateOf<VodMenu?>(null) }
    var vodSeek by remember { mutableStateOf(0) }
    // A series: the Episodes panel beside the picture (the controls' Episodes button); Back closes it.
    var episodesOpen by remember { mutableStateOf(false) }
    // Subtitles sit above the controls while they show (movies and live), back down once they close.
    LaunchedEffect(osd, overlay) { player.subtitlesLifted = osd || overlay }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { player.subtitlesLifted = false } }
    BackHandler(enabled = episodesOpen) { episodesOpen = false }
    BackHandler(enabled = overlay || osd) { overlay = false; osd = false }
    LaunchedEffect(overlay, osd, lastKey, menuOpen, stopRecAsk, osdBusy, vodMenu, episodesOpen) {
        if (overlay) { if (!menuOpen) { delay(5_000); overlay = false } }
        else if (osd) { if (stopRecAsk == null && !osdBusy && vodMenu == null) { delay(5_000); osd = false } }
        else if (!episodesOpen) { withFrameNanos { }; runCatching { keys.requestFocus() } }
    }
    val recordingOnChannel = liveVm?.recordingOnChannel?.collectAsState()?.value.orEmpty()

    var inIntro by remember { mutableStateOf(false) }
    LaunchedEffect(intro) {
        inIntro = false
        if (intro != null) while (true) { inIntro = player.player.currentPosition.let { it >= intro.first && it < intro.last - 1_000 }; delay(500) }
    }
    // Read while drawing only: the shade moves ten times a second.
    var shade by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var nextShown by remember { mutableStateOf(false) }
    var stayed by remember(next?.url) { mutableStateOf(false) }
    LaunchedEffect(next?.url) {
        nextShown = false
        if (next != null) while (true) {
            val at = org.imdtv.iptvtv.player.nextShade(player.player.currentPosition, player.player.duration)
            shade = at ?: 0f
            nextShown = at != null
            delay(if (at == null) 500 else 100)
        }
    }
    val offerNext = next != null && nextShown && !stayed && error == null
    BackHandler(enabled = offerNext) { stayed = true; next?.onStay?.invoke() }
    val skip = androidx.compose.runtime.rememberUpdatedState(if (inIntro && intro != null) ({ player.player.seekTo(intro.last); inIntro = false }) else if (offerNext) next!!.onPlay else null)

    // Live pause (#79): the remote's media keys; without them, the overlay's buttons.
    val shifting = player.shifting.collectAsState().value && live
    val held = remember { ScanHold() }
    fun mediaKey(e: androidx.compose.ui.input.key.KeyEvent): Boolean {
        if (e.key == Key.MediaRewind || e.key == Key.MediaFastForward) return held.key(e, if (e.key == Key.MediaRewind) -1 else 1, player)
        val act: () -> Unit = when (e.key) {
            Key.MediaPlayPause -> ({ player.shiftPause(player.player.playWhenReady) })
            Key.MediaPause -> ({ player.shiftPause(true) })
            Key.MediaPlay -> ({ player.shiftPause(false) })
            else -> return false
        }
        if (e.type == KeyEventType.KeyDown) act()
        return true
    }
    // Leaving full screen: the channel plays on (behind live) in the guide's preview.
    androidx.compose.runtime.DisposableEffect(live) { onDispose { if (live) player.shiftPause(false) } }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onPreviewKeyEvent { lastKey = System.nanoTime(); (shifting || live && it.key == Key.MediaRewind) && mediaKey(it) || liveVm?.numberKey(it, true) == true },
    ) {
        // 16:9 / 4:3: the view is boxed to that shape and the picture stretched to fill it; Fill zooms and crops.
        val box = when (aspect) { VideoAspect.WIDE -> 16f / 9; VideoAspect.STANDARD -> 4f / 3; else -> null }
        AndroidView(
            // The app's own controls for everything (movies/series: VodOsd); the view only shows the picture and subtitles.
            factory = { ctx -> PlayerView(ctx).also {
                it.useController = false
                player.attach(it)
                it.isFocusable = false
            } },
            update = { it.resizeMode = when (aspect) {
                VideoAspect.AUTO -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                VideoAspect.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            } },
            onRelease = { player.detach(it) },
            modifier = if (box == null) Modifier.fillMaxSize() else Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(box, matchHeightConstraintsFirst = true),
        )
        if (inIntro && intro != null && !osd) Text(androidx.compose.ui.res.stringResource(org.imdtv.iptvtv.R.string.vod_skip_intro), fontSize = 15.sp, color = Color.Black,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 110.dp).background(Color.White, RoundedCornerShape(8.dp))
                .onTouchTap { skip.value?.invoke() }.padding(horizontal = 18.dp, vertical = 9.dp))
        // A lighter shade sweeps across as the last seconds run out; with Auto-play off there's nothing to count down to.
        else if (offerNext && !osd) Text(androidx.compose.ui.res.stringResource(R.string.vod_next_episode), fontSize = 15.sp, color = Color.Black,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 110.dp).clip(RoundedCornerShape(8.dp))
                .drawBehind {
                    drawRect(if (next!!.countdown) Color(0xFFA6ACB8) else Color.White)
                    if (next.countdown) drawRect(Color.White, size = androidx.compose.ui.geometry.Size(size.width * shade, size.height))
                }
                .onTouchTap { skip.value?.invoke() }.padding(horizontal = 18.dp, vertical = 9.dp))
        if (liveVm == null) {
            // Movies/series: the key target while the controls are closed. OK takes Skip intro / Next episode when offered, else
            // opens the controls; Left/Right open them on the bar with a first step; the media keys act at once.
            Box(Modifier.fillMaxSize().focusRequester(keys).focusable().onKeyEvent { e ->
                if (osd || episodesOpen) return@onKeyEvent false
                val p = player.player
                when (e.key) {
                    in OK -> { if (e.type == KeyEventType.KeyUp) skip.value?.invoke() ?: run { vodSeek = 0; osd = true }; true }
                    Key.DirectionLeft, Key.DirectionRight -> { if (e.type == KeyEventType.KeyDown) { vodSeek = if (e.key == Key.DirectionLeft) -1 else 1; osd = true }; true }
                    Key.DirectionUp, Key.DirectionDown -> { if (e.type == KeyEventType.KeyDown) { vodSeek = 0; osd = true }; true }
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> { if (e.type == KeyEventType.KeyDown) p.playWhenReady = when (e.key) { Key.MediaPlay -> true; Key.MediaPause -> false; else -> !p.playWhenReady }; true }
                    Key.MediaRewind -> { if (e.type == KeyEventType.KeyDown) p.seekTo((p.currentPosition - org.imdtv.iptvtv.ui.vod.VOD_BACK_MS).coerceAtLeast(0)); true }
                    Key.MediaFastForward -> { if (e.type == KeyEventType.KeyDown) p.seekTo(p.currentPosition + org.imdtv.iptvtv.ui.vod.VOD_FORWARD_MS); true }
                    else -> false
                }
            })
            if (osd) {
                val info = vodInfo ?: org.imdtv.iptvtv.ui.vod.VodOsdInfo(title)
                org.imdtv.iptvtv.ui.vod.VodOsd(
                    org.imdtv.iptvtv.ui.vod.VodOsdInfo(info.title, info.kicker, info.episode, info.meta, next?.label?.ifEmpty { null }?.takeIf { offerNext },
                        next != null, onSources != null, hasEpisodes = episodes.size > 1),
                    read = {
                        val p = player.player
                        org.imdtv.iptvtv.ui.vod.VodClock(p.currentPosition, p.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET } ?: 0L, p.bufferedPosition,
                            p.playWhenReady, p.playbackParameters.speed,
                            org.imdtv.iptvtv.ui.vod.vodBadges(p.videoFormat, p.audioFormat, p.currentTracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT }))
                    },
                    actions = org.imdtv.iptvtv.ui.vod.VodOsdActions(
                        onPlayPause = { player.player.playWhenReady = !player.player.playWhenReady },
                        onSeekTo = { player.player.seekTo(it) },
                        onNext = { osd = false; next?.onPlay?.invoke() },
                        onAudio = { vodMenu = VodMenu.AUDIO }, onSubtitles = { vodMenu = VodMenu.SUBTITLES }, onSettings = { vodMenu = VodMenu.SETTINGS },
                        onSources = { osd = false; onSources?.invoke() },
                        onEpisodes = { osd = false; episodesOpen = true },
                        onBusy = { osdBusy = it },
                    ), seekFirst = vodSeek)
                vodMenu?.let { m -> VodMenuSheet(m, player) { vodMenu = null } }
            }
            if (episodesOpen && episodes.isNotEmpty()) org.imdtv.iptvtv.ui.vod.EpisodesPanel(episodes, playingEpisode,
                onPick = { ep -> episodesOpen = false; if (ep.remoteId != playingEpisode) onEpisode(ep) }, modifier = Modifier.align(Alignment.CenterEnd))
        }
        if (liveVm != null) {
            // Key target while the overlay is closed. OK opens on key-up, so the same press can't also click the TV guide card.
            // An arrow's action (#21): zaps repeat while held; the others act once, on the first press.
            // #151: actions that leave the player wait for the key-up, as Back does, so the release can't land on the next page.
            fun arrow(k: org.imdtv.iptvtv.data.settings.Dpad, first: Boolean, up: Boolean = true) {
                // Zaps act on the press (and its repeats while held), not again on the release: one press, one channel.
                // A swipe or Left's own key-up path sends one call with first = true.
                val zap = !up || first
                when (org.imdtv.iptvtv.data.settings.dpadAction(k, zapLeftRight, dpad)) {
                    org.imdtv.iptvtv.data.settings.DpadAction.CHANNEL_PREV -> if (zap) liveVm.zapBy(-1)
                    org.imdtv.iptvtv.data.settings.DpadAction.CHANNEL_NEXT -> if (zap) liveVm.zapBy(1)
                    org.imdtv.iptvtv.data.settings.DpadAction.WATCHED_BACK -> if (zap) liveVm.toPreviousChannel(1)
                    org.imdtv.iptvtv.data.settings.DpadAction.WATCHED_FORWARD -> if (zap) liveVm.toPreviousChannel(-1)
                    org.imdtv.iptvtv.data.settings.DpadAction.GUIDE -> if (up) onGuide()
                    org.imdtv.iptvtv.data.settings.DpadAction.CATEGORIES -> if (up) onCategories()
                    org.imdtv.iptvtv.data.settings.DpadAction.INFO -> if (first && !up) overlay = true
                    org.imdtv.iptvtv.data.settings.DpadAction.SETTINGS -> if (up) onSettings()
                    org.imdtv.iptvtv.data.settings.DpadAction.MULTI_WATCH -> if (first && !up) focused?.let { liveVm.multiWatch.tryEmit(it) }
                    else -> Unit
                }
            }
            Box(Modifier.fillMaxSize().focusRequester(keys).focusable().pointerInput(focused, overlay) {
                // Touch (#29): tap = OK (the overlay; again closes it), swipe = that arrow's action, long press on catch-up = hold Left.
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var last = down.position
                    fun moved() = (last - down.position).getDistance() > viewConfiguration.touchSlop
                    val lifted = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        do { val e = awaitPointerEvent(); e.changes.firstOrNull()?.let { last = it.position } } while (e.changes.any { it.pressed })
                        true
                    }
                    val long = lifted == null && !moved()
                    if (lifted == null) do { val e = awaitPointerEvent(); e.changes.firstOrNull()?.let { last = it.position } } while (e.changes.any { it.pressed })
                    val d = last - down.position
                    val swipe = 48.dp.toPx()
                    when {
                        long -> if (focused?.hasCatchUp == true) liveVm.jumpBack(focused)
                        overlay || osd -> { overlay = false; osd = false }
                        kotlin.math.abs(d.y) > swipe && kotlin.math.abs(d.y) > kotlin.math.abs(d.x) ->
                            arrow(if (d.y < 0) org.imdtv.iptvtv.data.settings.Dpad.UP else org.imdtv.iptvtv.data.settings.Dpad.DOWN, first = true)
                        kotlin.math.abs(d.x) > swipe -> arrow(if (d.x < 0) org.imdtv.iptvtv.data.settings.Dpad.LEFT else org.imdtv.iptvtv.data.settings.Dpad.RIGHT, first = true)
                        !moved() -> liveVm.lockedChannel.value?.let { liveVm.preview(it) } ?: run { osd = true }
                    }
                }
            }.onKeyEvent { e ->
                if (overlay || osd) return@onKeyEvent false
                val k = when (e.key) {
                    Key.DirectionUp -> org.imdtv.iptvtv.data.settings.Dpad.UP; Key.DirectionDown -> org.imdtv.iptvtv.data.settings.Dpad.DOWN
                    Key.DirectionLeft -> org.imdtv.iptvtv.data.settings.Dpad.LEFT; Key.DirectionRight -> org.imdtv.iptvtv.data.settings.Dpad.RIGHT
                    else -> null
                }
                when {
                    // A parental-locked channel: OK asks for the PIN again instead of opening the overlay.
                    e.key in OK -> { if (e.type == KeyEventType.KeyUp) liveVm.lockedChannel.value?.let { liveVm.preview(it) } ?: run { osd = true }; true }
                    // Catch-up channel: Left acts on key-up, and held it jumps 30 s back into catch-up of the programme on now.
                    e.key == Key.DirectionLeft && focused?.hasCatchUp == true -> {
                        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount > 0) { if (!leftHeld[0]) { leftHeld[0] = true; liveVm.jumpBack(focused) } }
                        else if (e.type == KeyEventType.KeyUp) {
                            if (!leftHeld[0]) arrow(org.imdtv.iptvtv.data.settings.Dpad.LEFT, first = true)
                            leftHeld[0] = false
                        }
                        true
                    }
                    // By default one pair zaps and the other steps through the channels watched before (Playback › View Previous Channel With).
                    k != null -> { if (e.type == KeyEventType.KeyDown) arrow(k, e.nativeKeyEvent.repeatCount == 0, up = false) else if (e.type == KeyEventType.KeyUp) arrow(k, first = false); true }
                    // #145: Back held stops the stream; its release still goes back to the guide.
                    e.key == Key.Back && e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 1 -> { player.stop(); false }
                    // The remote's Channel Up/Down zap whatever the arrow setting (Up = next channel).
                    e.key == Key.ChannelUp || e.key == Key.ChannelDown -> { if (e.type == KeyEventType.KeyDown) liveVm.zapBy(if (e.key == Key.ChannelUp) 1 else -1); true }
                    else -> false
                }
            })
            if (overlay) LiveOverlay(liveVm, onGuide = onGuide, onPick = { liveVm.switchTo(it); overlay = false }, onMenuOpen = { menuOpen = it })
        }
        if (osd && liveVm != null) {
            val ch = focused
            val strip = liveVm?.strip?.collectAsState()?.value.orEmpty()
            val progs = liveVm?.programmes?.collectAsState()?.value
            val recentProgs = liveVm?.recentProgrammes?.collectAsState()?.value
            val now = liveVm?.now?.collectAsState()?.value ?: System.currentTimeMillis()
            val cur = ch?.let { (progs?.get(it.id) ?: recentProgs?.get(it.id)).orEmpty().firstOrNull { p -> p.start <= now && now < p.stop } }
            val formats by player.formats.collectAsState()
            val recId = ch?.let { recordingOnChannel[it.id] }
            val info = org.imdtv.iptvtv.ui.live.OsdInfo(
                channel = ch, logoSource = liveVm?.logoSource?.collectAsState()?.value.orEmpty(),
                title = cur?.title ?: ch?.displayName(strip) ?: title,
                episode = cur?.let { p -> if (p.season != null && p.episode != null) androidx.compose.ui.res.stringResource(R.string.osd_se, p.season, p.episode) else org.imdtv.iptvtv.ui.live.episodeLabel(p) },
                badges = listOfNotNull(cur?.ageRating?.toString()) + org.imdtv.iptvtv.player.badges(formats),
                programme = cur, channelName = ch?.displayName(strip).orEmpty(), recording = recId != null, recordButton = recordingOn && ch != null, paused = if (shifting) shiftPaused else liveHeld,
                shift = shifting, scan = scanSpeed, behindMs = { player.shiftState()?.first ?: 0L },
                kept = { player.shiftState() },
                programmeAt = { t -> ch?.let { (progs?.get(it.id) ?: recentProgs?.get(it.id)).orEmpty().firstOrNull { p -> p.start <= t && t < p.stop } } },
            )
            org.imdtv.iptvtv.ui.live.PlayerOsd(info, actions = org.imdtv.iptvtv.ui.live.OsdActions(
                onRecord = { if (recId != null) stopRecAsk = recId else if (ch != null) liveVm.recordNow(ch) },
                onStop = { osd = false; player.stop(); onStop() },
                onPlayPause = {
                    if (shifting) { shiftPaused = !shiftPaused; player.shiftPause(shiftPaused) }
                    else if (liveHeld) { player.rejoinLive(); notice(R.string.osd_resuming_live) } else player.holdLive()
                },
                onGuide = { osd = false; onGuide() },
                // Live pause: each press 2x, 3x, 4x (as the remote's keys); LIVE: back to the live edge at normal speed.
                onRewind = { shiftPaused = false; player.shiftScan(-1) },
                onForward = { shiftPaused = false; player.shiftScan(1) },
                onLive = { shiftPaused = false; player.shiftToLive() },
                // The seek bar: plays from the chosen place (one jump once the keys stop).
                onSeekBehind = { ms -> shiftPaused = false; player.shiftSeekBehind(ms) },
                onBusy = { osdBusy = it },
                onMultiview = { if (org.imdtv.iptvtv.ui.live.MULTIVIEW_READY && ch != null) { osd = false; liveVm.multiWatch.tryEmit(ch) } else notice(R.string.osd_multiview_soon) },
                onMore = { osd = false; overlay = true },
                onClose = { osd = false },
            ))
            stopRecAsk?.let { id ->
                org.imdtv.iptvtv.ui.ContextMenu(androidx.compose.ui.res.stringResource(R.string.osd_stop_rec_q), listOf(
                    androidx.compose.ui.res.stringResource(R.string.live_menu_stop_recording) to { liveVm?.stopRecording(id); stopRecAsk = null },
                    androidx.compose.ui.res.stringResource(R.string.live_menu_keep_it) to { stopRecAsk = null },
                )) { stopRecAsk = null }
            }
        }
        if (liveHeld && !osd) Text(androidx.compose.ui.res.stringResource(R.string.osd_live_paused), fontSize = 14.sp, color = Color.White,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 27.dp, end = 48.dp).background(Color(0x99000000), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 4.dp))
        if (player.buffering.collectAsState().value && error == null) Spinner(Modifier.align(Alignment.Center), size = 40.dp)
        // Playing behind live, the badge shows only for a while after a key or the overlay (#79): the overlay's LIVE button still tells.
        var recent by remember { mutableStateOf(true) }
        LaunchedEffect(lastKey, overlay) { recent = true; delay(5_000); recent = false }
        if (shifting && !overlay && !osd) ShiftBadge(player, recent, Modifier.align(Alignment.TopStart).padding(top = 27.dp, start = 48.dp))
        if (player.showStats.collectAsState().value && !overlay) StatsPanel(player, Modifier.align(Alignment.TopStart).padding(top = 64.dp, start = 48.dp))
        // The info overlay has its own clock in the same place.
        if (showClock && !overlay) PlayerClock(Modifier.align(Alignment.TopEnd).padding(top = 27.dp, end = 48.dp))
        // #117: a zap (also Previous, or a pick in the overlay) shows the channel and what's on for 4 s; keys keep zapping.
        if (liveVm != null) {
            var zapBanner by remember { mutableStateOf(false) }
            var bannerFor by remember { mutableStateOf(focused?.id) } // not for the channel full screen opened on
            LaunchedEffect(focused?.id) {
                val id = focused?.id
                if (id == null || id == bannerFor) return@LaunchedEffect
                bannerFor = id; zapBanner = true; delay(4_000); zapBanner = false
            }
            if (zapBanner && !overlay && !osd) org.imdtv.iptvtv.ui.live.ZapBanner(liveVm, Modifier.align(Alignment.BottomStart))
        }
        error?.let {
            Text(it, color = Color.White, modifier = Modifier.align(Alignment.Center).background(Color(0xCC000000)).padding(24.dp))
        }
        liveVm?.lockedChannel?.collectAsState()?.value?.let { ch ->
            val app = liveVm.settings.collectAsState().value.unlockFor == org.imdtv.iptvtv.data.parental.UnlockFor.APP
            Text(androidx.compose.ui.res.stringResource(org.imdtv.iptvtv.R.string.live_parental_locked, ch.displayName(liveVm.strip.collectAsState().value)) +
                (if (app) "\n" + androidx.compose.ui.res.stringResource(org.imdtv.iptvtv.R.string.live_parental_locked_app) else "") +
                "\n" + androidx.compose.ui.res.stringResource(org.imdtv.iptvtv.R.string.live_parental_locked_ok),
                color = Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).background(Color(0xCC000000), androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(24.dp))
        }
    }
}

/** The next episode: [url] is the one playing. [countdown]: it starts by itself at the end. */
class NextUp(val url: String, val countdown: Boolean, val onPlay: () -> Unit, val onStay: () -> Unit,
             /** "S2:E5 · Low Tide": the controls' Up next card. */ val label: String = "")

/** The movie/series controls' menus. */
enum class VodMenu { AUDIO, SUBTITLES, SETTINGS }

/**
 * Audio and Subtitles: the title's tracks (language, layout) and Off for subtitles; Settings: playback speed and Stats for geeks.
 * A pick applies at once (a track override for this title; the next title follows Settings again).
 */
@Composable
private fun VodMenuSheet(m: VodMenu, pm: PlayerManager, onClose: () -> Unit) {
    val p = pm.player
    val tracks = p.currentTracks
    val title = androidx.compose.ui.res.stringResource(when (m) { VodMenu.AUDIO -> R.string.vod_osd_audio; VodMenu.SUBTITLES -> R.string.vod_osd_subtitles; VodMenu.SETTINGS -> R.string.vod_osd_settings })
    val trackLabel = androidx.compose.ui.res.stringResource(R.string.vod_osd_track)
    org.imdtv.iptvtv.ui.MenuFrame(title, onDismiss = onClose) { first ->
        var firstSet = false
        fun req(selected: Boolean) = if (selected && !firstSet) { firstSet = true; Modifier.focusRequester(first) } else Modifier
        fun mark(on: Boolean) = if (on) "✓  " else "     "
        when (m) {
            VodMenu.AUDIO, VodMenu.SUBTITLES -> {
                val type = if (m == VodMenu.AUDIO) androidx.media3.common.C.TRACK_TYPE_AUDIO else androidx.media3.common.C.TRACK_TYPE_TEXT
                val textOff = m == VodMenu.SUBTITLES && (p.trackSelectionParameters.disabledTrackTypes.contains(type) || tracks.groups.none { it.type == type && it.isSelected })
                // Subtitle delay for this video (Left/Right, 0.1 s); the next one starts from the setting again.
                if (m == VodMenu.SUBTITLES) {
                    var delay by remember { mutableStateOf(pm.subtitleDelayMs) }
                    val delayText = androidx.compose.ui.res.stringResource(R.string.vod_osd_sub_delay, org.imdtv.iptvtv.player.delayLabel(delay))
                    org.imdtv.iptvtv.ui.MenuItem("     $delayText   ◀ ▶", Modifier.onPreviewKeyEvent { e ->
                        val dir = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> 0 }
                        if (dir != 0 && e.type == KeyEventType.KeyDown) { pm.setTitleSubtitleDelay(delay + dir * 100); delay = pm.subtitleDelayMs }
                        dir != 0
                    }.testTag("vodSubDelay"), note = "     " + androidx.compose.ui.res.stringResource(R.string.vod_osd_sub_delay_hint)) {}
                }
                if (m == VodMenu.SUBTITLES) org.imdtv.iptvtv.ui.MenuItem(mark(textOff) + androidx.compose.ui.res.stringResource(R.string.vod_osd_subs_off), req(textOff)) {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, true).build(); onClose()
                }
                var n = 0
                tracks.groups.filter { it.type == type }.forEach { g ->
                    for (i in 0 until g.length) {
                        if (!g.isTrackSupported(i)) continue
                        n++
                        val f = g.getTrackFormat(i)
                        val on = g.isTrackSelected(i) && !textOff
                        val lang = f.language?.takeIf { it != "und" }?.let { java.util.Locale(androidx.media3.common.util.Util.normalizeLanguageCode(it) ?: it).displayLanguage }
                        val extra = if (type == androidx.media3.common.C.TRACK_TYPE_AUDIO) when (f.channelCount) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> null } else null
                        val label = listOfNotNull(lang ?: f.label ?: String.format(trackLabel, n), f.label?.takeIf { lang != null && it != lang }, extra).joinToString(" · ")
                        org.imdtv.iptvtv.ui.MenuItem(mark(on) + label, req(on)) {
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(type, false)
                                .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                            onClose()
                        }
                    }
                }
            }
            VodMenu.SETTINGS -> {
                val speed = p.playbackParameters.speed
                listOf(.75f, 1f, 1.25f, 1.5f, 2f).forEach { v ->
                    val on = kotlin.math.abs(speed - v) < .01f
                    org.imdtv.iptvtv.ui.MenuItem(mark(on) + androidx.compose.ui.res.stringResource(R.string.vod_osd_speed, if (v == 1f) "1" else v.toString().trimEnd('0')), req(on)) {
                        p.setPlaybackSpeed(v); onClose()
                    }
                }
                val stats = pm.showStats.collectAsState().value
                org.imdtv.iptvtv.ui.MenuItem(mark(stats) + androidx.compose.ui.res.stringResource(R.string.vod_osd_stats), Modifier) { pm.showStats.value = !stats; onClose() }
            }
        }
    }
}

/** One press of rewind or fast forward on live TV. */
/**
 * Rewind / fast-forward keys (#79): held = 2x until let go; a press (acted on when let go) = 2x, 3x, 4x.
 * Repeats come while held, so the first press can't tell yet.
 */
internal class ScanHold {
    private var holding = false
    fun key(e: androidx.compose.ui.input.key.KeyEvent, dir: Int, player: PlayerManager): Boolean {
        when (e.type) {
            KeyEventType.KeyDown -> if (e.nativeKeyEvent.repeatCount > 0 && !holding) { holding = true; player.setScan(2 * dir) }
            KeyEventType.KeyUp -> if (holding) { holding = false; player.setScan(0) } else player.shiftScan(dir)
        }
        return true
    }
}

/** "◀◀ 2x" / "2x ▶▶"; null at normal speed. */
internal fun scanLabel(speed: Int): String? = when { speed < 0 -> "◀◀ ${-speed}x"; speed > 0 -> "${speed}x ▶▶"; else -> null }
/** Nearer live than this counts as live. */
internal const val SHIFT_LIVE = 10_000L

/** (paused, ms behind live), twice a second; null = no live pause on this channel. */
@Composable
internal fun shiftNow(player: PlayerManager): Pair<Boolean, Long>? = androidx.compose.runtime.produceState(shiftRead(player), player) {
    while (true) { delay(500); value = shiftRead(player) }
}.value

private fun shiftRead(player: PlayerManager) = player.shiftState()?.let { (behind, _) -> !player.player.playWhenReady to behind / 1000 * 1000 }

/** "-2:35", "-1:02:35". */
internal fun shiftLabel(ms: Long): String = (ms / 1000).let { s -> if (s >= 3600) "-%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "-%d:%02d".format(s / 60, s % 60) }

/** Paused, scanning, or behind live and [recent]. */
internal fun shiftBadgeShown(paused: Boolean, behind: Long, scanning: Boolean, recent: Boolean) = paused || scanning || recent && behind >= SHIFT_LIVE

/** Full screen while paused or scanning, and for a few seconds after a key while behind live. */
@Composable
private fun ShiftBadge(player: PlayerManager, recent: Boolean, modifier: Modifier) {
    val (paused, behind) = shiftNow(player) ?: return
    val scan = scanLabel(player.scan.collectAsState().value)
    if (!shiftBadgeShown(paused, behind, scan != null, recent)) return
    Text((scan?.let { "$it  " } ?: if (paused) androidx.compose.ui.res.stringResource(R.string.live_paused) + "  " else "") + shiftLabel(behind), fontSize = 14.sp, color = Color.White,
        modifier = modifier.background(Color(0x99000000), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 4.dp))
}

/** #139: refreshed every second while shown. */
@Composable
private fun StatsPanel(player: PlayerManager, modifier: Modifier) {
    var lines by remember { mutableStateOf(player.stats()) }
    LaunchedEffect(player) { while (true) { delay(1_000); lines = player.stats() } }
    Text(lines.joinToString("\n"), fontSize = 11.sp, lineHeight = 15.sp, color = Color.White, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xB3000000)).padding(horizontal = 10.dp, vertical = 6.dp))
}

/** Its own composable, so the minute tick recomposes only this Text. */
@Composable
private fun PlayerClock(modifier: Modifier) {
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) { delay(60_000 - System.currentTimeMillis() % 60_000); value = System.currentTimeMillis() }
    }
    // No backing, as the guide's ping; the shadow keeps it readable on bright pictures.
    Text(clockTime(now), fontSize = 14.sp, color = Color.White, modifier = modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 6f)))
}

/** Playback › Match frame rate (#100): full screen sets the display mode to the stream's rate. It stays when full screen closes
 *  (the guide's mini player, the next channel is usually the same rate); MainActivity hands it back when playback stops. */
@Composable
private fun MatchFrameRate(player: PlayerManager, activity: android.app.Activity?) {
    val fps = player.formats.collectAsState().value.let { it.frameRate ?: it.measuredFrameRate }
    androidx.compose.runtime.LaunchedEffect(fps, activity) {
        val window = activity?.window
        val display = window?.decorView?.display
        if (fps == null || window == null || display == null) return@LaunchedEffect
        val mode = pickMode(display.supportedModes.toList(), display.mode, fps)
        android.util.Log.i("IptvPlayer", "match frame rate: $fps fps, display ${display.mode.physicalWidth}x${display.mode.physicalHeight}@${display.mode.refreshRate}" +
            " → ${mode?.refreshRate ?: "stay"}; modes ${display.supportedModes.joinToString { "${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate}" }}")
        if (mode != null) window.attributes = window.attributes.apply { preferredDisplayModeId = mode.modeId }
    }
}

/** Hands the display mode back to the TV (Match frame rate off, or nothing playing). */
fun releaseFrameRate(activity: android.app.Activity) {
    val window = activity.window
    if (window.attributes.preferredDisplayModeId != 0) window.attributes = window.attributes.apply { preferredDisplayModeId = 0 }
}

/** The mode to switch to for [fps], or null to stay on [current]: same size, the rate [bestRate] picks. */
internal fun pickMode(modes: List<android.view.Display.Mode>, current: android.view.Display.Mode, fps: Float): android.view.Display.Mode? {
    val same = modes.filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
    val rate = bestRate(same.map { it.refreshRate }, current.refreshRate, fps) ?: return null
    return same.firstOrNull { it.refreshRate == rate }?.takeIf { it.modeId != current.modeId }
}

/** A refresh rate that is a whole multiple of [fps] (25 fps → 50 Hz, 23.976 → 23.976 or 47.95 Hz): the closest match, then the highest;
 *  null when [current] already matches or none does. */
internal fun bestRate(rates: List<Float>, current: Float, fps: Float): Float? {
    fun err(rate: Float): Float { val k = kotlin.math.round(rate / fps).coerceAtLeast(1f); return kotlin.math.abs(rate - k * fps) / rate }
    if (fps < 10f || err(current) < 0.0005f) return null
    return rates.filter { err(it) < 0.002f }.sortedWith(compareBy<Float> { kotlin.math.round(err(it) * 10_000) }.thenByDescending { it }).firstOrNull()
}
