package com.linkedplayer.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.shared.StatsEngine
import com.linkedplayer.shared.StatsPlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Listening Stats, the same as the phones' Stats tab: this app's plays on every device (server
 * sync) or Everything (joined with the Last.fm history, shared through the server). A scrobble came
 * from Linked Player when one of its plays started within 5 seconds of it.
 */
private enum class Period(val label: String) { Month("Month"), Year("Year"), All("All Time") }
private enum class Source(val label: String) { App("Linked Player"), Everything("Everything") }

private class StatsData(val plays: List<StatsPlay>, val streaks: StatsEngine.Streaks, val yearAgo: List<StatsPlay>)

private object StatsState {
    var source by mutableStateOf(Source.App)
    var period by mutableStateOf(Period.Month)
}

private fun startOf(p: Period): Long {
    if (p == Period.All) return 0L
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
    c.set(Calendar.DAY_OF_MONTH, 1)
    if (p == Period.Year) c.set(Calendar.MONTH, Calendar.JANUARY)
    return c.timeInMillis / 1000
}

private fun fmt(pattern: String, t: Long) = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(t * 1000))

private fun bucketLabel(b: StatsEngine.Bucket, unit: StatsEngine.Span) = when (unit) {
    StatsEngine.Span.Day -> fmt("EEE d MMM", b.start)
    StatsEngine.Span.Week -> "Week of " + fmt("d MMM", b.start)
    StatsEngine.Span.Month -> fmt("MMMM yyyy", b.start)
    StatsEngine.Span.Year -> fmt("yyyy", b.start)
}

private fun listened(seconds: Long): String {
    val m = seconds / 60; val h = m / 60
    return when { m < 60 -> "$m min"; h < 100 -> "$h h ${m % 60} m"; else -> "%,d h".format(h) }
}

/** The plays counted, sorted by time: this app's, or the Last.fm history joined with them. */
private suspend fun join(everything: Boolean): StatsData {
    val appPlays = App.state.plays.sortedBy { it.start }
    val songsById = appPlays.mapNotNull { p -> App.song(p.song)?.let { p.song to it } }.toMap()
    val byKey = if (everything) App.songs.associateBy { matchKey(it.artist) + "|" + matchKey(it.title) } else emptyMap()
    val history = if (everything) withContext(Dispatchers.IO) { LastFm.readHistory() } else emptyList()
    return withContext(Dispatchers.Default) {
        val keys = HashMap<String, String>()
        fun key(s: String) = keys.getOrPut(s) { matchKey(s) }
        fun play(t: Long, artist: String, title: String, album: String, songId: String?, fromApp: Boolean, length: Long): StatsPlay {
            val a = key(artist)
            return StatsPlay(t, artist, title, album, songId, fromApp, a, a + "|" + key(title), if (album.isBlank()) "" else a + "|" + key(album), length)
        }
        fun appPlay(p: PlayRecord): StatsPlay? {
            val s = songsById[p.song] ?: return null
            return play(p.start, s.artist, s.title, s.album, s.id, true, if (p.length > 0) p.length else s.duration.toLong())
        }
        val out = ArrayList<StatsPlay>()
        if (!everything) out += appPlays.mapNotNull(::appPlay)
        else {
            val starts = appPlays.map { it.start }.toLongArray()
            val used = BooleanArray(starts.size)
            fun claim(t: Long): Boolean {
                var i = java.util.Arrays.binarySearch(starts, t - 5).let { if (it < 0) -it - 1 else it }
                while (i > 0 && starts[i - 1] >= t - 5) i--
                while (i < starts.size && starts[i] <= t + 5) { if (!used[i]) { used[i] = true; return true }; i++ }
                return false
            }
            for (h in history) {
                val s = byKey[key(h.artist) + "|" + key(h.title)]
                out += play(h.time, h.artist, h.title, h.album, s?.id, claim(h.time), s?.duration?.toLong() ?: 0L)
            }
            appPlays.forEachIndexed { i, p -> if (!used[i]) appPlay(p)?.let { out += it } }
            out.sortBy { it.time }
        }
        StatsData(out, StatsEngine.streaks(out), StatsEngine.yearAgo(out))
    }
}

@Composable
private fun rememberStatsData(): StatsData? {
    val everything = StatsState.source == Source.Everything
    val data by produceState<StatsData?>(null, everything, App.state.plays.size, App.songs.size, LastFm.historyVersion) {
        value = join(everything)
    }
    return data
}

