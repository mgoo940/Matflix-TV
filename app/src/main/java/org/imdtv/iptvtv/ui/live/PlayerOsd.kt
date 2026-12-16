package org.imdtv.iptvtv.ui.live

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.ui.ChannelLogo
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.home.guideProgressBlue
import org.imdtv.iptvtv.ui.home.hm
import org.imdtv.iptvtv.ui.screenStartPadding

/** The Multi-Watch button: [MULTIVIEW_BUTTON] false hides it; [MULTIVIEW_READY] false makes it say "coming soon" instead. */
const val MULTIVIEW_BUTTON = true
const val MULTIVIEW_READY = true

/** The OSD's buttons, left to right. */
enum class OsdButton(val labelRes: Int) {
    RECORD(R.string.osd_record), STOP(R.string.osd_stop), REWIND(R.string.live_shift_back), PLAY(R.string.osd_play), FORWARD(R.string.live_shift_forward),
    /** Back to the live edge: only once the picture is behind it (after a pause or rewind). */ LIVE(R.string.osd_live),
    GUIDE(R.string.osd_guide), MULTIVIEW(R.string.osd_multiview),
}

/** What the OSD shows: the channel (live), the title, the episode line, badges, and where playback is. */
class OsdInfo(
    val channel: ChannelEntity?, val logoSource: List<LogoKind>, val title: String, val episode: String?, val badges: List<String>,
    /** The programme on now, for the progress row. */ val programme: GuideProgramme?,
    /** The logo's fallback when there's none. */ val channelName: String = "",
    val recording: Boolean, val recordButton: Boolean, val paused: Boolean,
    /** Live pause works on this channel (Settings › Playback › Live pause): Rewind and Fast-forward show. */ val shift: Boolean = false,
    /** Rewind (-) or fast-forward (+) speed, 0 = none. */ val scan: Int = 0,
    /** How far behind live the picture is, in ms (read once a second while the OSD shows). */ val behindMs: () -> Long = { 0L },
    /** Live pause: how far behind live the picture is and how far back it can go (ms), null = nothing kept. Read once a second. */
    val kept: () -> Pair<Long, Long>? = { null },
    /** The guide's programme at a moment (the seek bar shows the one the picture is in). */
    val programmeAt: (Long) -> GuideProgramme? = { null },
)

/** The OSD's actions. [onMore]: the info panel OK used to open (recent channels, Settings, Restart). */
class OsdActions(
    val onRecord: () -> Unit, val onStop: () -> Unit, val onPlayPause: () -> Unit, val onGuide: () -> Unit, val onMultiview: () -> Unit,
    val onMore: () -> Unit, val onClose: () -> Unit,
    val onRewind: () -> Unit = {}, val onForward: () -> Unit = {}, val onLive: () -> Unit = {},
    /** The seek bar's jump: play from this far behind live (ms; 0 = live). */ val onSeekBehind: (Long) -> Unit = {},
    /** The seek bar has focus or a seek is being chosen: the OSD stays open meanwhile. */ val onBusy: (Boolean) -> Unit = {},
)

private val OK_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/**
 * The full-screen player's overlay for LIVE TV (everything else keeps the player's own controls): channel logo, title,
 * episode line and badges, the programme's progress, the button row (Record, Stop, Play/Pause, Guide, Multiview).
 * While it's open the progress ticks once a second; nothing runs while it's closed. Focus starts on Play/Pause.
 */
