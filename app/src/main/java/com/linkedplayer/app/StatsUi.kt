package com.linkedplayer.app

import com.linkedplayer.shared.playCount
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

private enum class StatsPeriod(val label: String) { Month("This Month"), Year("This Year"), All("All Time") }

/** Which plays the page counts: this app's (all devices), or everything on Last.fm plus this app's. */
private enum class StatsSource(val label: String) { App("Linked Player"), Everything("Everything") }


private fun listened(seconds: Long): String {
    val minutes = seconds / 60
    return when {
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h ${minutes % 60} min"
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

/**
 * Listening Stats: plays and listening time this month, this year or all time, with your top
 * songs, artists and albums. Counted from plays in this app (and on the watch) since this page
 * arrived; Most Played also includes counts imported from Last.fm.
 */
@Composable
internal fun StatsPage(vm: AppViewModel, controller: MediaController?, nav: LibraryNav) {
    val ctx = LocalContext.current
    val listState = rememberLazyListState()
    var period by remember { mutableStateOf(StatsPeriod.Month) }
    val signedIn = vm.lastFm.user != null
    var source by rememberSaveable { mutableStateOf(StatsSource.App) }
    if (!signedIn) source = StatsSource.App
    // Everything here is worked out in the background: a long Last.fm history is hundreds of
    // thousands of plays, and counting them on the screen's thread froze the app.
    val log by produceState<List<PlayLog.Entry>?>(null, vm.playStats) { value = withContext(Dispatchers.IO) { PlayLog.read(ctx) } }
    val byId = remember(vm.songs) { vm.songs.associateBy { it.id } }
    val albums = remember(vm.albums) { vm.albums.associateBy { it.id } }
    val result by produceState<ListeningStats.Result?>(null, log, period, byId) {
        val entries = log ?: return@produceState
        value = withContext(Dispatchers.Default) { ListeningStats.compute(entries, startOf(period), byId) }
    }
    val since = log?.minOfOrNull { it.startedSec }

    // Everything: the Last.fm history (read again only when an import brought something new),
    // joined with this app's plays once, then counted per period.
    val scrobbles by produceState<List<ScrobbleHistory.Scrobble>?>(null, source == StatsSource.Everything, vm.lastFm.historyVersion) {
        if (source == StatsSource.Everything) value = withContext(Dispatchers.IO) { ScrobbleHistory.read(ctx) }
    }
    val combined by produceState<List<CombinedStats.Play>?>(null, scrobbles, log, vm.songs) {
        val history = scrobbles ?: return@produceState
        val appPlays = log ?: return@produceState
        val songs = vm.songs
        value = withContext(Dispatchers.Default) {
            val matcher = LovedMatcher(songs)
            val lookup = songs.associateBy { it.id }
            CombinedStats.join(history, appPlays, { lookup[it] ?: lookup[Dedup.canonical(it)] }, matcher::find)
        }
    }
    val everything by produceState<CombinedStats.Result?>(null, combined, period) {
        val plays = combined ?: return@produceState
        value = withContext(Dispatchers.Default) { CombinedStats.compute(plays, startOf(period)) }
    }
    LaunchedEffect(source) {
        // Keep the history fresh: new scrobbles come in when this view opens (at most once an hour).
        if (source == StatsSource.Everything && vm.lastFm.historyCount > 0 &&
            System.currentTimeMillis() - vm.lastFm.historyUpdated > 60 * 60_000L
        ) vm.lastFm.updateHistory()
    }

    Column(Modifier.fillMaxSize()) {
        BackBar(nav, "Listening Stats", listState.firstVisibleItemIndex > 0)
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            item { LargeTitle("Listening Stats") }
            if (signedIn) item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    StatsSource.entries.forEachIndexed { i, p ->
                        SegmentedButton(
                            selected = source == p, onClick = { source = p },
                            shape = SegmentedButtonDefaults.itemShape(i, StatsSource.entries.size),
                        ) { Text(p.label, fontSize = 13.sp) }
                    }
                }
            }
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    StatsPeriod.entries.forEachIndexed { i, p ->
                        SegmentedButton(
                            selected = period == p, onClick = { period = p },
                            shape = SegmentedButtonDefaults.itemShape(i, StatsPeriod.entries.size),
                        ) { Text(p.label, fontSize = 13.sp) }
                    }
                }
            }
            if (source == StatsSource.Everything) {
                everythingItems(vm, controller, nav, everything)
            } else {
            val r = result
            when {
                r == null -> item { CircularProgressIndicator(Modifier.padding(32.dp).size(24.dp), strokeWidth = 2.dp) }
                r.plays == 0 -> item {
                    Text(
                        "No plays counted here yet. A song counts once you've played half of it (or 4 minutes), on the phone or the watch.",
                        color = Secondary, fontSize = 15.sp, modifier = Modifier.padding(20.dp)
                    )
                }
                else -> {
                    item {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                            StatTile(r.plays.toString(), "plays", Modifier.weight(1f))
                            StatTile(listened(r.seconds), "listened", Modifier.weight(1f))
                            StatTile(r.artistCount.toString(), if (r.artistCount == 1) "artist" else "artists", Modifier.weight(1f))
                        }
                    }
                    if (r.topSongs.isNotEmpty()) {
                        item { StatsHeader("Top Songs") }
                        val topSongs = r.topSongs.mapNotNull { (id, n) -> byId[id]?.let { it to n } }
                        itemsIndexed(topSongs, key = { _, p -> "s" + p.first.id }) { i, (song, n) ->
                            StatsRow(i + 1, song.id, song.title, "${song.artist} · ${playCount(n)}") {
                                controller?.playList(topSongs.map { it.first }, i)
                            }
                        }
                    }
                    if (r.topArtists.isNotEmpty()) {
                        item { StatsHeader("Top Artists") }
                        itemsIndexed(r.topArtists, key = { _, p -> "a" + p.first }) { i, (artist, n) ->
                            val art = vm.songs.firstOrNull { it.libraryArtist == artist }?.id
                            StatsRow(i + 1, art, artist, playCount(n), round = true) { nav.open("artist/$artist") }
                        }
                    }
                    if (r.topAlbums.isNotEmpty()) {
                        item { StatsHeader("Top Albums") }
                        val topAlbums = r.topAlbums.mapNotNull { (id, n) -> albums[id]?.let { it to n } }
                        itemsIndexed(topAlbums, key = { _, p -> "l" + p.first.id }) { i, (album, n) ->
                            StatsRow(i + 1, album.songs.firstOrNull()?.id, album.title, "${album.artist} · ${playCount(n)}") { nav.open("album/${album.id}") }
                        }
                    }
                }
            }
            }
            if (source == StatsSource.App) item {
                val day = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault())
                Text(
                    (if (since != null) "Counting since ${day.format(java.util.Date(since * 1000))}. " else "") +
                        "Plays on all your devices count here (with server sync on). " +
                        "Most Played (in Playlists) also includes play counts imported from Last.fm.",
                    fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 32.dp)
                )
            }
        }
    }
}

