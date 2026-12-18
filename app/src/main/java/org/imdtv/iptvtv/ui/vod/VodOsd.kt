package org.imdtv.iptvtv.ui.vod

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.home.guideProgressBlue
import org.imdtv.iptvtv.ui.live.SEEK_SETTLE_MS
import org.imdtv.iptvtv.ui.live.seekStep
import org.imdtv.iptvtv.ui.screenStartPadding

/** What the movie/series controls show about the title (the rest is read from the player once a second). */
class VodOsdInfo(
    val title: String,
    /** "SERIES · SEASON 2", "MOVIE"; null = nothing above the title (a recording, catch-up). */ val kicker: String? = null,
    /** "S2:E4 · You Can See Everything". */ val episode: String? = null,
    /** "2024 · Drama · ★ 8.1". */ val meta: String? = null,
    /** The next episode ("S2:E5 · Low Tide"), shown in the last minutes; null = none or not yet. */ val upNext: String? = null,
    val hasNext: Boolean = false,
    /** An add-on title: Sources reopens its stream list. */ val hasSources: Boolean = false,
    /** A series episode: Episodes shows the series' episodes beside the picture. */ val hasEpisodes: Boolean = false,
)

/** Where playback is, read once a second while the controls show. */
data class VodClock(val positionMs: Long, val durationMs: Long, val bufferedMs: Long, val playing: Boolean, val speed: Float = 1f,
                    val badges: List<VodBadge> = emptyList())

/** A badge: "1080p", "HDR10" ([gold]), "HEVC", "5.1", "EN", "CC". */
data class VodBadge(val text: String, val gold: Boolean = false)

class VodOsdActions(
    val onPlayPause: () -> Unit, val onSeekTo: (Long) -> Unit, val onNext: () -> Unit = {},
    val onAudio: () -> Unit = {}, val onSubtitles: () -> Unit = {}, val onSources: () -> Unit = {}, val onSettings: () -> Unit = {},
    val onEpisodes: () -> Unit = {},
    /** The bar has focus, a seek is being chosen, or it's paused: the controls stay open meanwhile. */ val onBusy: (Boolean) -> Unit = {},
)

/** The buttons, left to right; Next and Sources only when there is one. */
enum class VodButton(val labelRes: Int) {
    RESTART(R.string.vod_osd_restart), BACK(R.string.vod_osd_back10), PLAY(R.string.osd_play), FORWARD(R.string.vod_osd_fwd30), NEXT(R.string.vod_osd_next),
    EPISODES(R.string.vod_osd_episodes),
    AUDIO(R.string.vod_osd_audio), SUBTITLES(R.string.vod_osd_subtitles), SOURCES(R.string.vod_osd_sources), SETTINGS(R.string.vod_osd_settings),
}

/** −10 s and +30 s (user, 18 Dec). */
const val VOD_BACK_MS = 10_000L
const val VOD_FORWARD_MS = 30_000L

private val OK_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)
private val SHADOW = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color(0xA6000000), Offset(0f, 2f), blurRadius = 8f))
private val MUTED = Color(0xA8FFFFFF)

/**
 * The movie/series player's controls (live TV has its own, PlayerOsd): the title block top left on the app's margin, the clock
 * and "Ends at" top right, the progress bar with times, and the buttons (Restart, −10, Play/Pause, +30, Next episode | Audio,
 * Subtitles, Sources, Settings). A light fade only where text sits: the picture stays visible. While shown it reads the player
 * once a second; nothing runs while it's closed. [seekFirst] ±1: opened by Left/Right, the bar has focus and takes that step.
 */