@Composable
fun PlayerOsd(info: OsdInfo, actions: OsdActions, modifier: Modifier = Modifier) {
    // Where the programme is, on the channel's clock (offset-corrected guide times). Once a second, while shown.
    val tick by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(1_000 - System.currentTimeMillis() % 1_000) } }
    val (startText, fraction, leftMs) = remember(tick, info.programme) {
        info.programme?.let { p -> Triple(clockTime(p.start), ((tick - p.start).toFloat() / (p.stop - p.start)).coerceIn(0f, 1f), (p.stop - tick).coerceAtLeast(0)) }
            ?: Triple("", 0f, -1L)
    }
    // One per button that can show: LIVE comes and goes, and its requester must already be there.
    val focus = remember { OsdButton.entries.associateWith { FocusRequester() } }
    // Live pause's kept stretch: (behind live, how far back), once a second. Something to go back to = the line is a seek bar.
    val kept = remember(tick, info.shift, info.paused, info.scan) { if (info.shift) info.kept() else null }
    val seekable = kept != null && kept.second > LIVE_SLACK_MS
    val bar = remember { SeekState() }
    val barFocus = remember { FocusRequester() }
    var barFocused by remember { mutableStateOf(false) }
    LaunchedEffect(barFocused, bar.target != null) { actions.onBusy(barFocused || bar.target != null) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { actions.onBusy(false) } }
    // Short presses add up; the jump is made once they stop (one reload of the stream, not one per press).
    LaunchedEffect(bar.commits) { if (bar.commits > 0) { delay(SEEK_SETTLE_MS); bar.target?.let { actions.onSeekBehind(it) }; bar.target = null } }
    // Nothing left to seek (back at live with nothing kept): the bar can't keep focus.
    LaunchedEffect(seekable) { if (!seekable && barFocused) runCatching { focus.getValue(OsdButton.PLAY).requestFocus() } }
    // Behind live (paused, rewound): LIVE shows, with how far behind ("-0:32") under it.
    val behind = remember(tick, info.shift, info.paused, info.scan) { if (info.shift) kept?.first ?: info.behindMs() else 0L }
    val showLive = info.shift && (info.paused || info.scan != 0 || behind > LIVE_SLACK_MS)
    val buttons = OsdButton.entries.filter {
        when (it) {
            OsdButton.RECORD -> info.recordButton
            OsdButton.REWIND, OsdButton.FORWARD -> info.shift
            OsdButton.LIVE -> showLive
            OsdButton.MULTIVIEW -> MULTIVIEW_BUTTON
            else -> true
        }
    }
    var focused by remember { mutableStateOf<OsdButton?>(OsdButton.PLAY) }
    // Where the left block ends: the shading starts below it (the text there reads by its own shadow).
    var shadeFrom by remember { mutableStateOf(Float.NaN) }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.getValue(OsdButton.PLAY).requestFocus() } }

    Box(modifier.fillMaxSize().testTag("playerOsd").drawBehind {
        // One smooth vertical fade from just below the badges to the bottom: no band over the left block, no hard edge.
        val top = if (shadeFrom.isNaN()) size.height * .6f else shadeFrom
        drawRect(Brush.verticalGradient(0f to Color.Transparent, .35f to Color(0x66000000), 1f to Color(0xD9000000), startY = top, endY = size.height),
            Offset(0f, top), Size(size.width, size.height - top))
    }) {
        // One block anchored to the bottom; fixed gaps (OsdSpacing), so a missing line just makes it shorter.
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(bottom = OsdSpacing.bottom)) {
            Column(Modifier.padding(start = screenStartPadding).widthIn(max = 560.dp)
                .onGloballyPositioned { shadeFrom = it.positionInRoot().y + it.size.height }) {
                info.channel?.let { ch ->
                    // Trimmed of its transparent margins (the guide's logo cache) and pinned left: its visible edge on the title's.
                    org.imdtv.iptvtv.ui.ListLogo(ch, info.logoSource, 120.dp, 34.dp, Modifier.size(120.dp, 34.dp).testTag("osdLogo"), alignment = Alignment.CenterStart) {
                        Text(info.channelName, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, style = OSD_SHADOW)
                    }
                    Spacer(Modifier.height(OsdSpacing.logoToTitle))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(info.title, fontSize = 24.sp * org.imdtv.iptvtv.ui.LocalTitleScale.current, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, style = OSD_SHADOW,
                        modifier = Modifier.weight(1f, fill = false).testTag("osdTitle"))
                    if (info.recording) Text(stringResource(R.string.osd_rec), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White,
                        modifier = Modifier.background(REC_RED, RoundedCornerShape(3.dp)).padding(horizontal = 6.dp, vertical = 1.dp).testTag("osdRec"))
                }
                info.episode?.let { Text(it, fontSize = 16.sp, color = Color(0xE6FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis, style = OSD_SHADOW,
                    modifier = Modifier.padding(top = OsdSpacing.titleToEpisode).testTag("osdEpisode")) }
                if (info.badges.isNotEmpty()) Row(Modifier.padding(top = OsdSpacing.toBadges), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    info.badges.forEach { b ->
                        Text(b, fontSize = 11.sp, color = Color(0xE6FFFFFF), maxLines = 1, style = OSD_SHADOW,
                            modifier = Modifier.shadowBox().border(1.dp, Color(0x99FFFFFF), RoundedCornerShape(2.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
                    }
                }
            }
            Spacer(Modifier.height(OsdSpacing.infoToProgress))
            // Start time and "Xm left" on the same side margins as the block above (screenStartPadding).
            if (seekable) SeekRow(info, kept!!, tick, bar, barFocus, onFocus = { barFocused = it }, onDown = { runCatching { focus.getValue(OsdButton.PLAY).requestFocus() } },
                onOk = { bar.target?.let { bar.target = null; actions.onSeekBehind(it) } ?: run { if (info.paused) actions.onPlayPause() } },
                onLive = { bar.target = null; runCatching { focus.getValue(OsdButton.PLAY).requestFocus() }; actions.onLive() })
            else Row(Modifier.fillMaxWidth().padding(horizontal = screenStartPadding), verticalAlignment = Alignment.CenterVertically) {
                Text(startText, fontSize = 15.sp, color = Color.White, maxLines = 1, style = OSD_SHADOW, modifier = Modifier.width(76.dp))
                Box(Modifier.weight(1f).height(16.dp).testTag("osdProgress").drawBehind {
                    val h = 4.dp.toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2, h / 2)
                    drawRoundRect(Color(0x33FFFFFF), Offset(0f, y), Size(size.width, h), r)
                    if (fraction > 0f) drawRoundRect(guideProgressBlue, Offset(0f, y), Size(size.width * fraction, h), r)
                })
                Text(if (leftMs >= 0) stringResource(R.string.osd_left, hm(leftMs)) else "", fontSize = 15.sp, color = Color.White, maxLines = 1, style = OSD_SHADOW,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(96.dp))
            }
            Spacer(Modifier.height(OsdSpacing.progressToButtons))
            // Each button carries its own label slot under it (fixed height, drawn wider than the button without
            // widening it): the name shows under the focused one, so it follows focus and nothing moves.
            Row(Modifier.align(Alignment.CenterHorizontally), horizontalArrangement = Arrangement.spacedBy(OsdSpacing.buttonGap), verticalAlignment = Alignment.Top) {
                buttons.forEach { b ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        OsdCircle(b, info, focused == b, Modifier.focusRequester(focus.getValue(b)).onFocusChanged { if (it.isFocused) focused = b else if (focused == b) focused = null }
                            .onKeyEvent { e ->
                                if (e.type == KeyEventType.KeyUp && e.key in OK_KEYS) { when (b) {
                                    OsdButton.RECORD -> actions.onRecord(); OsdButton.STOP -> actions.onStop(); OsdButton.PLAY -> actions.onPlayPause()
                                    OsdButton.GUIDE -> actions.onGuide(); OsdButton.MULTIVIEW -> actions.onMultiview()
                                    OsdButton.REWIND -> actions.onRewind(); OsdButton.FORWARD -> actions.onForward()
                                    // LIVE goes once at the live edge: focus moves to Play/Pause first, so it isn't left nowhere.
                                    OsdButton.LIVE -> { runCatching { focus.getValue(OsdButton.PLAY).requestFocus() }; actions.onLive() }
                                }; return@onKeyEvent true }
                                if (e.type != KeyEventType.KeyDown) return@onKeyEvent e.key in OK_KEYS
                                when (e.key) {
                                    // Up to the seek bar when there's something to seek.
                                    Key.DirectionUp -> { if (seekable) runCatching { barFocus.requestFocus() }; true }
                                    Key.DirectionDown -> { actions.onMore(); true }
                                    in OK_KEYS -> true
                                    else -> false
                                }
                            })
                        val shown by androidx.compose.animation.core.animateFloatAsState(if (focused == b) 1f else 0f, androidx.compose.animation.core.tween(150), label = "osdLabel")
                        Box(Modifier.padding(top = OsdSpacing.buttonToLabel).height(OsdSpacing.labelHeight).width(44.dp), contentAlignment = Alignment.TopCenter) {
                            val name = stringResource(if (b == OsdButton.PLAY && !info.paused) R.string.osd_pause else b.labelRes)
                            val label = when (b) {
                                // Its speed while it runs: "Rewind 3x".
                                OsdButton.REWIND -> if (info.scan < 0) "$name ${-info.scan}x" else name
                                OsdButton.FORWARD -> if (info.scan > 0) "$name ${info.scan}x" else name
                                OsdButton.LIVE -> "$name  ${org.imdtv.iptvtv.ui.shiftLabel(behind)}"
                                else -> name
                            }
                            if (shown > 0f) Text(label, fontSize = 13.sp, color = Color.White, maxLines = 1,
                                softWrap = false, modifier = Modifier.wrapContentWidth(unbounded = true).graphicsLayer { alpha = shown }.testTag("osdLabel_${b.name}"))
                        }
                    }
                }
            }
        }
    }
}

