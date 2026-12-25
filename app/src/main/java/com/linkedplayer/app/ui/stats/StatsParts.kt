package com.linkedplayer.app.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.common.playedAgo
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.shared.StatsEngine
import com.linkedplayer.shared.StatsPlay
import com.linkedplayer.shared.playCount
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun listened(seconds: Long): String {
    val minutes = seconds / 60
    val hours = minutes / 60
    return when {
        minutes < 60 -> "$minutes min"
        hours < 100 -> "$hours h ${minutes % 60} m"
        else -> "%,d h".format(hours)
    }
}

internal fun fmt(pattern: String, t: Long) = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(t * 1000))

/** "Tue 12 Mar", "Week of 4 Mar", "March 2026", "2026". */
internal fun bucketLabel(b: StatsEngine.Bucket, unit: StatsEngine.Span): String = when (unit) {
    StatsEngine.Span.Day -> fmt("EEE d MMM", b.start)
    StatsEngine.Span.Week -> "Week of " + fmt("d MMM", b.start)
    StatsEngine.Span.Month -> fmt("MMMM yyyy", b.start)
    StatsEngine.Span.Year -> fmt("yyyy", b.start)
}

/** What the Stats pages can do, and which plays they count. */
internal class StatsPages(
    val everything: Boolean, val backLabel: String,
    val open: (String) -> Unit, val back: () -> Unit, val openLibrary: (String) -> Unit, val play: (Long) -> Unit,
)

/** The period at a glance, like a year-in-review card. */
@Composable
internal fun RecapCard(st: StatsEngine.Summary, everything: Boolean, title: String, pages: StatsPages) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.55f))))
            .padding(18.dp)
    ) {
        Text(title, color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth()) {
            RecapStat("%,d".format(st.plays), "plays", Modifier.weight(1f))
            if (!everything || st.seconds > 0) RecapStat(listened(st.seconds), if (everything) "in your library" else "listened", Modifier.weight(1f))
            if (everything) RecapStat("${(st.appPlays * 100 + st.plays / 2) / maxOf(1, st.plays)}%", "in Linked Player", Modifier.weight(1f))
            else RecapStat("%,d".format(st.artists), if (st.artists == 1) "artist" else "artists", Modifier.weight(1f))
        }
        st.topArtists.firstOrNull()?.let { a ->
            Spacer(Modifier.height(12.dp))
            RecapRow(a.songId?.toLongOrNull(), true, "Top artist", a.name, playCount(a.plays)) { pages.open("entity/Artist/${a.key}") }
        }
        st.topSongs.firstOrNull()?.let { s ->
            Spacer(Modifier.height(10.dp))
            RecapRow(s.songId?.toLongOrNull(), false, "Top song", s.name, "${s.detail} · ${playCount(s.plays)}") { pages.open("entity/Song/${s.key}") }
        }
    }
}

@Composable
private fun RecapStat(value: String, label: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(label, color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
    }
}

@Composable
private fun RecapRow(songId: Long?, round: Boolean, label: String, name: String, detail: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Artwork(songId, 54.dp, corner = if (round) 27.dp else 8.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
            Text(name, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun HabitTile(value: String, label: String, detail: String?, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, fontSize = 12.sp, color = Secondary)
        if (detail != null) Text(detail, fontSize = 11.sp, color = Secondary.copy(alpha = 0.7f), maxLines = 1, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun StatsHeader(text: String) {
    Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 6.dp))
}

/** A list of songs, artists or albums under its own heading; nothing when it's empty. */
internal fun LazyListScope.entries(title: String, entries: List<StatsEngine.Entry>, kind: StatsEngine.Kind, pages: StatsPages) {
    if (entries.isEmpty()) return
    item { StatsHeader(title) }
    itemsIndexed(entries, key = { _, e -> title + e.key }) { i, e -> EntryRow(i + 1, e, kind, pages) }
}

internal fun LazyListScope.topSections(st: StatsEngine.Summary, pages: StatsPages) {
    entries("Top Songs", st.topSongs, StatsEngine.Kind.Song, pages)
    entries("Top Artists", st.topArtists, StatsEngine.Kind.Artist, pages)
    entries("Top Albums", st.topAlbums, StatsEngine.Kind.Album, pages)
}

/** Numbers side by side. */
@Composable
internal fun HabitTiles(vararg tiles: Pair<String, String>) = Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
    tiles.forEach { (value, label) -> HabitTile(value, label, null, Modifier.weight(1f)) }
}

/** While the numbers are worked out. */
@Composable
internal fun Spinner() = CircularProgressIndicator(Modifier.padding(32.dp).size(24.dp), strokeWidth = 2.dp)

@Composable
private fun EntryRow(rank: Int, e: StatsEngine.Entry, kind: StatsEngine.Kind, pages: StatsPages) {
    Row(
        Modifier.fillMaxWidth().clickable { pages.open("entity/${kind.name}/${e.key}") }.padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("$rank", fontSize = 15.sp, color = Secondary, modifier = Modifier.width(26.dp))
        Artwork(e.songId?.toLongOrNull(), 48.dp, corner = if (kind == StatsEngine.Kind.Artist) 24.dp else 6.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(e.detail.ifBlank { null }, playCount(e.plays), if (pages.everything && e.appPlays > 0) "${e.appPlays} in Linked Player" else null).joinToString(" · "),
                fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
    }
}

@Composable
internal fun PlayRow(p: StatsPlay, showSource: Boolean, showTime: Boolean, pages: StatsPages) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = p.songId != null) { p.songId?.toLongOrNull()?.let(pages.play) }.padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(p.songId?.toLongOrNull(), 44.dp, corner = 6.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (showTime) "${p.artist} · ${playedAgo(p.time * 1000)}" else p.artist, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (showSource) Text(if (p.fromApp) "Linked" else "Elsewhere", fontSize = 12.sp, color = if (p.fromApp) MaterialTheme.colorScheme.primary else Secondary)
    }
}
