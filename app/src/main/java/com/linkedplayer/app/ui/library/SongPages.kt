package com.linkedplayer.app.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.common.formatTime
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.LibrarySearch
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.SongSort
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.library.source
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.ActiveFilters
import com.linkedplayer.app.ui.parts.ArtistPicture
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.CenterMessage
import com.linkedplayer.app.ui.parts.CoverHeader
import com.linkedplayer.app.ui.parts.EmptyNote
import com.linkedplayer.app.ui.parts.GlassPage
import com.linkedplayer.app.ui.parts.IconCover
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LetterSection
import com.linkedplayer.app.ui.parts.LetteredList
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.MoreMenu
import com.linkedplayer.app.ui.parts.OpenRow
import com.linkedplayer.app.ui.parts.PickedBar
import com.linkedplayer.app.ui.parts.PlayShuffleRow
import com.linkedplayer.app.ui.parts.PlaylistArtwork
import com.linkedplayer.app.ui.parts.RedTextButton
import com.linkedplayer.app.ui.parts.SearchField
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.SectionTitle
import com.linkedplayer.app.ui.parts.SongRow
import com.linkedplayer.app.ui.parts.SongRows
import com.linkedplayer.app.ui.parts.SortFilterButton
import com.linkedplayer.app.ui.parts.indexLetter
import com.linkedplayer.app.ui.parts.letterSections
import com.linkedplayer.app.ui.parts.listMenu
import com.linkedplayer.app.ui.parts.pastHeader
import com.linkedplayer.app.ui.parts.pastTitle
import com.linkedplayer.app.ui.parts.rememberListFilter
import com.linkedplayer.app.ui.parts.rememberPicked
import com.linkedplayer.app.ui.parts.scrolled
import com.linkedplayer.shared.Duplicates
import com.linkedplayer.shared.playCount
import com.linkedplayer.shared.songCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Library → Songs: all of them, sorted and filtered, with picking songs to link. */
@Composable
internal fun SongsPage(page: LibraryPage) {
    val vm = page.vm
    val sort = vm.settings.songSort
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberListFilter()
    val sorted = remember(vm.songs, sort) { Sorting.sortSongs(vm.songs, sort) }
    val shown = remember(sorted, query, filter, vm.lists.favoriteIds, vm.downloads.states, Offline.active, Offline.cachedIds) {
        val q = query.trim()
        sorted.filter { s ->
            filter.keeps(s, vm.lists.favoriteIds) && (q.isEmpty() || s.title.contains(q, true) || s.artist.contains(q, true) || s.album.contains(q, true))
        }
    }
    val picked = rememberPicked()
    val rows = remember(page, shown) { SongRows(page, shown, picked = picked, canPick = true) }
    // Letters and the A–Z bar (once there are enough songs to need it) only make sense in name order.
    val byName = sort != SongSort.RecentlyAdded
    val sections = remember(shown, sort) {
        if (byName) letterSections(shown) { indexLetter(if (sort == SongSort.Title) it.title else it.libraryArtist).toString() }
        else listOf(LetterSection("", 0, shown))
    }
    val list = rememberLazyListState()

    GlassPage(under = false /* the letters stick to the top */, bar = {
        if (rows.picking) PickedBar(rows)
        else BackBar(page, "Songs", list.pastTitle()) {
            SortFilterButton(filter, { filter = it }, SongSort.entries, { it.label }, sort, { vm.settings.songSort = it }, where = vm.hasStreaming, artists = vm.artists)
        }
    }) {
        when {
            !vm.songsLoaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            vm.songs.isEmpty() -> CenterMessage("No music found yet. Add music to your phone, or connect a music server in the Server tab.")
            else -> LetteredList(
                list, sections, index = byName && !rows.picking && shown.size > 30, key = { it.id },
                top = {
                    if (!rows.picking) item(key = "header") {
                        Column {
                            LargeTitle("Songs")
                            ActiveFilters(filter) { filter = it }
                            SearchField(query, { query = it })
                            PlayShuffleRow(page, shown, Modifier.padding(16.dp))
                            if (shown.isEmpty()) EmptyNote("No songs match.")
                        }
                    }
                }
            ) { index, _ -> SongRow(rows, index, Modifier.animateItem()) }
        }
    }
}

/** A list of songs under a big icon: the smart playlists, duplicates, what's downloaded. */
@Composable
internal fun SongListPage(page: LibraryPage, title: String, icon: ImageVector, songs: List<Song>, empty: String, subtitle: ((Song) -> String)? = null) {
    val rows = remember(page, songs) { SongRows(page, songs) }
    val list = rememberLazyListState()
    GlassPage(
        scrolled = list.scrolled(),
        bar = { BackBar(page, title, list.pastHeader(), actions = if (songs.isEmpty()) null else ({ MoreMenu { page.listMenu(songs) } })) }
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = LocalBars.current) {
            item {
                CoverHeader(title, { IconCover(icon, 220.dp, MaterialTheme.colorScheme.primary, corner = 16.dp) }) {
                    Text(songCount(songs.size), fontSize = 15.sp, color = Secondary)
                    PlayShuffleRow(page, songs, Modifier.padding(16.dp))
                }
            }
            if (songs.isEmpty()) item { EmptyNote(empty) }
            itemsIndexed(songs, key = { _, s -> s.id }) { index, song -> SongRow(rows, index, Modifier.animateItem(), subtitle?.invoke(song)) }
        }
    }
}