@Composable
fun StatsPage() {
    if (!LastFm.signedIn) StatsState.source = Source.App
    val data = rememberStatsData()
    var selected by remember { mutableStateOf<Int?>(null) }
    var heatCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val period = StatsState.period
    val everything = StatsState.source == Source.Everything
    val st by produceState<StatsEngine.Summary?>(null, data, period) {
        value = null; selected = null
        val d = data ?: return@produceState
        value = withContext(Dispatchers.Default) { StatsEngine.summary(d.plays, startOf(period)) }
    }
    LaunchedEffect(everything) {
        if (everything && LastFm.historyCount > 0 && System.currentTimeMillis() - LastFm.historyUpdated > 3_600_000) LastFm.updateHistory()
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            PageHeader("Listening Stats") {
                if (LastFm.signedIn) Segmented(Source.entries, StatsState.source, { it.label }) { StatsState.source = it }
                Spacer(Modifier.width(12.dp))
                Segmented(Period.entries, period, { it.label }) { StatsState.period = it }
            }
        }
        val s = st
        when {
            data == null || s == null -> item { CircularProgressIndicator(Modifier.padding(32.dp).size(24.dp), strokeWidth = 2.dp) }
            s.plays == 0 -> item { Text(if (everything) "No plays in this period." else "No plays counted yet. A song counts once you've played half of it (or 4 minutes).", color = Secondary, modifier = Modifier.padding(20.dp)) }
            else -> {
                item {
                    val now = System.currentTimeMillis() / 1000
                    RecapCard(s, everything, when (period) { Period.Month -> fmt("MMMM yyyy", now); Period.Year -> fmt("yyyy", now); Period.All -> "All Time" })
                }
                item { SectionTitle("Plays") }
                item {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        PlaysChart(s.buckets, selected) { selected = it }
                        val b = selected?.let { s.buckets.getOrNull(it) }
                        if (b != null) {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { Nav.open(Route.StatsDetail("period/${b.start}/${b.end}/${bucketLabel(b, s.unit)}")) }.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) { Text(bucketLabel(b, s.unit), fontWeight = FontWeight.SemiBold); Text(playCount(b.plays), color = Secondary, fontSize = 13.sp) }
                                Text("See top", color = MaterialTheme.colorScheme.primary)
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.primary)
                            }
                        } else Text("Drag across the chart to see each bar; click one to see its top songs.", fontSize = 13.sp, color = Secondary)
                    }
                }
                topSections(s, everything)
                item { SectionTitle("Listening Habits") }
                item {
                    Column(Modifier.padding(horizontal = 20.dp).widthIn(max = 900.dp)) {
                        HeatMap(s.heat, heatCell) { heatCell = it }
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth()) {
                            Habit(s.busiestDay?.let { fmt("d MMM yyyy", it) } ?: "–", "busiest day", if (s.busiestDayPlays > 0) playCount(s.busiestDayPlays) else null, Modifier.weight(1f))
                            Habit(data.streaks.current.toString(), "day streak now", null, Modifier.weight(1f))
                            Habit(data.streaks.longest.toString(), "longest streak", data.streaks.longestEnd?.let { "ended " + fmt("d MMM yyyy", it) }, Modifier.weight(1f))
                        }
                    }
                }
                if (s.discoveries.isNotEmpty()) {
                    item { SectionTitle("New to You") }
                    itemsIndexed(s.discoveries, key = { _, e -> "d" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Artist, everything) }
                }
                if (data.yearAgo.isNotEmpty()) {
                    item { SectionTitle("One Year Ago Today") }
                    itemsIndexed(data.yearAgo.take(15), key = { i, _ -> "y$i" }) { _, p -> PlayRow(p, everything, false) }
                }
                if (everything) {
                    item { SectionTitle("Recent Plays") }
                    itemsIndexed(s.recent.take(25), key = { i, _ -> "r$i" }) { _, p -> PlayRow(p, true, true) }
                }
            }
        }
        item { LastFmImport() }
    }
}

@Composable
private fun <T> Segmented(options: List<T>, current: T, label: (T) -> String, onPick: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow {
        options.forEachIndexed { i, o ->
            SegmentedButton(selected = o == current, onClick = { onPick(o) }, shape = SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label(o), fontSize = 13.sp) }
        }
    }
}