/** The OSD's spacing, in one place: the block's gaps top to bottom and its distance from the bottom (inside the TV-safe area). */
object OsdSpacing {
    val logoToTitle = 8.dp
    val titleToEpisode = 4.dp
    val toBadges = 10.dp
    val infoToProgress = 24.dp
    val progressToButtons = 22.dp
    val buttonGap = 16.dp
    val buttonToLabel = 8.dp
    val labelHeight = 18.dp
    val bottom = 28.dp
}

private val REC_RED = Color(0xFFE53935)

/** A soft shadow under the left block's text: readable over a bright picture without a dark box. */
private val OSD_SHADOW = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color(0xB3000000), Offset(0f, 2f), blurRadius = 6f))

/** A badge's faint backing, just enough that its outline reads on white. */
private fun Modifier.shadowBox() = background(Color(0x33000000), RoundedCornerShape(2.dp))

@Composable
private fun OsdCircle(b: OsdButton, info: OsdInfo, focused: Boolean, modifier: Modifier) {
    val fg = if (focused) guideProgressBlue else Color.White
    Box(modifier.size(44.dp).graphicsLayer { val s = if (focused) 1.1f else 1f; scaleX = s; scaleY = s }.focusable().clip(CircleShape)
        .background(if (focused) Color(0x99000000) else Color(0x59000000))
        .then(if (focused) Modifier.border(2.dp, guideProgressBlue, CircleShape) else Modifier).testTag("osd_${b.name}"),
        contentAlignment = Alignment.Center) {
        if (b == OsdButton.LIVE) {
            val word = stringResource(R.string.osd_live)
            Text(word, fontSize = if (word.length > 5) 8.sp else 10.sp, fontWeight = FontWeight.Bold, color = fg, maxLines = 1, softWrap = false)
            return@Box
        }
        Canvas(Modifier.size(20.dp)) {
            when (b) {
                OsdButton.LIVE -> Unit
                OsdButton.REWIND -> { twin(fg, left = true); if (info.scan < 0) drawCircle(guideProgressBlue, 2.dp.toPx(), Offset(size.width / 2, size.height + 4.dp.toPx())) }
                OsdButton.FORWARD -> { twin(fg, left = false); if (info.scan > 0) drawCircle(guideProgressBlue, 2.dp.toPx(), Offset(size.width / 2, size.height + 4.dp.toPx())) }
                OsdButton.RECORD -> if (info.recording) { drawCircle(REC_RED, size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.5.dp.toPx())); drawCircle(REC_RED, size.minDimension / 4) }
                    else drawCircle(REC_RED, size.minDimension / 2 - 1.dp.toPx())
                OsdButton.STOP -> drawRect(fg, Offset(size.width * .2f, size.height * .2f), Size(size.width * .6f, size.height * .6f))
                OsdButton.PLAY -> if (info.paused) playIcon(fg) else { val w = size.width * .2f
                    drawRect(fg, Offset(size.width * .22f, size.height * .15f), Size(w, size.height * .7f)); drawRect(fg, Offset(size.width * .58f, size.height * .15f), Size(w, size.height * .7f)) }
                OsdButton.GUIDE -> for (i in 0 until 4) drawRect(fg, Offset(size.width * .12f, size.height * (.18f + i * .2f)), Size(size.width * .76f, 1.8.dp.toPx()))
                OsdButton.MULTIVIEW -> { val c = size.width * .36f; val g = size.width * .1f; val o = size.width * .09f
                    for (x in 0..1) for (y in 0..1) drawRect(fg, Offset(o + x * (c + g), o + y * (c + g)), Size(c, c)) }
            }
        }
    }
}

