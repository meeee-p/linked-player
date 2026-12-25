package com.linkedplayer.app.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.ui.parts.ActiveFilters
import com.linkedplayer.app.ui.parts.ArtistPicture
import com.linkedplayer.app.ui.parts.FavoriteToggle
import com.linkedplayer.app.ui.parts.GlassPage
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LetterSection
import com.linkedplayer.app.ui.parts.LetteredList
import com.linkedplayer.app.ui.parts.MoreMenu
import com.linkedplayer.app.ui.parts.OpenRow
import com.linkedplayer.app.ui.parts.PlayShuffleRow
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.SortFilterButton
import com.linkedplayer.app.ui.parts.indexLetter
import com.linkedplayer.app.ui.parts.letterSections
import com.linkedplayer.app.ui.parts.listMenu
import com.linkedplayer.app.ui.parts.pastTitle
import com.linkedplayer.app.ui.parts.rememberListFilter
import com.linkedplayer.app.ui.parts.scrolled
import com.linkedplayer.shared.songCount

/** Library → Artists, A to Z. */
@Composable
internal fun ArtistsPage(page: LibraryPage) {
    val vm = page.vm
    var filter by rememberListFilter()
    val shown = remember(vm.artists, filter, vm.lists.favoriteArtistKeys, Offline.active, Offline.cachedIds) {
        vm.artists.filter { a -> (!filter.favorites || vm.lists.isFavorite(a)) && (!Offline.active || a.songs.any(Offline::canPlay)) }
    }
    val sections = remember(shown) { letterSections(shown) { indexLetter(it.name).toString() } }
    val list = rememberLazyListState()
    GlassPage(under = false /* the letters stick to the top */, bar = {
        BackBar(page, "Artists", list.pastTitle()) { SortFilterButton<Unit>(filter, { filter = it }) }
    }) {
        LetteredList(
            list, sections, index = shown.size > 20, key = { Sorting.nameKey(it.name) },
            top = {
                item {
                    Column {
                        LargeTitle("Artists")
                        ActiveFilters(filter) { filter = it }
                        if (shown.isEmpty()) Text(
                            if (filter.favorites) "No favorite artists yet. Tap the star on an artist's page." else "No artists yet.",
                            color = Secondary, modifier = Modifier.padding(20.dp)
                        )
                    }
                }
            }
        ) { _, artist -> ArtistRow(page, artist) }
    }
}

@Composable
internal fun ArtistRow(page: LibraryPage, artist: Artist, subtitle: String? = null) =
    OpenRow(artist.name, subtitle, { page.open("artist/${artist.name}") }, titleSize = 17, favorite = page.vm.lists.isFavorite(artist)) { ArtistPicture(artist, 48.dp) }

/** An artist: the name under a big round picture, then the albums as large covers, newest first. */
@Composable
internal fun ArtistPage(page: LibraryPage, artist: Artist) {
    val vm = page.vm
    val songs = remember(artist) { artist.songs }
    val albums = remember(artist) { listOf(LetterSection("", 0, artist.albums.sortedByDescending { it.year })) }
    val grid = rememberLazyGridState()
    GlassPage(scrolled = grid.scrolled(), bar = {
        BackBar(page, artist.name, grid.pastTitle()) {
            FavoriteToggle(vm.lists.isFavorite(artist), artist.name) { vm.lists.toggleFavorite(artist) }
            MoreMenu { page.listMenu(songs) }
        }
    }) {
        AlbumGrid(page, albums, grid, subtitle = { if (it.year > 0) it.year.toString() else "" }) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.shadow(12.dp, CircleShape)) { ArtistPicture(artist, 150.dp) }
                Spacer(Modifier.height(12.dp))
                Text(artist.name, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                Text(
                    (if (artist.albums.size == 1) "1 album" else "${artist.albums.size} albums") + " · " + songCount(songs.size),
                    fontSize = 14.sp, color = Secondary
                )
                PlayShuffleRow(page, songs, Modifier.padding(top = 8.dp, bottom = 12.dp))
            }
        }
    }
}
