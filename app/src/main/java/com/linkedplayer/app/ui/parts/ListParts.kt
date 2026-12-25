package com.linkedplayer.app.ui.parts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.LibrarySearch
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.library.SourceFilter
import com.linkedplayer.app.server.Offline
import kotlinx.coroutines.launch

// Pieces the library's lists are made of: headers, rows that open a page, the search box, sort & filter.

/** The top of an album, playlist or song list: its [cover], its name, and what goes [below]. */
@Composable
internal fun CoverHeader(title: String, cover: @Composable () -> Unit, corner: Dp = 16.dp, below: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.shadow(16.dp, RoundedCornerShape(corner))) { cover() }
        Spacer(Modifier.height(14.dp))
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
        below()
    }
}

/**
 * A page with a cover at the top (an album, a playlist), all of it in the colors of [cover]. Its
 * name moves into the [bar] once the cover has scrolled away.
 */
@Composable
internal fun CoverPage(cover: CoverSource, list: LazyListState, bar: @Composable () -> Unit, content: LazyListScope.() -> Unit) {
    val look = rememberCoverLook(cover)
    CoverThemed(look) {
        GlassPage(scrolled = list.scrolled(), behind = { CoverBackground(look) }, bar = bar) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = LocalBars.current, content = content)
        }
    }
}

/** How many songs and how long, at the bottom of a list, as in Apple Music; [more] goes on after it. */
@Composable
internal fun ListLength(songs: List<Song>, more: String = "", below: @Composable () -> Unit = {}) {
    Column(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 32.dp)) {
        Text(playlistLengthText(songs) + more, fontSize = 14.sp, color = Secondary)
        below()
    }
}

/** A cover for lists that have none of their own: a white icon on a color. */
@Composable
internal fun IconCover(icon: ImageVector, size: Dp, fill: Color, corner: Dp = size / 8) {
    Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(fill), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(size / 2))
    }
}

/** Said in the middle of a list with nothing in it. */
@Composable
internal fun EmptyNote(text: String) =
    Text(text, color = Secondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))

/** The title of a part of a list ("Albums" among search results). */
@Composable
internal fun SectionTitle(text: String, size: Int = 20, top: Dp = 18.dp, bottom: Dp = 6.dp) =
    Text(text, fontSize = size.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = top, bottom = bottom))

/** The arrow at the end of a row that opens a page. */
@Composable
internal fun Chevron() {
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
    Spacer(Modifier.width(12.dp))
}

/** A row that opens a page (an artist, album or playlist): its [cover], name and an arrow. */
@Composable
internal fun OpenRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    titleSize: Int = 16,
    favorite: Boolean = false,
    gap: Dp = 14.dp,
    divider: Boolean = true,
    cover: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).height(64.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        cover()
        Spacer(Modifier.width(gap))
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    NameWithStar(title, favorite, titleSize)
                    if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Chevron()
            }
            if (divider) HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** A name with a star right after it when it's a favorite; the star stays visible after a long name. */
@Composable
internal fun NameWithStar(name: String, favorite: Boolean, size: Int, gap: Dp = 4.dp, star: Dp = 14.dp) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, fontSize = size.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (favorite) {
            Spacer(Modifier.width(gap))
            Icon(Icons.Filled.Star, contentDescription = "Favorite", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(star))
        }
    }
}

/** The star in the bar of an album's, artist's or playlist's page. */
@Composable
internal fun FavoriteToggle(on: Boolean, label: String, onToggle: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onToggle() }) {
        Icon(
            if (on) Icons.Filled.Star else Icons.Filled.StarBorder,
            contentDescription = if (on) "Remove $label from favorites" else "Add $label to favorites",
            tint = LocalBarTint.current ?: MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
internal fun SearchField(
    query: String,
    onChange: (String) -> Unit,
    placeholder: String = "Search your songs",
    modifier: Modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    focusRequester: FocusRequester? = null,
) {
    Row(
        modifier.height(38.dp)
            .clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = Secondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(placeholder, color = Secondary, fontSize = 16.sp)
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth().then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                Icons.Filled.Cancel, contentDescription = "Clear search", tint = Secondary,
                modifier = Modifier.size(18.dp).clickable { onChange("") }
            )
        }
    }
}

