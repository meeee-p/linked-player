package com.linkedplayer.app.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.AlbumSort
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.SongSource
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.ui.parts.ActiveFilters
import com.linkedplayer.app.ui.parts.AlphabetIndex
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.CoverHeader
import com.linkedplayer.app.ui.parts.CoverPage
import com.linkedplayer.app.ui.parts.CoverPlayRow
import com.linkedplayer.app.ui.parts.CoverSource
import com.linkedplayer.app.ui.parts.FavoriteToggle
import com.linkedplayer.app.ui.parts.GlassPage
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LetterHeader
import com.linkedplayer.app.ui.parts.LetterSection
import com.linkedplayer.app.ui.parts.ListLength
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.MenuItem
import com.linkedplayer.app.ui.parts.MoreMenu
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.SongRow
import com.linkedplayer.app.ui.parts.SongRows
import com.linkedplayer.app.ui.parts.SortFilterButton
import com.linkedplayer.app.ui.parts.bouncyClickable
import com.linkedplayer.app.ui.parts.headerPositions
import com.linkedplayer.app.ui.parts.indexLetter
import com.linkedplayer.app.ui.parts.letterSections
import com.linkedplayer.app.ui.parts.listMenu
import com.linkedplayer.app.ui.parts.pastHeader
import com.linkedplayer.app.ui.parts.pastTitle
import com.linkedplayer.app.ui.parts.rememberListFilter
import com.linkedplayer.app.ui.parts.scrolled
import kotlinx.coroutines.launch

/** Library → Albums: big covers in two columns, sorted and filtered. */
@Composable
internal fun AlbumsPage(page: LibraryPage) {
    val vm = page.vm
    val sort = vm.settings.albumSort
    val byYear = sort == AlbumSort.YearNewest || sort == AlbumSort.YearOldest
    var filter by rememberListFilter()
    val shown = remember(vm.albums, sort, filter, vm.lists.favoriteAlbumIds, vm.downloads.states, Offline.active, Offline.cachedIds) {
        Sorting.sortAlbums(vm.albums, sort).filter { filter.keeps(it, vm.lists.favoriteAlbumIds) }
    }
    val sections = remember(shown, sort) {
        when {
            sort == AlbumSort.Artist -> letterSections(shown) { indexLetter(it.artist).toString() }
            byYear -> letterSections(shown) { if (it.year > 0) it.year.toString() else "Unknown year" }
            else -> listOf(LetterSection("", 0, shown))
        }
    }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val index = sort == AlbumSort.Artist && shown.size > 20

    GlassPage(scrolled = grid.scrolled(), bar = {
        BackBar(page, "Albums", grid.pastTitle()) {
            SortFilterButton(filter, { filter = it }, AlbumSort.entries, { it.label }, sort, { vm.settings.albumSort = it }, where = vm.hasStreaming, artists = vm.artists)
        }
    }) {
        AlbumGrid(
            page, sections, grid, Modifier.padding(end = if (index) 12.dp else 0.dp),
            subtitle = { a -> if (byYear && a.year > 0) "${a.year} · ${a.artist}" else a.artist },
        ) {
            Column {
                LargeTitle("Albums", horizontal = 4.dp)
                ActiveFilters(filter) { filter = it }
                if (shown.isEmpty()) Text("No albums match.", color = Secondary, modifier = Modifier.padding(vertical = 16.dp))
            }
        }
        if (index) AlphabetIndex(remember(sections) { headerPositions(sections) }, Modifier.matchParentSize().padding(LocalBars.current)) { i ->
            scope.launch { grid.scrollToItem(i + 1) } // +1: the header
        }
    }
}

