package com.linkedplayer.app.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import com.linkedplayer.app.common.playedAgo
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.playList
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.stats.CombinedStats
import com.linkedplayer.app.stats.LovedMatcher
import com.linkedplayer.app.stats.PlayLog
import com.linkedplayer.app.stats.ScrobbleHistory
import com.linkedplayer.app.ui.App
import com.linkedplayer.app.ui.parts.ActionRow
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.Pages
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.Segments
import com.linkedplayer.app.ui.parts.SettingsCard
import com.linkedplayer.app.ui.parts.rememberPageStack
import com.linkedplayer.shared.StatsEngine
import com.linkedplayer.shared.StatsPlay
import com.linkedplayer.shared.playCount
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class StatsPeriod(val label: String) { Month("Month"), Year("Year"), All("All Time") }

/** Which plays the tab counts: this app's (all devices), or everything on Last.fm plus this app's. */
private enum class StatsSource(val label: String) { App("Linked Player"), Everything("Everything") }

/** Start of the period, in epoch seconds. */
private fun startOf(period: StatsPeriod): Long {
    if (period == StatsPeriod.All) return 0L
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
    c.set(Calendar.DAY_OF_MONTH, 1)
    if (period == StatsPeriod.Year) c.set(Calendar.MONTH, Calendar.JANUARY)
    return c.timeInMillis / 1000
}

/** The plays the Stats pages count, shared by its pages. */
internal class StatsPlays(val plays: List<StatsPlay>, val streaks: StatsEngine.Streaks, val yearAgo: List<StatsPlay>)

/**
 * The Stats tab (Listening Stats): this month / this year / all time, from this app's plays on
 * every device or (Everything) joined with the whole Last.fm history. A recap card, a plays chart
 * you can drag across and tap, top songs/artists/albums (each with its own page), listening habits
 * (a weekday × hour map and streaks), artists new to you, and one year ago today.
 * Everything is worked out in the background: a long Last.fm history is hundreds of thousands of plays.
 */
@Composable
internal fun StatsTab(vm: AppViewModel, controller: MediaController?, reselect: Int, openLibrary: (String) -> Unit) {
    val stack = rememberPageStack(reselect)
    val signedIn = vm.lastFm.user != null
    var source by rememberSaveable { mutableStateOf(StatsSource.App) }
    if (!signedIn) source = StatsSource.App
    val everything = source == StatsSource.Everything
    LaunchedEffect(signedIn) {
        // Signed in but no Last.fm history on this phone yet: bring it in by itself (once per run;
        // from the server when another device already imported it), so Everything has something.
        if (signedIn) vm.lastFm.importIfMissing()
    }
    LaunchedEffect(source) {
        // Keep the history fresh: new scrobbles come in when this view opens (at most once an hour).
        if (everything && vm.lastFm.historyCount > 0 && System.currentTimeMillis() - vm.lastFm.historyUpdated > 60 * 60_000L) vm.lastFm.updateHistory()
    }
    val data = rememberPlays(vm, everything)
    Pages(stack) { routes ->
        val pages = StatsPages(
            everything, backLabel = if (routes.size >= 2) "Back" else "Stats", open = stack::open, back = stack::back, openLibrary = openLibrary,
            play = { id -> vm.songById(id)?.let { controller?.playList(listOf(it), 0) } ?: vm.showSnack("That song isn't in your library") },
        )
        val route = routes.lastOrNull()
        when {
            route == null -> StatsHome(vm, data, source, signedIn, { source = it }, pages)
            route.startsWith("period/") -> {
                val (from, to, label) = route.removePrefix("period/").split("/", limit = 3)
                PeriodPage(data, from.toLong(), to.toLong(), label, pages)
            }
            route.startsWith("entity/") -> {
                val (kind, key) = route.removePrefix("entity/").split("/", limit = 2)
                EntityPage(vm, data, StatsEngine.Kind.valueOf(kind), key, pages)
            }
        }
    }
}

/** The plays to count, or null while they're being read and joined. */
@Composable
private fun rememberPlays(vm: AppViewModel, everything: Boolean): StatsPlays? {
    val ctx = LocalContext.current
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
    return data
}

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
    val bars = LocalBars.current
    LazyColumn(
        Modifier.fillMaxSize().padding(top = bars.calculateTopPadding()), state = rememberLazyListState(),
        contentPadding = PaddingValues(bottom = bars.calculateBottomPadding())
    ) {
        item { LargeTitle("Listening Stats") }
        val inset = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        if (signedIn) item { Segments(StatsSource.entries, source, { it.label }, inset, setSource) }
        item { Segments(StatsPeriod.entries, period, { it.label }, inset) { period = it } }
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
            data == null || st == null -> item { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Spinner() } }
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
                topSections(st, pages)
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
                entries("New to You", st.discoveries, StatsEngine.Kind.Artist, pages)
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
            ActionRow(
                if (lf.historyCount == 0) "Import your Last.fm history" else "Update from Last.fm",
                when {
                    !signedIn -> "Sign in to Last.fm in Settings to bring in your listening from other apps and devices."
                    lf.historyBusy -> lf.historyStatus ?: "Importing…"
                    else -> lf.historyStatus
                        ?: if (lf.historyCount == 0) "Brings in every scrobble, from any app, so you can see all your listening and which plays came from Linked Player. A long history takes a few minutes (once for all your devices)."
                        else "%,d scrobbles · updated %s · checks daily".format(lf.historyCount, playedAgo(lf.historyUpdated))
                },
                enabled = signedIn && !lf.historyBusy, busy = lf.historyBusy,
                color = if (signedIn) MaterialTheme.colorScheme.primary else Secondary.copy(alpha = 0.6f),
            ) { lf.updateHistory(); imported() }
        }
    }
}
