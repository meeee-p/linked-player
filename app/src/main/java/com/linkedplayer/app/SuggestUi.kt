package com.linkedplayer.app

import com.linkedplayer.shared.songCount
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Suggested values for missing tags, from the rest of the album, the file name and folders, and
 * (on request) MusicBrainz. Everything starts ticked; untick what's wrong, then save.
 * [scope] is "all" or "album:<id>".
 */
@Composable
internal fun SuggestPage(vm: AppViewModel, nav: LibraryNav, scope: String) {
    val ctx = LocalContext.current
    val coroutines = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val albumsById = remember(vm.albums) { vm.albums.associateBy { it.id } }
    val oneAlbum = scope.removePrefix("album:").toLongOrNull()?.takeIf { scope.startsWith("album:") }

    // Only songs on the phone: server songs are fixed on the server.
    val songs = remember(vm.songs, scope) {
        val base = if (oneAlbum != null) albumsById[oneAlbum]?.songs.orEmpty() else Sorting.sortSongs(vm.songs, SongSort.Artist)
        base.filter { !RemoteLibrary.isRemote(it.id) }
    }
    val needy = remember(songs) { songs.filter { TagSuggest.missing(it).isNotEmpty() } }

    // Albums without cover art (checked once, in the background).
    var noArt by remember { mutableStateOf<Set<Long>>(emptySet()) }
    LaunchedEffect(songs) {
        noArt = withContext(Dispatchers.IO) {
            songs.groupBy { it.albumId }.filter { (_, list) ->
                runCatching { ArtLoader.load(ctx, list.first().id, 96) == null }.getOrDefault(false)
            }.keys
        }
    }

    // 1 + 2: instant, offline.
    var local by remember { mutableStateOf<Map<Long, Pair<Map<InfoField, String>, Map<InfoField, String>>>?>(null) }
    LaunchedEffect(needy) {
        local = withContext(Dispatchers.Default) {
            needy.associate { it.id to (TagSuggest.fromAlbum(it, albumsById[it.albumId]) to TagSuggest.fromPath(it)) }
        }
    }

    // 3: MusicBrainz, when asked.
    var mb by remember { mutableStateOf<Map<Long, Map<InfoField, String>>>(emptyMap()) }
    var mbArt by remember { mutableStateOf<Map<Long, PreparedArt>>(emptyMap()) }
    var mbProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var mbRunning by remember { mutableStateOf(false) }
    var mbNote by remember { mutableStateOf<String?>(null) }

    fun lookUp() {
        if (mbRunning) return
        mbRunning = true
        mbNote = null
        coroutines.launch {
            val albumIds = (needy.map { it.albumId } + noArt).distinct()
            var failed = 0
            var matched = 0
            albumIds.forEachIndexed { i, albumId ->
                mbProgress = i to albumIds.size
                val album = albumsById[albumId] ?: return@forEachIndexed
                val albumNeedy = album.songs.filter { s -> needy.any { it.id == s.id } }
                try {
                    withContext(Dispatchers.IO) {
                        val known = album.title != UNKNOWN_ALBUM && album.title.isNotBlank()
                        if (known) {
                            val release = TagSuggest.findRelease(album.title, album.artist, album.songs.size) ?: return@withContext
                            matched++
                            val tracks = TagSuggest.match(album.songs, release)
                            val found = albumNeedy.associate { it.id to TagSuggest.fromMusicBrainz(it, release, tracks[it.id]) }
                            withContext(Dispatchers.Main) { mb = mb + found }
                            if (albumId in noArt && release.hasFrontArt) {
                                TagSuggest.coverArt(release.id)?.let { prepareArt(it) }?.let { art ->
                                    withContext(Dispatchers.Main) { mbArt = mbArt + (albumId to art) }
                                }
                            }
                        } else {
                            // No album name: look each song up on its own.
                            for (s in albumNeedy) {
                                if (InfoField.Title in TagSuggest.missing(s)) continue
                                val (release, track) = TagSuggest.findSong(s.title, s.artist) ?: continue
                                matched++
                                val found = TagSuggest.fromMusicBrainz(s, release, track)
                                withContext(Dispatchers.Main) { mb = mb + (s.id to found) }
                            }
                        }
                    }
                } catch (e: Exception) {
                    failed++
                }
            }
            mbProgress = albumIds.size to albumIds.size
            mbRunning = false
            mbNote = when {
                albumIds.isEmpty() -> "Nothing to look up."
                failed == albumIds.size -> "Couldn't reach MusicBrainz. Check your internet connection."
                matched == 0 -> "MusicBrainz didn't find these albums."
                failed > 0 -> "Done. $failed couldn't be looked up."
                else -> "Done."
            }
        }
    }
    // A single album: look it up straight away.
    LaunchedEffect(local) { if (oneAlbum != null && local != null && mbProgress == null) lookUp() }

    val combined = remember(local, mb) {
        val l = local ?: return@remember emptyMap()
        needy.mapNotNull { s ->
            val (album, path) = l[s.id] ?: return@mapNotNull null
            val c = TagSuggest.combine(album, path, mb[s.id].orEmpty())
            if (c.isEmpty()) null else s.id to c
        }.toMap()
    }
    val unticked = remember { mutableStateMapOf<String, Boolean>() }
    fun ticked(key: String) = unticked[key] != true
    fun toggle(key: String) { unticked[key] = ticked(key) }

    val groups = remember(combined, mbArt) {
        (needy.filter { it.id in combined } + songs.filter { it.albumId in mbArt })
            .distinctBy { it.id }.groupBy { it.albumId }.toList()
    }
    val selectedCount = combined.entries.sumOf { (id, f) -> f.keys.count { ticked("$id:${it.name}") } } +
        mbArt.keys.count { ticked("art:$it") }

    fun save() {
        val edits = LinkedHashMap<Long, TagEdit>()
        val byId = songs.associateBy { it.id }
        for ((id, fields) in combined) {
            fun v(f: InfoField) = fields[f]?.takeIf { ticked("$id:${f.name}") }?.value
            val e = TagEdit(
                title = v(InfoField.Title), artist = v(InfoField.Artist), album = v(InfoField.Album),
                albumArtist = v(InfoField.AlbumArtist), year = v(InfoField.Year), track = v(InfoField.Track),
                genre = v(InfoField.Genre),
            )
            if (e != TagEdit()) edits[id] = e
        }
        for ((albumId, art) in mbArt) {
            if (!ticked("art:$albumId")) continue
            for (s in albumsById[albumId]?.songs.orEmpty().filter { !RemoteLibrary.isRemote(it.id) }) {
                edits[s.id] = (edits[s.id] ?: TagEdit()).copy(artwork = art.jpeg, artworkWidth = art.width, artworkHeight = art.height)
            }
        }
        val list = edits.mapNotNull { (id, e) -> byId[id]?.let { it to e } ?: albumsById.values.flatMap { a -> a.songs }.firstOrNull { it.id == id }?.let { it to e } }
        if (list.isNotEmpty()) {
            nav.saveTags(list)
            nav.back()
        }
    }

    // The Save button stays above the bars, so this page doesn't scroll behind them.
    GlassPage(bar = { BackBar(nav, "Suggest Info", listState.firstVisibleItemIndex > 0) }, under = false) {
    Column(Modifier.fillMaxSize().padding(LocalBars.current)) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            item {
                Column {
                    LargeTitle("Suggest Info")
                    Text(
                        "Fills in missing tags from the rest of the album and from file and folder names. " +
                            "Untick anything that looks wrong, then save. Your files only change when you save.",
                        fontSize = 14.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text("MusicBrainz", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Look albums up in the free MusicBrainz database for years, genres, track numbers, " +
                                    "album artists and missing covers. About a second per album.",
                                fontSize = 13.sp, color = Secondary
                            )
                            val p = mbProgress
                            if (mbRunning && p != null) {
                                Spacer(Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { if (p.second == 0) 0f else p.first.toFloat() / p.second },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text("Looking up ${p.first + 1} of ${p.second}…", fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp))
                            } else {
                                Spacer(Modifier.height(8.dp))
                                PillButton(
                                    if (mbProgress == null) "Look up on MusicBrainz" else "Look up again",
                                    Icons.Filled.TravelExplore, Modifier.fillMaxWidth(),
                                    enabled = local != null && (needy.isNotEmpty() || noArt.isNotEmpty())
                                ) { lookUp() }
                            }
                            mbNote?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp)) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    when {
                        local == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        needy.isEmpty() && mbArt.isEmpty() -> Text(
                            "Every song here has its tags filled in.",
                            color = Secondary, modifier = Modifier.padding(20.dp)
                        )
                        combined.isEmpty() && mbArt.isEmpty() -> Text(
                            "No suggestions yet for ${songCount(needy.size)} with missing info." +
                                if (mbProgress == null) " Try looking them up on MusicBrainz." else "",
                            color = Secondary, modifier = Modifier.padding(20.dp)
                        )
                        else -> Text(
                            (if (combined.size == 1) "1 song has suggestions" else "${combined.size} songs have suggestions") +
                                (needy.size - combined.size).let { if (it > 0) " · $it still without" else "" },
                            fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            for ((albumId, groupSongs) in groups) {
                val album = albumsById[albumId]
                item(key = "a$albumId") {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Artwork(groupSongs.first().id, 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(album?.title ?: UNKNOWN_ALBUM, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(album?.artist ?: "", fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                mbArt[albumId]?.let { art ->
                    item(key = "art$albumId") {
                        Row(
                            Modifier.fillMaxWidth().clickable { toggle("art:$albumId") }.padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = ticked("art:$albumId"), onCheckedChange = { toggle("art:$albumId") })
                            art.preview?.let {
                                Image(it, "Suggested cover", Modifier.size(64.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("Cover art", fontSize = 15.sp)
                                Text("from the Cover Art Archive (MusicBrainz)", fontSize = 12.sp, color = Secondary)
                            }
                        }
                    }
                }
                items(groupSongs.filter { it.id in combined }, key = { "s${it.id}" }) { song ->
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                        Text(song.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 12.dp, top = 6.dp))
                        combined[song.id].orEmpty().forEach { (field, suggested) ->
                            val key = "${song.id}:${field.name}"
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { toggle(key) },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = ticked(key), onCheckedChange = { toggle(key) })
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "${field.label}: ${suggested.value}", fontSize = 15.sp,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis
                                    )
                                    Text(suggested.source.label, fontSize = 12.sp, color = Secondary)
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
        Surface(color = MaterialTheme.colorScheme.background) {
            Button(
                onClick = { save() },
                enabled = selectedCount > 0 && !vm.savingTags,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(50.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
            ) {
                Icon(Icons.Filled.AutoFixHigh, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (selectedCount == 1) "Save 1 change" else "Save $selectedCount changes", fontWeight = FontWeight.SemiBold)
            }
        }
    }
    }
}