@Composable
private fun StatTile(value: String, label: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        Text(label, fontSize = 13.sp, color = Secondary)
    }
}

@Composable
private fun StatsHeader(text: String) {
    Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 6.dp))
}

@Composable
private fun StatsRow(rank: Int, artSongId: Long?, title: String, subtitle: String, round: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("$rank", fontSize = 15.sp, color = Secondary, modifier = Modifier.width(26.dp))
        Artwork(artSongId, 48.dp, corner = if (round) 24.dp else 6.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The Everything view: Last.fm history (any app) joined with this app's plays. */
private fun androidx.compose.foundation.lazy.LazyListScope.everythingItems(
    vm: AppViewModel, controller: MediaController?, nav: LibraryNav, r: CombinedStats.Result?,
) {
    val lf = vm.lastFm
    item {
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !lf.historyBusy) { lf.updateHistory() }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (lf.historyCount == 0) "Import your Last.fm history" else "Update from Last.fm",
                        fontSize = 17.sp, color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        when {
                            lf.historyBusy -> lf.historyStatus ?: "Importing…"
                            lf.historyStatus != null -> lf.historyStatus!!
                            lf.historyCount == 0 -> "Brings in every scrobble, from any app, so you can see all your listening and which plays came from Linked Player. A long history takes a few minutes."
                            else -> "%,d scrobbles · updated %s".format(lf.historyCount, playedAgo(lf.historyUpdated))
                        },
                        fontSize = 13.sp, color = Secondary
                    )
                }
                if (lf.historyBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
    }
    if (r == null) {
        item { CircularProgressIndicator(Modifier.padding(32.dp).size(24.dp), strokeWidth = 2.dp) }
        return
    }
    if (r.plays == 0) {
        item { Text("No plays in this period.", color = Secondary, fontSize = 15.sp, modifier = Modifier.padding(20.dp)) }
        return
    }
    item {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            StatTile("%,d".format(r.plays), "plays", Modifier.weight(1f))
            StatTile("${(r.appPlays * 100 + r.plays / 2) / r.plays}%", "in Linked Player", Modifier.weight(1f))
            StatTile("%,d".format(r.artistCount), if (r.artistCount == 1) "artist" else "artists", Modifier.weight(1f))
        }
    }
    fun detail(e: CombinedStats.Entry, prefix: String) =
        (if (prefix.isBlank()) "" else "$prefix · ") + playCount(e.plays) + (if (e.appPlays > 0) " · ${e.appPlays} in Linked Player" else "")
    if (r.topSongs.isNotEmpty()) {
        item { StatsHeader("Top Songs") }
        itemsIndexed(r.topSongs, key = { i, _ -> "es$i" }) { i, e ->
            StatsRow(i + 1, e.songId, e.name, detail(e, e.detail)) {
                val song = e.songId?.let(vm::songById)
                if (song != null) controller?.playList(listOf(song), 0) else vm.showSnack("That song isn't in your library")
            }
        }
    }
    if (r.topArtists.isNotEmpty()) {
        item { StatsHeader("Top Artists") }
        itemsIndexed(r.topArtists, key = { i, _ -> "ea$i" }) { i, e ->
            StatsRow(i + 1, e.songId, e.name, detail(e, ""), round = true) {
                val song = e.songId?.let(vm::songById)
                if (song != null) nav.open("artist/${song.libraryArtist}") else vm.showSnack("${e.name} isn't in your library")
            }
        }
    }
    if (r.topAlbums.isNotEmpty()) {
        item { StatsHeader("Top Albums") }
        itemsIndexed(r.topAlbums, key = { i, _ -> "el$i" }) { i, e ->
            StatsRow(i + 1, e.songId, e.name, detail(e, e.detail)) {
                val album = e.songId?.let(vm::albumIdFor)
                if (album != null) nav.open("album/$album") else vm.showSnack("That album isn't in your library")
            }
        }
    }
    if (r.recent.isNotEmpty()) {
        item { StatsHeader("Recent Plays") }
        itemsIndexed(r.recent, key = { i, _ -> "er$i" }) { _, p ->
            Row(
                Modifier.fillMaxWidth().clickable(enabled = p.songId != null) {
                    p.songId?.let(vm::songById)?.let { controller?.playList(listOf(it), 0) }
                }.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Artwork(p.songId, 44.dp, corner = 6.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${p.artist} · ${playedAgo(p.time * 1000)}", fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    if (p.fromApp) "Linked" else "Elsewhere",
                    fontSize = 12.sp,
                    color = if (p.fromApp) MaterialTheme.colorScheme.primary else Secondary,
                )
            }
        }
    }
    item {
        Text(
            "Everything counts your Last.fm scrobbles from any app or device, plus plays in Linked Player that " +
                "weren't scrobbled. \"Linked\" plays were played in this app, on any of your devices.",
            fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 32.dp)
        )
    }
}

