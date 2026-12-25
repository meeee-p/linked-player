package com.linkedplayer.app.ui.stats

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.common.playedAgo
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.GlassBar
import com.linkedplayer.app.ui.parts.GlassPage
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.shared.StatsEngine
import com.linkedplayer.shared.playCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One bar's period: its numbers and top lists. */
@Composable
internal fun PeriodPage(data: StatsPlays?, from: Long, to: Long, label: String, pages: StatsPages) {
    val st by produceState<StatsEngine.Summary?>(null, data, from, to) {
        val d = data ?: return@produceState
        value = withContext(Dispatchers.Default) { StatsEngine.summary(d.plays, from, to, StatsEngine.Span.Day, topCount = 25) }
    }
    GlassPage(bar = { GlassBar(pages.back, pages.backLabel) }, under = false) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = LocalBars.current) {
            item { LargeTitle(label) }
            val s = st
            if (s == null) item { Spinner() }
            else {
                item {
                    HabitTiles("%,d".format(s.plays) to "plays", "%,d".format(s.artists) to "artists", "%,d".format(s.songs) to "songs")
                }
                topSections(s, pages)
                item { Spacer(Modifier.height(32.dp)) }
            }
        }
    }
}

/** A song, artist or album: plays over time, first and last play, how much was in Linked Player, top songs/albums. */
@Composable
internal fun EntityPage(vm: AppViewModel, data: StatsPlays?, kind: StatsEngine.Kind, key: String, pages: StatsPages) {
    var selected by remember { mutableStateOf<Int?>(null) }
    val d by produceState<StatsEngine.Detail?>(null, data, kind, key) {
        val all = data ?: return@produceState
        value = withContext(Dispatchers.Default) { StatsEngine.detail(all.plays, kind, key) }
    }
    GlassPage(bar = { GlassBar(pages.back, pages.backLabel) }, under = false) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = LocalBars.current) {
            val x = d
            if (x == null) { item { Spinner() }; return@LazyColumn }
            item {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Artwork(x.songId?.toLongOrNull(), 160.dp, corner = if (kind == StatsEngine.Kind.Artist) 80.dp else 12.dp)
                    Spacer(Modifier.height(10.dp))
                    Text(x.name, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    if (x.detail.isNotBlank()) Text(x.detail, fontSize = 18.sp, color = Secondary, textAlign = TextAlign.Center)
                    val song = x.songId?.toLongOrNull()?.let(vm::songById)
                    if (song != null) {
                        Spacer(Modifier.height(8.dp))
                        FilledTonalButton(onClick = {
                            when (kind) {
                                StatsEngine.Kind.Song -> pages.play(song.id)
                                StatsEngine.Kind.Artist -> pages.openLibrary("artist/${song.libraryArtist}")
                                StatsEngine.Kind.Album -> vm.albumIdFor(song.id)?.let { pages.openLibrary("album/$it") }
                            }
                        }) { Text(if (kind == StatsEngine.Kind.Song) "Play" else "Open in Library") }
                    }
                }
            }
            item {
                HabitTiles(
                    "%,d".format(x.plays) to "plays",
                    (x.first?.let { StatsEngine.shortDate(it) } ?: "–") to "first played",
                    (x.last?.let { playedAgo(it * 1000) } ?: "–") to "last played",
                )
            }
            if (pages.everything) item { LinkedShare(x.appPlays, x.plays) }
            item { StatsHeader("Plays Over Time") }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    PlaysChart(x.buckets, selected) { selected = it }
                    selected?.let { x.buckets.getOrNull(it) }?.let { b ->
                        Text("${bucketLabel(b, x.unit)}: ${playCount(b.plays)}", fontSize = 14.sp, color = Secondary)
                    }
                }
            }
            entries("Top Songs", x.topSongs, StatsEngine.Kind.Song, pages)
            entries("Top Albums", x.topAlbums, StatsEngine.Kind.Album, pages)
            item { Spacer(Modifier.height(32.dp)) }
        }
    }
}
