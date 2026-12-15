package com.linkedplayer.app

import com.linkedplayer.shared.StatsEngine
import com.linkedplayer.shared.StatsPlay

import com.linkedplayer.shared.playCount
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private enum class StatsPeriod(val label: String) { Month("Month"), Year("Year"), All("All Time") }

/** Which plays the tab counts: this app's (all devices), or everything on Last.fm plus this app's. */
private enum class StatsSource(val label: String) { App("Linked Player"), Everything("Everything") }

private fun listened(seconds: Long): String {
    val minutes = seconds / 60
    val hours = minutes / 60
    return when {
        minutes < 60 -> "$minutes min"
        hours < 100 -> "$hours h ${minutes % 60} m"
        else -> "%,d h".format(hours)
    }
}

/** Start of the period, in epoch seconds. */
private fun startOf(period: StatsPeriod): Long {
    if (period == StatsPeriod.All) return 0L
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
    c.set(Calendar.DAY_OF_MONTH, 1)
    if (period == StatsPeriod.Year) c.set(Calendar.MONTH, Calendar.JANUARY)
    return c.timeInMillis / 1000
}

private fun fmt(pattern: String, t: Long) = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(t * 1000))

/** "Tue 12 Mar", "Week of 4 Mar", "March 2026", "2026". */
private fun bucketLabel(b: StatsEngine.Bucket, unit: StatsEngine.Span): String = when (unit) {
    StatsEngine.Span.Day -> fmt("EEE d MMM", b.start)
    StatsEngine.Span.Week -> "Week of " + fmt("d MMM", b.start)
    StatsEngine.Span.Month -> fmt("MMMM yyyy", b.start)
    StatsEngine.Span.Year -> fmt("yyyy", b.start)
}

/** The plays the Stats pages count, shared by its pages. */
private class StatsPlays(val plays: List<StatsPlay>, val streaks: StatsEngine.Streaks, val yearAgo: List<StatsPlay>)

/**
 * The Stats tab (Listening Stats): this month / this year / all time, from this app's plays on
 * every device or (Everything) joined with the whole Last.fm history. A recap card, a plays chart
 * you can drag across and tap, top songs/artists/albums (each with its own page), listening habits
 * (a weekday × hour map and streaks), artists new to you, and one year ago today.
 * Everything is worked out in the background: a long Last.fm history is hundreds of thousands of plays.
 */