/** Two triangles side by side, pointing left (rewind) or right (fast-forward). */
private fun DrawScope.twin(c: Color, left: Boolean) {
    val h = size.height * .6f; val top = size.height * .2f; val w = size.width * .42f
    for (i in 0..1) {
        val x0 = size.width * .08f + i * w
        drawPath(Path().apply {
            if (left) { moveTo(x0 + w, top); lineTo(x0, top + h / 2); lineTo(x0 + w, top + h) }
            else { moveTo(x0, top); lineTo(x0 + w, top + h / 2); lineTo(x0, top + h) }
            close()
        }, c)
    }
}

/** LIVE shows once the picture is more than this behind the live edge (a stream's normal delay doesn't count). */
private const val LIVE_SLACK_MS = 3_000L

private fun DrawScope.playIcon(c: Color) = drawPath(Path().apply {
    moveTo(size.width * .28f, size.height * .15f); lineTo(size.width * .85f, size.height * .5f); lineTo(size.width * .28f, size.height * .85f); close()
}, c)

/** The seek bar's choice: how far behind live to jump to ([target], null = none being chosen), and a press-or-let-go count. */
@androidx.compose.runtime.Stable
internal class SeekState {
    var target by mutableStateOf<Long?>(null)
    var commits by androidx.compose.runtime.mutableIntStateOf(0)
    var holding = false
    val bump = androidx.compose.animation.core.Animatable(0f)
}

