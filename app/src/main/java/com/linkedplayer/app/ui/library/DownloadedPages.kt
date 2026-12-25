package com.linkedplayer.app.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.library.SongSort
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.ui.parts.GlassPage
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LetterSection
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.SectionTitle
import com.linkedplayer.app.ui.parts.pastTitle
import com.linkedplayer.app.ui.parts.scrolled
import com.linkedplayer.shared.songCount

private const val NOTHING_DOWNLOADED =
    "Nothing downloaded yet. Download songs or albums from your server with the ⋯ menu, " +
        "or the download button on an album, to play them without a connection."

/**
 * Like Apple Music's Downloaded page: Artists, Albums and Songs (only what's downloaded from your
 * server), then the albums you downloaded most recently.
 */
@Composable
internal fun DownloadedPage(page: LibraryPage) {
    val vm = page.vm
    val grid = rememberLazyGridState()
    val recent = remember(vm.albums, vm.downloads.states) {
        val newest = vm.albums.associateWith { a -> a.songs.filter(vm.downloads::isDone).maxOfOrNull { Downloads.orderOf(it.id) } }
        val albums = vm.albums.filter { newest[it] != null }.sortedByDescending { newest[it] }.take(24)
        listOf(LetterSection("", 0, albums))
    }
    GlassPage(scrolled = grid.scrolled(), bar = { BackBar(page, "Downloaded", showTitle = true) }) {
        AlbumGrid(page, recent, grid, subtitle = { it.artist }) {
            Column(Modifier.outsideOf(16.dp)) {
                LibraryCard(
                    page, listOf(
                        CardRow("downloaded/artists", "Artists", Icons.Filled.Mic),
                        CardRow("downloaded/albums", "Albums", Icons.Filled.Album),
                        CardRow("downloaded/songs", "Songs", Icons.Filled.MusicNote),
                    )
                )
                if (recent.single().items.isEmpty()) Text(
                    NOTHING_DOWNLOADED, color = Secondary, fontSize = 15.sp, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 30.dp, bottom = 12.dp)
                ) else SectionTitle("Recently Downloaded", size = 22, top = 38.dp, bottom = 0.dp)
            }
        }
    }
}

/** Lets a grid's header use the [edge] that the grid keeps free at both sides. */
private fun Modifier.outsideOf(edge: Dp) = layout { measurable, limits ->
    val extra = edge.roundToPx() * 2
    val placeable = measurable.measure(limits.copy(minWidth = limits.maxWidth + extra, maxWidth = limits.maxWidth + extra))
    layout(limits.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
}

@Composable
internal fun DownloadedSongsPage(page: LibraryPage) {
    val vm = page.vm
    val songs = remember(vm.songs, vm.downloads.states) { Sorting.sortSongs(vm.songs.filter(vm.downloads::isDone), SongSort.Title) }
    SongListPage(page, "Downloaded Songs", Icons.Outlined.ArrowCircleDown, songs, NOTHING_DOWNLOADED)
}

@Composable
internal fun DownloadedAlbumsPage(page: LibraryPage) {
    val vm = page.vm
    val grid = rememberLazyGridState()
    val shown = remember(vm.albums, vm.settings.albumSort, vm.downloads.states) {
        Sorting.sortAlbums(vm.albums, vm.settings.albumSort).filter { a -> a.songs.any(vm.downloads::isDone) }
    }
    GlassPage(scrolled = grid.scrolled(), bar = { BackBar(page, "Downloaded Albums", grid.pastTitle()) }) {
        AlbumGrid(page, remember(shown) { listOf(LetterSection("", 0, shown)) }, grid, subtitle = { a ->
            val n = a.songs.count(vm.downloads::isDone)
            if (n == a.songs.size) a.artist else "${a.artist} · $n of ${a.songs.size} downloaded"
        }) {
            Column {
                LargeTitle("Downloaded Albums", horizontal = 4.dp)
                if (shown.isEmpty()) Text("No downloaded albums yet.", color = Secondary, modifier = Modifier.padding(vertical = 16.dp))
            }
        }
    }
}

@Composable
internal fun DownloadedArtistsPage(page: LibraryPage) {
    val vm = page.vm
    val list = rememberLazyListState()
    val shown = remember(vm.artists, vm.downloads.states) {
        vm.artists.map { a -> a to a.songs.count(vm.downloads::isDone) }.filter { it.second > 0 }
    }
    GlassPage(scrolled = list.scrolled(), bar = { BackBar(page, "Downloaded Artists", list.pastTitle()) }) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = LocalBars.current) {
            item { LargeTitle("Downloaded Artists") }
            if (shown.isEmpty()) item { Text("No downloaded artists yet.", color = Secondary, modifier = Modifier.padding(20.dp)) }
            items(shown, key = { Sorting.nameKey(it.first.name) }) { (artist, count) -> ArtistRow(page, artist, songCount(count)) }
        }
    }
}