@Composable
internal fun StatsScreen(vm: AppViewModel, controller: MediaController?, reselect: Int, openLibrary: (String) -> Unit) {
    val ctx = LocalContext.current
    var stack by rememberSaveable { mutableStateOf(listOf<String>()) }
    // Each page's state (scroll position, search text…) is kept while deeper pages are open, so Back
    // returns to where you were; a page you leave by going back forgets it.
    val pageStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    fun goBack() { pageStates.removeState(pageKey(stack)); stack = stack.dropLast(1) }
    OnTabReselect(reselect) { stack.indices.forEach { pageStates.removeState(pageKey(stack.take(it + 1))) }; stack = emptyList() }
    BackHandler(enabled = stack.isNotEmpty()) { goBack() }

    val signedIn = vm.lastFm.user != null
    var source by rememberSaveable { mutableStateOf(StatsSource.App) }
    if (!signedIn) source = StatsSource.App
    val everything = source == StatsSource.Everything

    val log by produceState<List<PlayLog.Entry>?>(null, vm.playStats) { value = withContext(Dispatchers.IO) { PlayLog.read(ctx) } }
    val scrobbles by produceState<List<ScrobbleHistory.Scrobble>?>(null, everything, vm.lastFm.historyVersion) {
        value = if (everything) withContext(Dispatchers.IO) { ScrobbleHistory.read(ctx) } else emptyList()
    }
    val data by produceState<StatsPlays?>(null, scrobbles, log, vm.songs, everything) {
        value = null
        val history = scrobbles ?: return@produceState
        val appPlays = log ?: return@produceState
        val songs = vm.songs
        value = withContext(Dispatchers.Default) {
            val matcher = LovedMatcher(songs)
            val lookup = songs.associateBy { it.id }
            val plays = CombinedStats.join(if (everything) history else emptyList(), appPlays, { lookup[it] ?: lookup[Dedup.canonical(it)] }, matcher::find)
            StatsPlays(plays, StatsEngine.streaks(plays), StatsEngine.yearAgo(plays))
        }
    }
    LaunchedEffect(signedIn) {
        // Signed in but no Last.fm history on this phone yet: bring it in by itself (once per run;
        // from the server when another device already imported it), so Everything has something.
        if (signedIn) vm.lastFm.importIfMissing()
    }
    LaunchedEffect(source) {
        // Keep the history fresh: new scrobbles come in when this view opens (at most once an hour).
        if (everything && vm.lastFm.historyCount > 0 && System.currentTimeMillis() - vm.lastFm.historyUpdated > 60 * 60_000L) vm.lastFm.updateHistory()
    }

    val pages = StatsPages(
        open = { stack = stack + it },
        back = { goBack() },
        openLibrary = openLibrary,
        play = { id -> vm.songById(id)?.let { controller?.playList(listOf(it), 0) } ?: vm.showSnack("That song isn't in your library") },
    )
    AnimatedContent(
        targetState = stack,
        transitionSpec = {
            if (targetState.size >= initialState.size) {
                (slideInHorizontally(tween(320)) { it } + fadeIn(tween(320))) togetherWith (slideOutHorizontally(tween(320)) { -it / 4 } + fadeOut(tween(200)))
            } else {
                (slideInHorizontally(tween(320)) { -it / 4 } + fadeIn(tween(320))) togetherWith (slideOutHorizontally(tween(320)) { it } + fadeOut(tween(200)))
            }
        },
        label = "statsPages"
    ) { s ->
        pageStates.SaveableStateProvider(pageKey(s)) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val route = s.lastOrNull()
            val backLabel = if (s.size >= 2) "Back" else "Stats"
            when {
                route == null -> StatsHome(vm, data, source, signedIn, { source = it }, pages)
                route.startsWith("period/") -> {
                    val (from, to, label) = route.removePrefix("period/").split("/", limit = 3)
                    PeriodPage(data, from.toLong(), to.toLong(), label, everything, backLabel, pages)
                }
                route.startsWith("entity/") -> {
                    val (kind, key) = route.removePrefix("entity/").split("/", limit = 2)
                    EntityPage(vm, data, StatsEngine.Kind.valueOf(kind), key, everything, backLabel, pages)
                }
            }
        }
        }
    }
}

private class StatsPages(val open: (String) -> Unit, val back: () -> Unit, val openLibrary: (String) -> Unit, val play: (Long) -> Unit)