/** Albums as big covers in two columns, under a [header] and each part's letter or year. */
@Composable
internal fun AlbumGrid(
    page: LibraryPage,
    sections: List<LetterSection<Album>>,
    state: LazyGridState,
    modifier: Modifier = Modifier,
    subtitle: (Album) -> String,
    header: @Composable () -> Unit,
) {
    val bars = LocalBars.current
    LazyVerticalGrid(
        columns = GridCells.Fixed(2), state = state, modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = bars.calculateTopPadding(), bottom = bars.calculateBottomPadding() + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { header() }
        for (section in sections) {
            if (section.label.isNotEmpty()) item(key = "letter-" + section.label, span = { GridItemSpan(maxLineSpan) }) {
                LetterHeader(section.label, Modifier.offset(x = (-16).dp))
            }
            items(section.items, key = { it.id }) { AlbumCell(page, it, subtitle(it)) }
        }
    }
}

/** One album of a grid: its cover, with marks for favorites and where it is, its title and a [subtitle]. */
@Composable
private fun AlbumCell(page: LibraryPage, album: Album, subtitle: String) {
    @Composable
    fun mark(icon: ImageVector, label: String, modifier: Modifier) = Box(
        modifier.padding(6.dp).size(24.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center
    ) { Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(15.dp)) }

    Column(Modifier.fillMaxWidth().bouncyClickable { page.open("album/${album.id}") }) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Artwork(album.coverSong, maxWidth, corner = 14.dp)
            if (page.vm.lists.isFavorite(album)) mark(Icons.Filled.Star, "Favorite", Modifier.align(Alignment.TopEnd))
            albumSource(album)?.let { where ->
                mark(if (where == SongSource.Streaming) Icons.Outlined.Cloud else Icons.Filled.DownloadDone, where.label, Modifier.align(Alignment.TopStart))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(album.title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(subtitle, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** An album, in its cover's colors (the owner's choice, Dec 2026, as in Apple Music). */
@Composable
internal fun AlbumPage(page: LibraryPage, album: Album) {
    val vm = page.vm
    val rows = remember(page, album) { SongRows(page, album.songs, onAlbumPage = true) }
    val list = rememberLazyListState()
    CoverPage(CoverSource.OfSong(album.coverSong), list, bar = {
        BackBar(page, album.title, list.pastHeader()) {
            IconButton(onClick = { page.show(LibraryDialog.AddToPlaylist(album.songs, null)) }) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add album to a playlist", tint = MaterialTheme.colorScheme.onBackground)
            }
            FavoriteToggle(vm.lists.isFavorite(album), album.title) { vm.lists.toggleFavorite(album) }
            MoreMenu {
                // Songs from the server are fixed there.
                val fixes = if (album.songs.any { RemoteLibrary.isRemote(it.id) }) emptyList() else listOf(
                    MenuItem("Edit album info", Icons.Filled.Edit) { page.show(LibraryDialog.EditAlbum(album)) },
                    MenuItem("Suggest missing info", Icons.Filled.AutoFixHigh) { page.open("suggest/album:${album.id}") },
                    MenuItem("Add or change artwork", Icons.Filled.Image) { page.show(LibraryDialog.Artwork(album)) },
                )
                page.listMenu(album.songs) + fixes
            }
        }
    }) {
        item {
            CoverHeader(album.title, { Artwork(album.coverSong, 240.dp, corner = 16.dp) }) {
                // On the cover's colors, so not in the accent (a red artist on a red cover).
                Text(
                    album.artist, fontSize = 20.sp, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp).clickable { page.open("artist/${album.artist}") }
                )
                if (album.year > 0) Text(album.year.toString(), fontSize = 14.sp, color = Secondary)
                CoverPlayRow(page, album.songs, download = true)
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        itemsIndexed(album.songs, key = { _, s -> s.id }) { index, song ->
            // The artist only shows when it isn't the album's own (a guest, a compilation).
            val artist = song.artist.takeIf { Sorting.nameKey(it) != Sorting.nameKey(album.artist) }.orEmpty()
            SongRow(rows, index, subtitle = artist, trackNumber = song.trackNumber)
        }
        item(key = "length") { ListLength(album.songs) }
    }
}