/** Playlists that fill themselves from what you play and add. */
internal enum class SmartList(val key: String, val title: String, val icon: ImageVector, val empty: String) {
    Most("most", "Most Played", Icons.Filled.Whatshot, "Songs you play will show up here. You can also import your play counts in Settings → Last.fm."),
    Recent("recent", "Recently Played", Icons.Filled.History, "Songs you play will show up here."),
    Never("never", "Never Played", Icons.Filled.NewReleases, "You've played everything. Impressive."),
    Added("added", "Recently Added", Icons.Filled.Schedule, "No songs yet.");

    fun songs(vm: AppViewModel): List<Song> {
        fun plays(song: Song) = vm.playCount(song)
        fun last(song: Song) = vm.playStats[song.id]?.lastPlayed ?: 0L
        return when (this) {
            Most -> vm.songs.filter { plays(it) > 0 }.sortedByDescending(::plays).take(100)
            Recent -> vm.songs.filter { last(it) > 0 }.sortedByDescending(::last).take(100)
            Never -> Sorting.sortSongs(vm.songs.filter { plays(it) == 0 }, SongSort.Artist)
            Added -> vm.songs.sortedByDescending { it.dateAdded }.take(100)
        }
    }

    companion object {
        fun of(key: String): SmartList = entries.firstOrNull { it.key == key } ?: Added
    }
}

@Composable
internal fun SmartPage(page: LibraryPage, list: SmartList) {
    val vm = page.vm
    SongListPage(
        page, list.title, list.icon, remember(vm.songs, vm.playStats) { list.songs(vm) }, list.empty,
        subtitle = if (list == SmartList.Most) ({ "${playCount(vm.playCount(it))} · ${it.artist}" }) else null
    )
}

/**
 * Library → Duplicates: songs that are in the library more than once (same title and artist,
 * within 3 seconds; remaster notes don't count). Each set is together, with its album, length and
 * where it is, so the extra copy can be found and removed (on the phone or the server).
 */
@Composable
internal fun DuplicatesPage(page: LibraryPage) {
    val all = page.vm.songs
    val sets by produceState<List<List<Song>>?>(null, all) {
        value = withContext(Dispatchers.Default) {
            val byId = all.associateBy { it.id.toString() }
            Duplicates.find(all.map { Duplicates.Item(it.id.toString(), it.title, it.artist, it.album, (it.durationMs / 1000).toInt()) })
                .map { set -> set.ids.mapNotNull { byId[it] } }
        }
    }
    val songs = remember(sets) { sets.orEmpty().flatten() }
    val firstOfSet = remember(sets) { sets.orEmpty().mapTo(HashSet()) { it.first().id } }
    SongListPage(
        page, "Duplicates", Icons.Filled.ContentCopy, songs,
        if (sets == null) "Looking for songs that are here twice…" else "No duplicates found. Every song is in your library once.",
    ) { s ->
        (if (s.id in firstOfSet) "▸ " else "") + listOf(s.album, formatTime(s.durationMs), s.source().label).filter { it.isNotBlank() }.joinToString(" · ")
    }
}

/** Search in the whole library: artists, albums, songs and playlists. */
@Composable
internal fun SearchPage(page: LibraryPage) {
    val vm = page.vm
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val index = remember(vm.songs) { LibrarySearch.Index(vm.songs) }
    val results = remember(query, index, vm.artists, vm.albums, vm.lists.playlists) { LibrarySearch.search(query, index, vm.artists, vm.albums, vm.lists.playlists) }
    val rows = remember(page, results) { SongRows(page, results.songs) }

    val bars = LocalBars.current
    Column(Modifier.fillMaxSize().padding(top = bars.calculateTopPadding())) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SearchField(query, { query = it }, placeholder = "Artists, albums, songs, playlists", modifier = Modifier.weight(1f), focusRequester = focus)
            RedTextButton("Cancel", onClick = page::back)
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bars.calculateBottomPadding())) {
            if (query.isNotBlank() && results.isEmpty) item { EmptyNote("No results for \"$query\"") }
            if (results.artists.isNotEmpty()) item { SectionTitle("Artists") }
            items(results.artists, key = { "artist:" + it.name }) { artist ->
                OpenRow(artist.name, "Artist", { page.open("artist/${artist.name}") }) { ArtistPicture(artist, 48.dp) }
            }
            if (results.albums.isNotEmpty()) item { SectionTitle("Albums") }
            items(results.albums, key = { "album:" + it.id }) { album ->
                OpenRow(album.title, "Album · ${album.artist}", { page.open("album/${album.id}") }) { Artwork(album.coverSong, 48.dp) }
            }
            if (results.songs.isNotEmpty()) item { SectionTitle("Songs") }
            itemsIndexed(results.songs, key = { _, s -> "song:" + s.id }) { i, _ -> SongRow(rows, i) }
            if (results.playlists.isNotEmpty()) item { SectionTitle("Playlists") }
            items(results.playlists, key = { "playlist:" + it.id }) { p ->
                OpenRow(p.name, "Playlist · ${songCount(p.songIds.size)}", { page.open("playlist/${p.id}") }) { PlaylistArtwork(p, 48.dp) }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