@Composable
private fun StatsHome(
    vm: AppViewModel, data: StatsPlays?, source: StatsSource, signedIn: Boolean,
    setSource: (StatsSource) -> Unit, pages: StatsPages,
) {
    var period by rememberSaveable { mutableStateOf(StatsPeriod.Month) }
    var selected by remember { mutableStateOf<Int?>(null) }
    var heatCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val summary by produceState<StatsEngine.Summary?>(null, data, period) {
        value = null
        selected = null
        val d = data ?: return@produceState
        value = withContext(Dispatchers.Default) { StatsEngine.summary(d.plays, startOf(period)) }
    }
    val everything = source == StatsSource.Everything
    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState()) {
        item { LargeTitle("Listening Stats") }
        if (signedIn) item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                StatsSource.entries.forEachIndexed { i, p ->
                    SegmentedButton(selected = source == p, onClick = { setSource(p) }, shape = SegmentedButtonDefaults.itemShape(i, StatsSource.entries.size)) {
                        Text(p.label, fontSize = 13.sp)
                    }
                }
            }
        }
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                StatsPeriod.entries.forEachIndexed { i, p ->
                    SegmentedButton(selected = period == p, onClick = { period = p }, shape = SegmentedButtonDefaults.itemShape(i, StatsPeriod.entries.size)) {
                        Text(p.label, fontSize = 13.sp)
                    }
                }
            }
        }
        val st = summary
        val lf = vm.lastFm
        when {
            // Everything without the Last.fm history would only repeat Linked Player's numbers.
            everything && lf.historyCount == 0 -> item {
                Text(
                    if (lf.historyBusy) "Bringing in your Last.fm history… ${lf.historyStatus.orEmpty()}"
                    else "Your Last.fm history isn't on this phone yet. Import it below to see all your listening here.",
                    color = Secondary, fontSize = 15.sp, modifier = Modifier.padding(20.dp)
                )
            }
            data == null || st == null -> item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) } }
            st.plays == 0 -> item {
                Text(
                    if (everything) "No plays in this period." else "No plays counted yet. A song counts once you've played half of it (or 4 minutes), on the phone or the watch.",
                    color = Secondary, fontSize = 15.sp, modifier = Modifier.padding(20.dp)
                )
            }
            else -> {
                item {
                    val now = System.currentTimeMillis() / 1000
                    RecapCard(
                        st, everything,
                        when (period) { StatsPeriod.Month -> fmt("MMMM yyyy", now); StatsPeriod.Year -> fmt("yyyy", now); StatsPeriod.All -> "All Time" },
                        pages,
                    )
                }
                item { StatsHeader("Plays") }
                item {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        PlaysChart(st.buckets, selected) { selected = it }
                        val b = selected?.let { st.buckets.getOrNull(it) }
                        if (b != null) {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { pages.open("period/${b.start}/${b.end}/${bucketLabel(b, st.unit)}") }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(bucketLabel(b, st.unit), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                    Text(playCount(b.plays), fontSize = 13.sp, color = Secondary)
                                }
                                Text("See top", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            }
                        } else {
                            Text("Drag across the chart to see each bar; tap one to see its top songs.", fontSize = 13.sp, color = Secondary)
                        }
                    }
                }
                topSections(st, everything, pages)
                item { StatsHeader("Listening Habits") }
                item {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        HeatMap(st.heat, heatCell) { heatCell = it }
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth()) {
                            HabitTile(st.busiestDay?.let { fmt("d MMM yyyy", it) } ?: "–", "busiest day", if (st.busiestDayPlays > 0) playCount(st.busiestDayPlays) else null, Modifier.weight(1f))
                            HabitTile(data.streaks.current.toString(), "day streak now", null, Modifier.weight(1f))
                            HabitTile(data.streaks.longest.toString(), "longest streak", data.streaks.longestEnd?.let { "ended " + fmt("d MMM yyyy", it) }, Modifier.weight(1f))
                        }
                        Text("When you listen, by weekday and hour. Streaks are days in a row with at least one play.", fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 8.dp))
                    }
                }
                if (st.discoveries.isNotEmpty()) {
                    item { StatsHeader("New to You") }
                    itemsIndexed(st.discoveries, key = { _, e -> "d" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Artist, everything, pages) }
                }
                if (data.yearAgo.isNotEmpty()) {
                    item { StatsHeader("One Year Ago Today") }
                    itemsIndexed(data.yearAgo.take(15), key = { i, _ -> "y$i" }) { _, p -> PlayRow(p, everything, false, pages) }
                }
                if (everything) {
                    item { StatsHeader("Recent Plays") }
                    itemsIndexed(st.recent.take(25), key = { i, _ -> "r$i" }) { _, p -> PlayRow(p, true, true, pages) }
                }
            }
        }
        item { LastFmImportCard(vm, signedIn) { setSource(StatsSource.Everything) } }
        item {
            Text(
                if (everything) "Everything counts your Last.fm scrobbles from any app or device, plus plays in Linked Player that weren't scrobbled. \"Linked\" plays were played in this app, on any of your devices."
                else "Plays on all your devices count here (with server sync on).",
                fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp)
            )
        }
    }
}

