package org.imdtv.iptvtv.ui.vod

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.addons.RankedStream
import org.imdtv.iptvtv.data.addons.StreamBlock
import org.imdtv.iptvtv.data.addons.StreamGroup
import org.imdtv.iptvtv.ui.MenuFrame
import org.imdtv.iptvtv.ui.MenuItem
import org.imdtv.iptvtv.ui.theme.LocalTheme

/**
 * The streams the add-ons give for a title, best first (Settings › Addons › Sources: language, quality, what this box plays,
 * add-on order), filling in as each answers: language and quality, the add-on, the top one marked Best match. OK plays one;
 * a stream that can't play here (torrent, YouTube, web page) shows greyed with the reason. Back closes it.
 */
@Composable
fun StreamPicker(vm: VodViewModel) {
    val choice by vm.streamChoice.collectAsState()
    val ch = choice ?: return
    MenuFrame(ch.title, onDismiss = vm::cancelStreams) { first ->
        // The first stream takes focus once one exists (the frame's own first request ran before any had arrived).
        LaunchedEffect(ch.ranked.isNotEmpty()) { if (ch.ranked.isNotEmpty()) { withFrameNanos { }; runCatching { first.requestFocus() } } }
        if (ch.auto) Text(stringResource(R.string.vod_streams_auto), fontSize = 12.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(bottom = 6.dp))
        val loading = !ch.asked || ch.groups.any { it.state == StreamGroup.State.LOADING }
        // Each add-on's state on one line: "Torrentio 24 · MediaFusion searching…"
        if (ch.groups.isNotEmpty()) Text(ch.groups.map { g -> g.addon + " " + groupState(g) }.joinToString("  ·  "), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            color = LocalTheme.current.colors.muted, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp))
        val best = ch.ranked.firstOrNull()?.takeIf { it.stream.playUrl != null }
        ch.ranked.forEachIndexed { i, r ->
            MenuItem(label(r), if (i == 0) Modifier.focusRequester(first) else Modifier, enabled = r.stream.playUrl != null, note = note(r),
                badge = if (r === best) stringResource(R.string.vod_source_best) else null) { vm.pickStream(r.stream) }
        }
        if (!ch.asked) Text(stringResource(R.string.vod_streams_asking), fontSize = 14.sp, color = LocalTheme.current.colors.muted)
        else if (ch.groups.isEmpty()) Text(stringResource(R.string.vod_streams_no_addons), fontSize = 14.sp, color = LocalTheme.current.colors.muted)
        else if (!loading && ch.ranked.none { it.stream.playUrl != null }) Text(stringResource(R.string.vod_streams_none), fontSize = 14.sp, color = LocalTheme.current.colors.muted,
            modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun groupState(g: StreamGroup): String = when (g.state) {
    StreamGroup.State.LOADING -> stringResource(R.string.vod_streams_group_loading)
    StreamGroup.State.TIMEOUT -> stringResource(R.string.vod_streams_group_timeout)
    StreamGroup.State.FAILED -> stringResource(R.string.vod_streams_group_failed)
    StreamGroup.State.DONE -> if (g.streams.isEmpty()) stringResource(R.string.vod_streams_group_empty) else g.streams.size.toString()
}

/** "EN · 1080p  Torrentio 4K" (language and quality first, then the stream's own name). */
internal fun label(r: RankedStream): String =
    (listOfNotNull(r.languageLabel, r.qualityLabel).joinToString(" · ").let { if (it.isEmpty()) "" else "$it   " }) +
        r.stream.name.lineSequence().firstOrNull().orEmpty().ifBlank { r.addon }

/** The add-on, then the stream's description (size, source…) on one line, and why it can't play here if so. */
@Composable
private fun note(r: RankedStream): String {
    val why = when (r.stream.blocked) {
        null -> null
        StreamBlock.TORRENT -> stringResource(R.string.vod_stream_needs_torrent)
        StreamBlock.YOUTUBE -> stringResource(R.string.vod_stream_youtube)
        StreamBlock.EXTERNAL -> stringResource(R.string.vod_stream_external)
        StreamBlock.OTHER -> stringResource(R.string.vod_stream_unsupported)
    }
    return listOfNotNull(r.addon, r.stream.description?.lines()?.filter { it.isNotBlank() }?.take(3)?.joinToString("  "), why?.let { "($it)" }).joinToString("  ·  ")
}