/** Bring in or update the Last.fm history; greyed out until signed in (Settings → Last.fm). */
@Composable
private fun LastFmImport() {
    Column(Modifier.padding(20.dp)) {
        SectionTitle("Last.fm")
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.widthIn(max = 700.dp)) {
            Row(Modifier.fillMaxWidth().clickable(enabled = LastFm.signedIn && !LastFm.historyBusy) { LastFm.updateHistory(); StatsState.source = Source.Everything }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (LastFm.historyCount == 0) "Import your Last.fm history" else "Update from Last.fm", color = if (LastFm.signedIn) MaterialTheme.colorScheme.primary else Secondary.copy(alpha = 0.6f), fontSize = 16.sp)
                    Text(
                        when {
                            !LastFm.signedIn -> "Sign in to Last.fm in Settings to bring in your listening from other apps and devices."
                            LastFm.historyBusy -> LastFm.historyStatus ?: "Importing…"
                            LastFm.historyStatus != null -> LastFm.historyStatus!!
                            LastFm.historyCount == 0 -> "Brings in every scrobble, from any app, so you can see all your listening and which plays came from Linked Player. Taken from your server if another device already imported it."
                            else -> "%,d scrobbles · updated %s · checks daily".format(LastFm.historyCount, agoText(LastFm.historyUpdated))
                        },
                        fontSize = 13.sp, color = Secondary
                    )
                }
                if (LastFm.historyBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun RecapCard(st: StatsEngine.Summary, everything: Boolean, title: String) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        Modifier.padding(horizontal = 20.dp, vertical = 8.dp).widthIn(max = 900.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.55f)))).padding(20.dp)
    ) {
        Text(title, color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth()) {
            RecapStat("%,d".format(st.plays), "plays", Modifier.weight(1f))
            if (!everything || st.seconds > 0) RecapStat(listened(st.seconds), if (everything) "in your library" else "listened", Modifier.weight(1f))
            if (everything) RecapStat("${(st.appPlays * 100 + st.plays / 2) / maxOf(1, st.plays)}%", "in Linked Player", Modifier.weight(1f))
            else RecapStat("%,d".format(st.artists), if (st.artists == 1) "artist" else "artists", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            st.topArtists.firstOrNull()?.let { a -> RecapRow(a.songId, true, "Top artist", a.name, playCount(a.plays), Modifier.weight(1f)) { Nav.open(Route.StatsDetail("entity/Artist/${a.key}")) } }
            st.topSongs.firstOrNull()?.let { s -> RecapRow(s.songId, false, "Top song", s.name, "${s.detail} · ${playCount(s.plays)}", Modifier.weight(1f)) { Nav.open(Route.StatsDetail("entity/Song/${s.key}")) } }
        }
    }
}

@Composable
private fun RecapStat(value: String, label: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(label, color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
    }
}