/** Bring in or update the Last.fm history; greyed out until signed in (Settings → Last.fm). */
@Composable
private fun LastFmImportCard(vm: AppViewModel, signedIn: Boolean, imported: () -> Unit) {
    val lf = vm.lastFm
    Column {
    StatsHeader("Last.fm")
    SettingsCard {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = signedIn && !lf.historyBusy) { lf.updateHistory(); imported() }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (lf.historyCount == 0) "Import your Last.fm history" else "Update from Last.fm",
                    fontSize = 17.sp, color = if (signedIn) MaterialTheme.colorScheme.primary else Secondary.copy(alpha = 0.6f)
                )
                Text(
                    when {
                        !signedIn -> "Sign in to Last.fm in Settings to bring in your listening from other apps and devices."
                        lf.historyBusy -> lf.historyStatus ?: "Importing…"
                        lf.historyStatus != null -> lf.historyStatus!!
                        lf.historyCount == 0 -> "Brings in every scrobble, from any app, so you can see all your listening and which plays came from Linked Player. A long history takes a few minutes (once for all your devices)."
                        else -> "%,d scrobbles · updated %s · checks daily".format(lf.historyCount, playedAgo(lf.historyUpdated))
                    },
                    fontSize = 13.sp, color = Secondary
                )
            }
            if (lf.historyBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
    }
    }
}

/** The period at a glance, like a year-in-review card. */
@Composable
private fun RecapCard(st: StatsEngine.Summary, everything: Boolean, title: String, pages: StatsPages) {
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

/** Plays per bar. Drag across to pick one (it lights up, with a tick); tap to pick it too. */
@Composable
private fun PlaysChart(buckets: List<StatsEngine.Bucket>, selected: Int?, onSelect: (Int?) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val haptics = LocalHapticFeedback.current
    val max = maxOf(1, buckets.maxOfOrNull { it.plays } ?: 1)
    val n = maxOf(1, buckets.size)
    Column {
        Box(Modifier.fillMaxWidth().height(24.dp)) {
            selected?.let { buckets.getOrNull(it) }?.let { b ->
                Text("${b.plays} plays", fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.CenterStart))
            }
        }
        Canvas(
            Modifier.fillMaxWidth().height(170.dp)
                .pointerInput(buckets) {
                    fun pick(x: Float) {
                        val i = (x / size.width * n).toInt().coerceIn(0, n - 1)
                        if (i != selected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(i)
                    }
                    detectTapGestures { pick(it.x) }
                }
                .pointerInput(buckets) {
                    detectDragGestures(onDragStart = { onSelect((it.x / size.width * n).toInt().coerceIn(0, n - 1)) }) { change, _ ->
                        val i = (change.position.x / size.width * n).toInt().coerceIn(0, n - 1)
                        onSelect(i)
                    }
                }
        ) {
            val slot = size.width / n
            val gap = if (slot > 6f) slot * 0.18f else 0.5f
            buckets.forEachIndexed { i, b ->
                val h = size.height * b.plays / max
                val on = selected == null || selected == i
                drawRoundRect(
                    color = if (on) accent else accent.copy(alpha = 0.3f),
                    topLeft = Offset(i * slot + gap / 2, size.height - h),
                    size = Size(maxOf(1f, slot - gap), h),
                    cornerRadius = CornerRadius(minOf(4f, slot / 4))
                )
            }
            drawLine(Color.Gray.copy(alpha = 0.3f), Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f)
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp)) {
            Text("max ${playCount(max)}", fontSize = 11.sp, color = Secondary)
        }
    }
}