/** One Left/Right step on the seek bar: 10 s, and longer while the key is held (30 s, 1 min, 5 min). */
internal fun seekStep(repeat: Int): Long = when {
    repeat < 8 -> 10_000L
    repeat < 20 -> 30_000L
    repeat < 40 -> 60_000L
    else -> 300_000L
}

/** Where the seek bar can go: [from] ms behind live moved [dir] steps' worth (+ = back), within live (0) and the oldest kept. */
internal fun seekTo(from: Long, dir: Int, repeat: Int, most: Long): Long = (from + dir * seekStep(repeat)).coerceIn(0, maxOf(most, 0))

/** Once Left/Right stop for this long, the seek bar's choice is played. */
internal const val SEEK_SETTLE_MS = 600L

/**
 * The progress row as live pause's seek bar: the programme the picture is in from start to end, what's kept lighter, live
 * (red mark) and where the picture is (solid blue to it; a round handle while focused or seeking). Left/Right choose a place
 * (held: faster), the jump is made once they stop; OK plays from it; Right at live goes live; Down back to the buttons.
 */
@Composable
private fun SeekRow(info: OsdInfo, kept: Pair<Long, Long>, now: Long, bar: SeekState, barFocus: FocusRequester, onFocus: (Boolean) -> Unit,
                    onDown: () -> Unit, onOk: () -> Unit, onLive: () -> Unit) {
    val (behind, most) = kept
    val shown = bar.target ?: behind
    val at = now - shown // the moment on screen (or chosen)
    val oldest = now - most
    // The programme the picture is in: after a programme change while paused, the bar is still the one being watched.
    val prog = info.programmeAt(at) ?: info.programme
    val start = prog?.start ?: oldest
    val stop = prog?.stop?.takeIf { it > start } ?: maxOf(now, start + 1)
    fun frac(t: Long) = ((t - start).toFloat() / (stop - start)).coerceIn(0f, 1f)
    var focused by remember { mutableStateOf(false) }
    var width by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    fun bump(dir: Int) = scope.launch {
        val x = with(density) { 6.dp.toPx() } * -dir // back (+) bumps left
        bar.bump.snapTo(0f); bar.bump.animateTo(x, androidx.compose.animation.core.tween(60)); bar.bump.animateTo(0f, androidx.compose.animation.core.tween(120))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = screenStartPadding), verticalAlignment = Alignment.CenterVertically) {
        Text(prog?.let { clockTime(it.start) }.orEmpty(), fontSize = 15.sp, color = Color.White, maxLines = 1, style = OSD_SHADOW, modifier = Modifier.width(76.dp))
        Box(Modifier.weight(1f).height(16.dp).graphicsLayer { translationX = bar.bump.value }
            .onSizeChanged { width = it.width }
            .focusRequester(barFocus).onFocusChanged { focused = it.isFocused; onFocus(it.isFocused) }
            .onKeyEvent { e ->
                val dir = when (e.key) { Key.DirectionLeft -> 1; Key.DirectionRight -> -1; else -> 0 }
                if (dir != 0) {
                    if (e.type == KeyEventType.KeyDown) {
                        val repeat = e.nativeKeyEvent.repeatCount
                        val from = bar.target ?: behind
                        // Right at live: go live (clears "Behind live").
                        if (dir < 0 && from <= LIVE_SLACK_MS && repeat == 0) { if (behind > LIVE_SLACK_MS || info.paused) onLive() else bump(dir); return@onKeyEvent true }
                        val to = seekTo(from, dir, repeat, most)
                        if (to == from || (from + dir * seekStep(repeat)) !in 0..most) { if (repeat == 0 || to == from) bump(dir) }
                        bar.target = to
                        bar.holding = true
                    } else if (e.type == KeyEventType.KeyUp) bar.holding = false
                    bar.commits++ // restarts the settle wait: the jump comes once the keys stop
                    return@onKeyEvent true
                }
                when {
                    e.key == Key.DirectionDown -> { if (e.type == KeyEventType.KeyDown) onDown(); true }
                    e.key == Key.DirectionUp -> true
                    e.key in OK_KEYS -> { if (e.type == KeyEventType.KeyUp) onOk(); true }
                    else -> false
                }
            }.focusable().testTag("osdSeekBar").drawBehind {
                val h = (if (focused) 6.dp else 4.dp).toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2, h / 2)
                drawRoundRect(Color(0x33FFFFFF), Offset(0f, y), Size(size.width, h), r)
                // What can be gone back to: the oldest kept up to live.
                val k0 = frac(oldest) * size.width; val k1 = frac(now) * size.width
                if (k1 > k0) drawRoundRect(Color(0x59FFFFFF), Offset(k0, y), Size(k1 - k0, h), r)
                val p = frac(at) * size.width
                if (p > 0f) drawRoundRect(guideProgressBlue, Offset(0f, y), Size(p, h), r)
                // Live: a red mark, when live is inside this programme.
                if (now in start..stop) drawRect(LIVE_RED, Offset(k1 - 1.dp.toPx(), size.height / 2 - 6.dp.toPx()), Size(2.dp.toPx(), 12.dp.toPx()))
                if (focused || bar.target != null) {
                    drawCircle(guideProgressBlue, 7.dp.toPx(), Offset(p, size.height / 2))
                    drawCircle(Color.White, 7.dp.toPx(), Offset(p, size.height / 2), style = Stroke(1.5.dp.toPx()))
                }
            }) {
            // Above the bar: how far behind live; while choosing, the chosen time over the handle.
            val label = when {
                bar.target != null -> if (shown <= LIVE_SLACK_MS) stringResource(R.string.osd_live) else "${clockTime(at)} · ${stringResource(R.string.osd_behind_live, hm(shown))}"
                shown > LIVE_SLACK_MS -> stringResource(R.string.osd_behind_live, hm(shown))
                else -> null
            }
            if (label != null) {
                val labelW = 220.dp
                val x = if (bar.target == null) 0 else with(density) { (frac(at) * width - labelW.toPx() / 2).toInt().coerceIn(0, maxOf(0, width - labelW.roundToPx())) }
                Box(Modifier.width(labelW).offset { androidx.compose.ui.unit.IntOffset(x, -(22.dp.roundToPx())) },
                    contentAlignment = if (bar.target == null) Alignment.CenterStart else Alignment.Center) {
                    Text(label, fontSize = 13.sp, color = Color.White, maxLines = 1, softWrap = false, style = OSD_SHADOW, modifier = Modifier.testTag("osdBehindLive"))
                }
            }
        }
        Text(prog?.let { stringResource(R.string.osd_left, hm((it.stop - at).coerceAtLeast(0))) }.orEmpty(), fontSize = 15.sp, color = Color.White, maxLines = 1, style = OSD_SHADOW,
            textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(96.dp))
    }
}

private val LIVE_RED = Color(0xFFFF3B3B)