/**
 * A long list in letters: "A", "B"… stay at the top while their part scrolls by, and with [index] the
 * A–Z bar runs down the right side. [top] is its one item before the letters.
 */
@Composable
internal fun <T> LetteredList(
    state: LazyListState,
    sections: List<LetterSection<T>>,
    index: Boolean,
    key: (T) -> Any,
    top: LazyListScope.() -> Unit,
    row: @Composable LazyItemScope.(index: Int, item: T) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val letters = remember(sections) { headerPositions(sections) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(end = if (index) 16.dp else 0.dp), state, LocalBars.current) {
            top()
            for (section in sections) {
                if (section.label.isNotEmpty()) stickyHeader(key = "letter-" + section.label) { LetterHeader(section.label) }
                itemsIndexed(section.items, key = { _, item -> key(item) }) { i, item -> row(section.start + i, item) }
            }
        }
        if (index) AlphabetIndex(letters, Modifier.matchParentSize().padding(LocalBars.current)) { i ->
            scope.launch { state.scrollToItem(i + 1) } // +1: the top
        }
    }
}

// ---------------- Sort & filter ----------------

/** What a library list shows: everything, or only favorites, one artist, or what's (not) saved on the phone. */
internal data class ListFilter(val favorites: Boolean = false, val artist: String? = null, val source: SourceFilter = SourceFilter.All) {
    val on: Boolean get() = this != ListFilter()
    private val artistKey = artist?.let(Sorting::nameKey)

    fun keeps(song: Song, favoriteIds: Set<Long>): Boolean =
        (!favorites || song.id in favoriteIds) && source.matches(song) && Offline.canPlay(song) &&
            (artistKey == null || Sorting.nameKey(song.libraryArtist) == artistKey || Sorting.nameKey(song.artist) == artistKey)

    fun keeps(album: Album, favoriteIds: Set<Long>): Boolean =
        (!favorites || album.id in favoriteIds) && (artistKey == null || Sorting.nameKey(album.artist) == artistKey) &&
            album.songs.any { source.matches(it) && Offline.canPlay(it) }

    companion object {
        val Saver = listSaver<ListFilter, Any?>(
            { listOf(it.favorites, it.artist, it.source) }, { ListFilter(it[0] as Boolean, it[1] as String?, it[2] as SourceFilter) }
        )
    }
}

@Composable
internal fun rememberListFilter(): MutableState<ListFilter> = rememberSaveable(stateSaver = ListFilter.Saver) { mutableStateOf(ListFilter()) }

/**
 * The sort & filter button at the top right of a library list: sort order, All or Favorites, and,
 * where the list can, [where] the songs are and one of the [artists]. A dot shows when a filter is on.
 */