/** Weekday × hour squares, stronger for more plays. Tap one for its count. */
@Composable
private fun HeatMap(heat: Array<IntArray>, selected: Pair<Int, Int>?, onSelect: (Pair<Int, Int>) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val days = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val most = maxOf(1, heat.maxOf { row -> row.maxOrNull() ?: 0 })
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (d in 0 until 7) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(days[d], fontSize = 10.sp, color = Secondary, modifier = Modifier.width(28.dp))
                for (h in 0 until 24) {
                    val v = heat[d][h]
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(2.dp))
                            .background(if (v == 0) Secondary.copy(alpha = 0.12f) else accent.copy(alpha = 0.18f + 0.82f * v / most))
                            .then(if (selected == d to h) Modifier.border(1.5.dp, MaterialTheme.colorScheme.onBackground, RoundedCornerShape(2.dp)) else Modifier)
                            .clickable { onSelect(d to h) }
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 30.dp)) {
            listOf(0, 6, 12, 18).forEach { h ->
                Text(hourText(h), fontSize = 10.sp, color = Secondary, modifier = Modifier.weight(1f))
            }
        }
        Text(
            selected?.let { (d, h) -> "${days[d]}s, ${hourText(h)}–${hourText((h + 1) % 24)}: ${playCount(heat[d][h])}" } ?: " ",
            fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp)
        )
    }
}

private fun hourText(h: Int): String {
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, h); c.set(Calendar.MINUTE, 0)
    return java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(c.time).replace(":00", "")
}

@Composable
private fun HabitTile(value: String, label: String, detail: String?, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, fontSize = 12.sp, color = Secondary)
        if (detail != null) Text(detail, fontSize = 11.sp, color = Secondary.copy(alpha = 0.7f), maxLines = 1, textAlign = TextAlign.Center)
    }
}

@Composable
private fun StatsHeader(text: String) {
    Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 6.dp))
}

private fun LazyListScope.topSections(st: StatsEngine.Summary, everything: Boolean, pages: StatsPages) {
    if (st.topSongs.isNotEmpty()) {
        item { StatsHeader("Top Songs") }
        itemsIndexed(st.topSongs, key = { _, e -> "s" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Song, everything, pages) }
    }
    if (st.topArtists.isNotEmpty()) {
        item { StatsHeader("Top Artists") }
        itemsIndexed(st.topArtists, key = { _, e -> "a" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Artist, everything, pages) }
    }
    if (st.topAlbums.isNotEmpty()) {
        item { StatsHeader("Top Albums") }
        itemsIndexed(st.topAlbums, key = { _, e -> "l" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Album, everything, pages) }
    }
}

@Composable
private fun EntryRow(rank: Int, e: StatsEngine.Entry, kind: StatsEngine.Kind, everything: Boolean, pages: StatsPages) {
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
                listOfNotNull(e.detail.ifBlank { null }, playCount(e.plays), if (everything && e.appPlays > 0) "${e.appPlays} in Linked Player" else null).joinToString(" · "),
                fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
    }
}

@Composable
private fun PlayRow(p: StatsPlay, showSource: Boolean, showTime: Boolean, pages: StatsPages) {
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

@Composable
private fun StatsBackBar(label: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = back) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(label, color = MaterialTheme.colorScheme.primary, fontSize = 16.sp)
        }
    }
}