@Composable
fun VodOsd(info: VodOsdInfo, read: () -> VodClock, actions: VodOsdActions, seekFirst: Int = 0, modifier: Modifier = Modifier) {
    val clock by produceState(read()) { while (true) { delay(1_000 - System.currentTimeMillis() % 1_000); value = read() } }
    val now = remember(clock) { System.currentTimeMillis() }
    val buttons = VodButton.entries.filter { when (it) { VodButton.NEXT -> info.hasNext; VodButton.SOURCES -> info.hasSources; VodButton.EPISODES -> info.hasEpisodes; else -> true } }
    val focus = remember { VodButton.entries.associateWith { FocusRequester() } }
    var focused by remember { mutableStateOf<VodButton?>(VodButton.PLAY) }
    val barFocus = remember { FocusRequester() }
    var barFocused by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<Long?>(null) }
    var commits by remember { mutableIntStateOf(0) }
    var holding by remember { mutableStateOf(false) }
    LaunchedEffect(barFocused, target != null, clock.playing) { actions.onBusy(barFocused || target != null || !clock.playing) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { actions.onBusy(false) } }
    // Steps add up while Left/Right are pressed or held; one seek once they stop.
    LaunchedEffect(commits) { if (commits > 0) { delay(SEEK_SETTLE_MS); if (!holding) { target?.let(actions.onSeekTo); target = null } } }
    fun step(dir: Int, repeat: Int) {
        if (clock.durationMs <= 0) return
        target = ((target ?: clock.positionMs) + dir * seekStep(repeat)).coerceIn(0, clock.durationMs)
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (seekFirst != 0) { runCatching { barFocus.requestFocus() }; step(seekFirst, 0); commits++ }
        else runCatching { focus.getValue(VodButton.PLAY).requestFocus() }
    }
    val shown = target ?: clock.positionMs
    val left = (clock.durationMs - shown).coerceAtLeast(0)

    Box(modifier.fillMaxSize().testTag("vodOsd").drawBehind {
        // Light and soft, only behind the text: no dark band over the picture.
        drawRect(Brush.verticalGradient(0f to Color(0x61000000), .22f to Color(0x1F000000), .34f to Color.Transparent))
        drawRect(Brush.verticalGradient(.66f to Color.Transparent, .78f to Color(0x24000000), 1f to Color(0x66000000)))
    }) {
        // Top: the title block on the app's left margin; the clock and when it ends on the right one.
        Row(Modifier.fillMaxWidth().padding(start = screenStartPadding, end = screenStartPadding, top = 22.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).widthIn(max = 620.dp)) {
                info.kicker?.let { Text(it, fontSize = 11.sp, color = MUTED, letterSpacing = .3.sp, maxLines = 1, style = SHADOW) }
                Text(info.title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = SHADOW, modifier = Modifier.padding(top = 3.dp).testTag("vodTitle"))
                info.episode?.let { Text(it, fontSize = 15.sp, color = Color(0xEBFFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis, style = SHADOW,
                    modifier = Modifier.padding(top = 4.dp).testTag("vodEpisode")) }
                info.meta?.let { Text(it, fontSize = 11.5.sp, color = MUTED, maxLines = 1, style = SHADOW, modifier = Modifier.padding(top = 5.dp)) }
                if (clock.badges.isNotEmpty()) Row(Modifier.padding(top = 8.dp).testTag("vodBadges"), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    clock.badges.forEach { b ->
                        val c = if (b.gold) Color(0xFFFFC83D) else Color.White
                        Text(b.text, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = c, maxLines = 1,
                            modifier = Modifier.background(Color(0x2E000000), RoundedCornerShape(3.dp)).border(1.dp, c.copy(alpha = if (b.gold) 1f else .65f), RoundedCornerShape(3.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp))
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(clockTime(now), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White, style = SHADOW)
                if (clock.durationMs > 0) Text(stringResource(R.string.vod_osd_ends, clockTime(now + (left / clock.speed.coerceAtLeast(.25f)).toLong())),
                    fontSize = 11.5.sp, color = MUTED, style = SHADOW, modifier = Modifier.padding(top = 3.dp).testTag("vodEnds"))
            }
        }
        // Up next: the last minutes of an episode only.
        info.upNext?.let { label ->
            Row(Modifier.align(Alignment.BottomEnd).padding(end = screenStartPadding, bottom = 150.dp).width(220.dp).clip(RoundedCornerShape(8.dp))
                .background(Color(0x9E0E121A)).padding(8.dp).testTag("vodUpNext"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(78.dp, 44.dp).clip(RoundedCornerShape(4.dp)).background(Brush.linearGradient(listOf(Color(0xFF3A4D68), Color(0xFF1A2738)))),
                    contentAlignment = Alignment.Center) { Icon(painterResource(androidx.media3.ui.R.drawable.exo_ic_skip_next), null, tint = Color(0xCCFFFFFF), modifier = Modifier.size(20.dp)) }
                Column(Modifier.padding(start = 9.dp)) {
                    Text(stringResource(R.string.vod_osd_up_next, duration(left)), fontSize = 9.5.sp, color = MUTED, maxLines = 1)
                    Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    Text(stringResource(R.string.vod_osd_play_now), fontSize = 10.sp, color = guideProgressBlue, maxLines = 1, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(bottom = 18.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = screenStartPadding), verticalAlignment = Alignment.CenterVertically) {
                Text(duration(shown), fontSize = 15.sp, color = Color.White, maxLines = 1, style = SHADOW, modifier = Modifier.width(76.dp).testTag("vodElapsed"))
                SeekBar(clock, target, barFocused, barFocus, Modifier.weight(1f).padding(horizontal = 12.dp).onFocusChanged { barFocused = it.isFocused }
                    .onKeyEvent { e ->
                        val dir = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> 0 }
                        when {
                            dir != 0 -> {
                                if (e.type == KeyEventType.KeyDown) { step(dir, e.nativeKeyEvent.repeatCount); holding = true }
                                else if (e.type == KeyEventType.KeyUp) holding = false
                                commits++
                                true
                            }
                            e.key == Key.DirectionDown -> { if (e.type == KeyEventType.KeyDown) runCatching { focus.getValue(VodButton.PLAY).requestFocus() }; true }
                            e.key == Key.DirectionUp -> true
                            e.key in OK_KEYS -> { if (e.type == KeyEventType.KeyUp) { target?.let { actions.onSeekTo(it); target = null } ?: actions.onPlayPause() }; true }
                            else -> false
                        }
                    })
                Text(if (clock.durationMs > 0) "-" + duration(left) else "", fontSize = 15.sp, color = Color.White, maxLines = 1, style = SHADOW,
                    textAlign = TextAlign.End, modifier = Modifier.width(76.dp).testTag("vodLeft"))
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.align(Alignment.CenterHorizontally), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                buttons.forEach { b ->
                    if (b == VodButton.AUDIO) Box(Modifier.padding(top = 9.dp).width(1.dp).height(26.dp).background(Color(0x4DFFFFFF)))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Circle(b, clock.playing, focused == b, Modifier.focusRequester(focus.getValue(b))
                            .onFocusChanged { if (it.isFocused) focused = b else if (focused == b) focused = null }
                            .onKeyEvent { e ->
                                if (e.type == KeyEventType.KeyUp && e.key in OK_KEYS) {
                                    when (b) {
                                        VodButton.RESTART -> actions.onSeekTo(0)
                                        VodButton.BACK -> actions.onSeekTo((clock.positionMs - VOD_BACK_MS).coerceAtLeast(0))
                                        VodButton.PLAY -> actions.onPlayPause()
                                        VodButton.FORWARD -> actions.onSeekTo((clock.positionMs + VOD_FORWARD_MS).let { if (clock.durationMs > 0) it.coerceAtMost(clock.durationMs) else it })
                                        VodButton.NEXT -> actions.onNext()
                                        VodButton.EPISODES -> actions.onEpisodes()
                                        VodButton.AUDIO -> actions.onAudio()
                                        VodButton.SUBTITLES -> actions.onSubtitles()
                                        VodButton.SOURCES -> actions.onSources()
                                        VodButton.SETTINGS -> actions.onSettings()
                                    }
                                    return@onKeyEvent true
                                }
                                if (e.type != KeyEventType.KeyDown) return@onKeyEvent e.key in OK_KEYS
                                when (e.key) {
                                    Key.DirectionUp -> { runCatching { barFocus.requestFocus() }; true }
                                    Key.DirectionDown, in OK_KEYS -> true
                                    else -> false
                                }
                            })
                        val name = stringResource(if (b == VodButton.PLAY && clock.playing) R.string.osd_pause else b.labelRes)
                        Box(Modifier.padding(top = 7.dp).height(18.dp).width(44.dp), contentAlignment = Alignment.TopCenter) {
                            if (focused == b) Text(name, fontSize = 13.sp, color = Color.White, maxLines = 1, softWrap = false, style = SHADOW,
                                modifier = Modifier.wrapContentWidth(unbounded = true).testTag("vodLabel_${b.name}"))
                        }
                    }
                }
            }
        }
    }
}

/** The progress line: played in blue up to the handle, what's loaded lighter; focused it thickens and shows the handle and its time. */
@Composable
private fun SeekBar(clock: VodClock, target: Long?, focused: Boolean, focus: FocusRequester, modifier: Modifier) {
    var width by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val dur = clock.durationMs.coerceAtLeast(1)
    val at = ((target ?: clock.positionMs).toFloat() / dur).coerceIn(0f, 1f)
    val loaded = (clock.bufferedMs.toFloat() / dur).coerceIn(0f, 1f)
    Box(modifier.height(16.dp).onSizeChanged { width = it.width }.focusRequester(focus).focusable().testTag("vodSeekBar").drawBehind {
        val h = (if (focused) 6.dp else 4.dp).toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2, h / 2)
        drawRoundRect(Color(0x38FFFFFF), Offset(0f, y), Size(size.width, h), r)
        if (loaded > 0f) drawRoundRect(Color(0x61FFFFFF), Offset(0f, y), Size(size.width * loaded, h), r)
        if (at > 0f) drawRoundRect(guideProgressBlue, Offset(0f, y), Size(size.width * at, h), r)
        if (focused || target != null) {
            val p = Offset(size.width * at, size.height / 2)
            drawCircle(guideProgressBlue, 7.dp.toPx(), p)
            drawCircle(Color.White, 7.dp.toPx(), p, style = Stroke(1.5.dp.toPx()))
        }
    }) {
        if (focused || target != null) {
            val labelW = 80.dp
            val x = with(density) { (at * width - labelW.toPx() / 2).toInt().coerceIn(0, maxOf(0, width - labelW.roundToPx())) }
            Box(Modifier.width(labelW).offset { IntOffset(x, -(22.dp.roundToPx())) }, contentAlignment = Alignment.Center) {
                Text(duration(target ?: clock.positionMs), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, style = SHADOW,
                    modifier = Modifier.testTag("vodSeekTime"))
            }
        }
    }
}

@Composable
private fun Circle(b: VodButton, playing: Boolean, focused: Boolean, modifier: Modifier) {
    val fg = if (focused) guideProgressBlue else Color.White
    Box(modifier.size(44.dp).graphicsLayer { val s = if (focused) 1.1f else 1f; scaleX = s; scaleY = s }.focusable().clip(CircleShape)
        .background(if (focused) Color(0x8C000000) else Color(0x4D000000))
        .then(if (focused) Modifier.border(2.dp, guideProgressBlue, CircleShape) else Modifier).testTag("vod_${b.name}"), contentAlignment = Alignment.Center) {
        val icon = when (b) {
            VodButton.RESTART -> androidx.media3.ui.R.drawable.exo_ic_skip_previous
            VodButton.BACK -> androidx.media3.ui.R.drawable.exo_ic_rewind
            VodButton.PLAY -> if (playing) androidx.media3.ui.R.drawable.exo_icon_pause else androidx.media3.ui.R.drawable.exo_icon_play
            VodButton.FORWARD -> androidx.media3.ui.R.drawable.exo_ic_forward
            VodButton.NEXT -> androidx.media3.ui.R.drawable.exo_ic_skip_next
            VodButton.AUDIO -> androidx.media3.ui.R.drawable.exo_ic_audiotrack
            VodButton.SUBTITLES -> androidx.media3.ui.R.drawable.exo_ic_subtitle_on
            VodButton.SETTINGS -> androidx.media3.ui.R.drawable.exo_ic_settings
            VodButton.SOURCES, VodButton.EPISODES -> null
        }
        if (icon != null) Icon(painterResource(icon), null, tint = fg, modifier = Modifier.size(if (b == VodButton.BACK || b == VodButton.FORWARD) 24.dp else 22.dp))
        else if (b == VodButton.EPISODES) Canvas(Modifier.size(20.dp)) { // stacked cards: the series' episodes
            val w = size.width; val h = size.height; val r = CornerRadius(1.5.dp.toPx())
            drawRoundRect(fg, Offset(w * .22f, h * .08f), Size(w * .56f, h * .1f), r)
            drawRoundRect(fg, Offset(w * .12f, h * .24f), Size(w * .76f, h * .1f), r)
            drawRoundRect(fg, Offset(0f, h * .42f), Size(w, h * .5f), r)
        }
        else Canvas(Modifier.size(18.dp)) { // a list: the add-on's sources
            for (i in 0..2) {
                val y = size.height * (.2f + i * .3f)
                drawCircle(fg, 1.4.dp.toPx(), Offset(size.width * .1f, y))
                drawRect(fg, Offset(size.width * .28f, y - .9.dp.toPx()), Size(size.width * .72f, 1.8.dp.toPx()))
            }
        }
        if (b == VodButton.BACK || b == VodButton.FORWARD) Text(if (b == VodButton.BACK) "10" else "30", fontSize = 7.sp, fontWeight = FontWeight.Bold, color = fg,
            modifier = Modifier.padding(top = 2.dp))
    }
}

/** "54:12", "2:51:38". */
internal fun duration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/**
 * The badges for what plays: picture size, HDR, video codec, audio layout and codec, the audio's language, and CC when the
 * title has subtitles. Unknowns are left out.
 */
fun vodBadges(video: Format?, audio: Format?, hasSubtitles: Boolean): List<VodBadge> = buildList {
    video?.height?.takeIf { it > 0 }?.let { h -> add(VodBadge(when { h >= 2000 -> "4K"; h >= 1300 -> "1440p"; h >= 1000 -> "1080p"; h >= 700 -> "720p"; else -> "SD" })) }
    when {
        video?.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || video?.codecs?.startsWith("dv") == true -> add(VodBadge("DOLBY VISION", gold = true))
        video?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> add(VodBadge("HDR10", gold = true))
        video?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> add(VodBadge("HLG", gold = true))
    }
    when (video?.sampleMimeType) { MimeTypes.VIDEO_H265 -> "HEVC"; MimeTypes.VIDEO_H264 -> "H.264"; MimeTypes.VIDEO_AV1 -> "AV1"; MimeTypes.VIDEO_VP9 -> "VP9"; else -> null }?.let { add(VodBadge(it)) }
    if (audio != null) {
        val layout = when (audio.channelCount) { 1 -> "MONO"; 2 -> "STEREO"; 6 -> "5.1"; 8 -> "7.1"; else -> null }
        val codec = when (audio.sampleMimeType) {
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "EAC3"; MimeTypes.AUDIO_AC3 -> "AC3"; MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "DTS"; MimeTypes.AUDIO_TRUEHD -> "TRUEHD"; MimeTypes.AUDIO_OPUS -> "OPUS"; else -> null
        }
        listOfNotNull(layout, codec).joinToString(" ").takeIf { it.isNotEmpty() }?.let { add(VodBadge(it)) }
        audio.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED && it != "und" }?.let { add(VodBadge((androidx.media3.common.util.Util.normalizeLanguageCode(it) ?: it).substringBefore("-").uppercase())) }
    }
    if (hasSubtitles) add(VodBadge("CC"))
}