@Composable
internal fun <T> SortFilterButton(
    filter: ListFilter,
    onFilter: (ListFilter) -> Unit,
    sorts: List<T> = emptyList(),
    label: (T) -> String = { "" },
    sort: T? = null,
    onSort: (T) -> Unit = {},
    where: Boolean = false,
    artists: List<Artist>? = null,
) {
    var open by remember { mutableStateOf(false) }
    var pickArtist by remember { mutableStateOf(false) }

    @Composable
    fun header(text: String, first: Boolean = false) {
        if (!first) HorizontalDivider()
        Text(text, fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp))
    }

    @Composable
    fun choice(text: String, chosen: Boolean, icon: (@Composable () -> Unit)? = null, onPick: () -> Unit) = DropdownMenuItem(
        text = { Text(text) }, leadingIcon = icon, onClick = { open = false; onPick() },
        trailingIcon = { if (chosen) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary) }
    )
    Box {
        IconButton(onClick = { open = true }) {
            Box {
                Icon(Icons.Filled.FilterList, contentDescription = "Sort and filter", tint = LocalBarTint.current ?: MaterialTheme.colorScheme.primary)
                if (filter.on) Box(Modifier.size(8.dp).align(Alignment.TopEnd).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (sorts.isNotEmpty()) {
                header("Sort by", first = true)
                sorts.forEach { choice(label(it), it == sort) { onSort(it) } }
            }
            header("Show", first = sorts.isEmpty())
            choice("All", !filter.favorites) { onFilter(filter.copy(favorites = false)) }
            choice("Favorites", filter.favorites, { Icon(Icons.Filled.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) { onFilter(filter.copy(favorites = true)) }
            if (where) {
                header("Where")
                SourceFilter.entries.forEach { choice(it.label, it == filter.source, { Icon(it.icon, contentDescription = null) }) { onFilter(filter.copy(source = it)) } }
            }
            if (artists != null) {
                header("Artist")
                DropdownMenuItem(
                    text = { Text(filter.artist ?: "All artists") },
                    onClick = { open = false; pickArtist = true },
                    trailingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) }
                )
                if (filter.artist != null) DropdownMenuItem(text = { Text("Show all artists") }, onClick = { open = false; onFilter(filter.copy(artist = null)) })
            }
        }
    }
    if (pickArtist && artists != null) ArtistPickerDialog(artists, onPick = { onFilter(filter.copy(artist = it?.name)); pickArtist = false }) { pickArtist = false }
}

private val SourceFilter.icon: ImageVector
    get() = when (this) {
        SourceFilter.All -> Icons.Filled.LibraryMusic
        SourceFilter.Saved -> Icons.Filled.PhoneAndroid
        SourceFilter.Streaming -> Icons.Outlined.Cloud
    }

/** The filters that are on, each with an ✕ to clear it. */
@Composable
internal fun ActiveFilters(filter: ListFilter, onFilter: (ListFilter) -> Unit) {
    if (!filter.on) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (filter.favorites) FilterPill("Favorites", Icons.Filled.Star) { onFilter(filter.copy(favorites = false)) }
        if (filter.artist != null) FilterPill(filter.artist, Icons.Filled.Mic) { onFilter(filter.copy(artist = null)) }
        if (filter.source != SourceFilter.All) {
            FilterPill(if (filter.source == SourceFilter.Saved) "On phone" else "Streaming", filter.source.icon) { onFilter(filter.copy(source = SourceFilter.All)) }
        }
    }
}

@Composable
private fun FilterPill(label: String, icon: ImageVector, onClear: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    Row(
        Modifier.clip(CircleShape).background(color.copy(alpha = 0.12f)).clickable(onClick = onClear)
            .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
        Text(label, color = color, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        Icon(Icons.Filled.Close, contentDescription = "Clear $label filter", tint = color, modifier = Modifier.size(14.dp))
    }
}

/** Choose one artist to filter by; null is all of them. */
@Composable
private fun ArtistPickerDialog(artists: List<Artist>, onPick: (Artist?) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = remember(artists, query) {
        val q = LibrarySearch.norm(query.trim())
        if (q.isEmpty()) artists else artists.filter { LibrarySearch.norm(it.name).contains(q) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filter by artist") },
        text = {
            Column {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Search artists") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(Modifier.fillMaxWidth().height(360.dp).padding(top = 8.dp)) {
                    item {
                        Text(
                            "All artists", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().clickable { onPick(null) }.padding(vertical = 12.dp)
                        )
                    }
                    items(shown, key = { Sorting.nameKey(it.name) }) { artist ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(artist) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ArtistPicture(artist, 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(artist.name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { RedTextButton("Cancel", onClick = onDismiss) }
    )
}

/** An artist's round picture: the cover of their first album. */
@Composable
internal fun ArtistPicture(artist: Artist, size: Dp) = Artwork(artist.coverSong, size, corner = size / 2)