/** One bar's period: its numbers and top lists. */
@Composable
private fun PeriodPage(data: StatsPlays?, from: Long, to: Long, label: String, everything: Boolean, backLabel: String, pages: StatsPages) {
    val st by produceState<StatsEngine.Summary?>(null, data, from, to) {
        val d = data ?: return@produceState
        value = withContext(Dispatchers.Default) { StatsEngine.summary(d.plays, from, to, StatsEngine.Span.Day, topCount = 25) }
    }
    Column(Modifier.fillMaxSize()) {
        StatsBackBar(backLabel, pages.back)
        LazyColumn(Modifier.fillMaxSize()) {
            item { LargeTitle(label) }
            val s = st
            if (s == null) item { CircularProgressIndicator(Modifier.padding(32.dp).size(24.dp), strokeWidth = 2.dp) }
            else {
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                        HabitTile("%,d".format(s.plays), "plays", null, Modifier.weight(1f))
                        HabitTile("%,d".format(s.artists), "artists", null, Modifier.weight(1f))
                        HabitTile("%,d".format(s.songs), "songs", null, Modifier.weight(1f))
                    }
                }
                topSections(s, everything, pages)
                item { Spacer(Modifier.height(32.dp)) }
            }
        }
    }
}

/** A song, artist or album: plays over time, first and last play, how much was in Linked Player, top songs/albums. */
@Composable
private fun EntityPage(vm: AppViewModel, data: StatsPlays?, kind: StatsEngine.Kind, key: String, everything: Boolean, backLabel: String, pages: StatsPages) {
    var selected by remember { mutableStateOf<Int?>(null) }
    val d by produceState<StatsEngine.Detail?>(null, data, kind, key) {
        val all = data ?: return@produceState
        value = withContext(Dispatchers.Default) { StatsEngine.detail(all.plays, kind, key) }
    }
    Column(Modifier.fillMaxSize()) {
        StatsBackBar(backLabel, pages.back)
        LazyColumn(Modifier.fillMaxSize()) {
            val x = d
            if (x == null) { item { CircularProgressIndicator(Modifier.padding(32.dp).size(24.dp), strokeWidth = 2.dp) }; return@LazyColumn }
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
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                    HabitTile("%,d".format(x.plays), "plays", null, Modifier.weight(1f))
                    HabitTile(x.first?.let { StatsEngine.shortDate(it) } ?: "–", "first played", null, Modifier.weight(1f))
                    HabitTile(x.last?.let { playedAgo(it * 1000) } ?: "–", "last played", null, Modifier.weight(1f))
                }
            }
            if (everything) item { LinkedShare(x.appPlays, x.plays) }
            item { StatsHeader("Plays Over Time") }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    PlaysChart(x.buckets, selected) { selected = it }
                    selected?.let { x.buckets.getOrNull(it) }?.let { b ->
                        Text("${bucketLabel(b, x.unit)}: ${playCount(b.plays)}", fontSize = 14.sp, color = Secondary)
                    }
                }
            }
            if (x.topSongs.isNotEmpty()) {
                item { StatsHeader("Top Songs") }
                itemsIndexed(x.topSongs, key = { _, e -> "s" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Song, everything, pages) }
            }
            if (x.topAlbums.isNotEmpty()) {
                item { StatsHeader("Top Albums") }
                itemsIndexed(x.topAlbums, key = { _, e -> "l" + e.key }) { i, e -> EntryRow(i + 1, e, StatsEngine.Kind.Album, everything, pages) }
            }
            item { Spacer(Modifier.height(32.dp)) }
        }
    }
}

/** How many plays were in Linked Player vs elsewhere, as a ring. */
@Composable
private fun LinkedShare(app: Int, total: Int) {
    val accent = MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(64.dp)) {
            val stroke = Stroke(width = size.minDimension * 0.18f)
            val inset = stroke.width / 2
            val arcSize = Size(size.width - stroke.width, size.height - stroke.width)
            val sweep = if (total == 0) 0f else 360f * app / total
            drawArc(Color.Gray.copy(alpha = 0.3f), -90f, 360f, false, Offset(inset, inset), arcSize, style = stroke)
            drawArc(accent, -90f, sweep, false, Offset(inset, inset), arcSize, style = stroke)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text("%,d in Linked Player".format(app), fontSize = 15.sp, color = accent)
            Text("%,d elsewhere".format(total - app), fontSize = 15.sp, color = Secondary)
        }
    }
}