@Composable
private fun RecapRow(songId: String?, round: Boolean, label: String, name: String, detail: String, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Artwork(songId?.let { App.song(it) }, 56.dp, if (round) 28.dp else 8.dp, pixels = 150)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(label, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
            Text(name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Plays per bar. Drag across to pick one; click to pick it too. */
@Composable
private fun PlaysChart(buckets: List<StatsEngine.Bucket>, selected: Int?, onSelect: (Int?) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val max = maxOf(1, buckets.maxOfOrNull { it.plays } ?: 1)
    val n = maxOf(1, buckets.size)
    Column(Modifier.widthIn(max = 900.dp)) {
        Text(selected?.let { buckets.getOrNull(it) }?.let { "${it.plays} plays" } ?: " ", fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Canvas(
            Modifier.fillMaxWidth().height(180.dp)
                .pointerInput(buckets) { detectTapGestures { onSelect((it.x / size.width * n).toInt().coerceIn(0, n - 1)) } }
                .pointerInput(buckets) {
                    detectDragGestures(onDragStart = { onSelect((it.x / size.width * n).toInt().coerceIn(0, n - 1)) }) { c, _ ->
                        onSelect((c.position.x / size.width * n).toInt().coerceIn(0, n - 1))
                    }
                }
        ) {
            val slot = size.width / n
            val gap = if (slot > 6f) slot * 0.18f else 0.5f
            buckets.forEachIndexed { i, b ->
                val h = size.height * b.plays / max
                drawRoundRect(
                    if (selected == null || selected == i) accent else accent.copy(alpha = 0.3f),
                    Offset(i * slot + gap / 2, size.height - h), Size(maxOf(1f, slot - gap), h), CornerRadius(minOf(4f, slot / 4))
                )
            }
            drawLine(Color.Gray.copy(alpha = 0.3f), Offset(0f, size.height), Offset(size.width, size.height), 1f)
        }
        Text("most in one bar: ${playCount(max)}", fontSize = 11.sp, color = Secondary, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
    }
}

/** Weekday × hour squares, stronger for more plays. Click one for its count. */
@Composable
private fun HeatMap(heat: Array<IntArray>, selected: Pair<Int, Int>?, onSelect: (Pair<Int, Int>) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val days = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val most = maxOf(1, heat.maxOf { r -> r.maxOrNull() ?: 0 })
    val faint = Secondary.copy(alpha = 0.12f)
    val ring = MaterialTheme.colorScheme.onBackground
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (d in 0 until 7) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(days[d], fontSize = 11.sp, color = Secondary, modifier = Modifier.width(32.dp))
                for (h in 0 until 24) {
                    val v = heat[d][h]
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(3.dp))
                            .background(if (v == 0) faint else accent.copy(alpha = 0.18f + 0.82f * v / most))
                            .then(if (selected == d to h) Modifier.border(1.5.dp, ring, RoundedCornerShape(3.dp)) else Modifier)
                            .clickable { onSelect(d to h) }
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 35.dp)) { listOf("12 AM", "6 AM", "12 PM", "6 PM").forEach { Text(it, fontSize = 11.sp, color = Secondary, modifier = Modifier.weight(1f)) } }
        Text(selected?.let { (d, h) -> "${days[d]}s, ${hour(h)}–${hour((h + 1) % 24)}: ${playCount(heat[d][h])}" } ?: " ", fontSize = 13.sp, color = Secondary)
    }
}

private fun hour(h: Int) = when { h == 0 -> "12 AM"; h < 12 -> "$h AM"; h == 12 -> "12 PM"; else -> "${h - 12} PM" }

@Composable
private fun Habit(value: String, label: String, detail: String?, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        Text(label, fontSize = 12.sp, color = Secondary)
        if (detail != null) Text(detail, fontSize = 11.sp, color = Secondary.copy(alpha = 0.7f), maxLines = 1, textAlign = TextAlign.Center)
    }
}

private fun LazyListScope.topSections(st: StatsEngine.Summary, everything: Boolean) {
    if (st.topSongs.isNotEmpty()) { item { SectionTitle("Top Songs") }; itemsIndexed(st.topSongs, key = { _, e -> "s" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Song, everything) } }
    if (st.topArtists.isNotEmpty()) { item { SectionTitle("Top Artists") }; itemsIndexed(st.topArtists, key = { _, e -> "a" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Artist, everything) } }
    if (st.topAlbums.isNotEmpty()) { item { SectionTitle("Top Albums") }; itemsIndexed(st.topAlbums, key = { _, e -> "l" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Album, everything) } }
}

@Composable
private fun EntryRow(rank: Int, e: StatsEngine.Entry, kind: StatsEngine.Kind, everything: Boolean) {
    Row(Modifier.fillMaxWidth().clickable { Nav.open(Route.StatsDetail("entity/${kind.name}/${e.key}")) }.padding(horizontal = 20.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$rank", color = Secondary, modifier = Modifier.width(28.dp))
        Artwork(e.songId?.let { App.song(it) }, 44.dp, if (kind == StatsEngine.Kind.Artist) 22.dp else 5.dp, pixels = 120)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(e.detail.ifBlank { null }, playCount(e.plays), if (everything && e.appPlays > 0) "${e.appPlays} in Linked Player" else null).joinToString(" · "),
                fontSize = 12.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Secondary)
    }
}

@Composable
private fun PlayRow(p: StatsPlay, showSource: Boolean, showTime: Boolean) {
    val song = p.songId?.let { App.song(it) }
    Row(Modifier.fillMaxWidth().clickable(enabled = song != null) { song?.let { Player.play(listOf(it)) } }.padding(horizontal = 20.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(song, 40.dp, 5.dp, pixels = 120)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (showTime) "${p.artist} · ${agoText(p.time * 1000)}" else p.artist, fontSize = 12.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (showSource) Text(if (p.fromApp) "Linked" else "Elsewhere", fontSize = 12.sp, color = if (p.fromApp) MaterialTheme.colorScheme.primary else Secondary)
    }
}

/** A bar's period, or a song / artist / album's own page. */
@Composable
fun StatsDetailPage(route: String) {
    val data = rememberStatsData()
    val everything = StatsState.source == Source.Everything
    if (route.startsWith("period/")) {
        val (from, to, label) = route.removePrefix("period/").split("/", limit = 3)
        val st by produceState<StatsEngine.Summary?>(null, data) {
            val d = data ?: return@produceState
            value = withContext(Dispatchers.Default) { StatsEngine.summary(d.plays, from.toLong(), to.toLong(), StatsEngine.Span.Day, topCount = 25) }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            item { PageHeader(label) }
            val s = st
            if (s == null) item { CircularProgressIndicator(Modifier.padding(32.dp).size(24.dp), strokeWidth = 2.dp) }
            else {
                item {
                    Row(Modifier.padding(horizontal = 20.dp).widthIn(max = 700.dp)) {
                        Habit("%,d".format(s.plays), "plays", null, Modifier.weight(1f))
                        Habit("%,d".format(s.artists), "artists", null, Modifier.weight(1f))
                        Habit("%,d".format(s.songs), "songs", null, Modifier.weight(1f))
                    }
                }
                topSections(s, everything)
            }
        }
        return
    }
    val (kindName, key) = route.removePrefix("entity/").split("/", limit = 2)
    val kind = StatsEngine.Kind.valueOf(kindName)
    var selected by remember { mutableStateOf<Int?>(null) }
    val d by produceState<StatsEngine.Detail?>(null, data) {
        val all = data ?: return@produceState
        value = withContext(Dispatchers.Default) { StatsEngine.detail(all.plays, kind, key) }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        val x = d
        item { PageHeader(x?.name ?: "") }
        if (x == null) { item { CircularProgressIndicator(Modifier.padding(32.dp).size(24.dp), strokeWidth = 2.dp) }; return@LazyColumn }
        item {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                val song = x.songId?.let { App.song(it) }
                Artwork(song, 140.dp, if (kind == StatsEngine.Kind.Artist) 70.dp else 10.dp, pixels = 400)
                Spacer(Modifier.width(20.dp))
                Column {
                    if (x.detail.isNotBlank()) Text(x.detail, fontSize = 18.sp, color = Secondary)
                    Row(Modifier.widthIn(max = 500.dp).padding(vertical = 8.dp)) {
                        Habit("%,d".format(x.plays), "plays", null, Modifier.weight(1f))
                        Habit(x.first?.let { StatsEngine.shortDate(it) } ?: "–", "first played", null, Modifier.weight(1f))
                        Habit(x.last?.let { agoText(it * 1000) } ?: "–", "last played", null, Modifier.weight(1f))
                    }
                    if (song != null) FilledTonalButton(onClick = {
                        when (kind) {
                            StatsEngine.Kind.Song -> Player.play(listOf(song))
                            StatsEngine.Kind.Artist -> Nav.open(Route.ArtistPage(song.libraryArtist))
                            StatsEngine.Kind.Album -> Nav.open(Route.AlbumPage(song.albumId))
                        }
                    }) { Text(if (kind == StatsEngine.Kind.Song) "Play" else "Open in Library") }
                }
            }
        }
        if (everything) item { LinkedShare(x.appPlays, x.plays) }
        item { SectionTitle("Plays Over Time") }
        item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                PlaysChart(x.buckets, selected) { selected = it }
                selected?.let { x.buckets.getOrNull(it) }?.let { b -> Text("${bucketLabel(b, x.unit)}: ${playCount(b.plays)}", color = Secondary) }
            }
        }
        if (x.topSongs.isNotEmpty()) { item { SectionTitle("Top Songs") }; itemsIndexed(x.topSongs, key = { _, e -> "s" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Song, everything) } }
        if (x.topAlbums.isNotEmpty()) { item { SectionTitle("Top Albums") }; itemsIndexed(x.topAlbums, key = { _, e -> "l" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Album, everything) } }
    }
}

/** How many plays were in Linked Player vs elsewhere, as a ring. */
@Composable
private fun LinkedShare(app: Int, total: Int) {
    val accent = MaterialTheme.colorScheme.primary
    Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(64.dp)) {
            val stroke = Stroke(width = size.minDimension * 0.18f)
            val inset = stroke.width / 2
            val arc = Size(size.width - stroke.width, size.height - stroke.width)
            drawArc(Color.Gray.copy(alpha = 0.3f), -90f, 360f, false, Offset(inset, inset), arc, style = stroke)
            drawArc(accent, -90f, if (total == 0) 0f else 360f * app / total, false, Offset(inset, inset), arc, style = stroke)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text("%,d in Linked Player".format(app), color = accent)
            Text("%,d elsewhere".format(total - app), color = Secondary)
        }
    }
}
