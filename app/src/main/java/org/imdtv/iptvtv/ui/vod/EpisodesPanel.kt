package org.imdtv.iptvtv.ui.vod

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.home.guideProgressBlue

/**
 * The series' episodes over the right of the player (its Episodes button): season chips, then one card per episode
 * (picture with "S1 E3", title, two lines of its plot), the one playing marked. A third of the screen, so the picture
 * stays in view; it opens on the episode playing. OK plays one; Back closes it (MenuFrame-like keys from the caller).
 */
@Composable
fun EpisodesPanel(episodes: List<Episode>, playing: String?, onPick: (Episode) -> Unit, modifier: Modifier = Modifier) {
    val seasons = remember(episodes) { episodes.map { it.season }.distinct().sorted() }
    val current = episodes.firstOrNull { it.remoteId == playing }
    var season by remember(episodes) { mutableStateOf(current?.season ?: seasons.firstOrNull()) }
    val shown = remember(episodes, season) { episodes.filter { it.season == season } }
    val listState = rememberLazyListState()
    val start = remember { FocusRequester() }
    // Opens on the episode playing (or the season's first), scrolled into view.
    LaunchedEffect(Unit) {
        val i = shown.indexOfFirst { it.remoteId == playing }.coerceAtLeast(0)
        listState.scrollToItem(i)
        withFrameNanos { }
        runCatching { start.requestFocus() }
    }
    val startAt = shown.indexOfFirst { it.remoteId == playing }.coerceAtLeast(0)
    Box(modifier.fillMaxHeight().width(EPISODES_WIDTH).background(Brush.horizontalGradient(listOf(Color(0xE6101418), Color(0xF2101418))))
        .testTag("episodesPanel")) {
        Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 22.dp)) {
            Text(stringResource(R.string.vod_osd_episodes), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            if (seasons.size > 1) LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(seasons, key = { it }) { s ->
                    FocusBox(onClick = { season = s }, onFocused = { season = s }, modifier = Modifier.testTag("episodesSeason_$s")) { f ->
                        Text(stringResource(R.string.vod_season_tab, s), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                            color = if (s == season) Color.Black else Color(0xB3FFFFFF),
                            modifier = Modifier.border(1.5.dp, if (f) Color.White else Color.Transparent, RoundedCornerShape(16.dp)).padding(2.dp)
                                .clip(RoundedCornerShape(14.dp)).background(if (s == season) Color.White else Color(0x1AFFFFFF))
                                .padding(horizontal = 12.dp, vertical = 5.dp))
                    }
                }
            }
            LazyColumn(Modifier.padding(top = 12.dp).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown.size, key = { shown[it].remoteId }) { i ->
                    val ep = shown[i]
                    val now = ep.remoteId == playing
                    FocusBox(onClick = { onPick(ep) }, modifier = (if (i == startAt) Modifier.focusRequester(start) else Modifier).testTag("episode_${ep.remoteId}")) { f ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (f) Color(0x33FFFFFF) else Color(0x14FFFFFF))
                            .border(2.dp, if (f) Color.White else Color.Transparent, RoundedCornerShape(10.dp)).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(104.dp, 58.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF1E2833))) {
                                ep.thumb?.let { coil.compose.AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                                Text("S${ep.season} E${ep.number}", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.White,
                                    modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).background(Color(0xB3000000), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
                            }
                            Column(Modifier.padding(start = 9.dp).weight(1f)) {
                                Text(ep.title.ifBlank { stringResource(R.string.vod_osd_episode_n, ep.number) }, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                                    color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (now) Text(stringResource(R.string.vod_osd_now_playing), fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = guideProgressBlue,
                                    modifier = Modifier.padding(top = 1.dp))
                                ep.plot?.takeIf { it.isNotBlank() }?.let {
                                    Text(it, fontSize = 10.sp, lineHeight = 13.sp, color = Color(0xB3FFFFFF), maxLines = if (now) 1 else 2, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A third of the 960dp screen. */
val EPISODES_WIDTH = 320.dp
