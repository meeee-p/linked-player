package com.linkedplayer.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A playlist's songs that can't be found (deleted, moved or retagged): what each was, as far as
 * anything still says, with Remove, and Replace when the library has a song by that name. Same as
 * the Windows app's list (2.2.0) and the iPhone's.
 */
object MissingSongs {
    data class Missing(
        val id: Long,
        val name: Triple<String, String, String>? = null,
        val plays: Int = 0,
        val lastPlaySec: Long = 0,
        val replace: Song? = null,
    )

    /** The playlist's song ids that aren't in the library. */
    fun ids(vm: AppViewModel, playlist: Playlist): List<Long> =
        playlist.songIds.distinct().filter { vm.songById(it) == null }

    /**
     * Names for [ids]: a play of the song here matched to the scrobble sent for it (within 5 s, as
     * Stats joins them), then the server for ids it may still know (up to 200). Blocks.
     */
    fun lookUp(context: android.content.Context, ids: List<Long>): Map<Long, Missing> {
        val log = PlayLog.read(context).filter { it.songId in ids.toSet() }
        val history = ScrobbleHistory.read(context).sortedBy { it.time }
        val times = history.map { it.time }
        val out = HashMap<Long, Missing>()
        for (id in ids) {
            val starts = log.filter { it.songId == id }.map { it.startedSec }
            var name: Triple<String, String, String>? = null
            for (t in starts) {
                // The first scrobble at or after t - 5 s; it's this play's if within 5 s of it.
                val i = times.binarySearch(t - 5).let { if (it < 0) -it - 1 else it }
                val h = history.getOrNull(i)?.takeIf { it.time <= t + 5 } ?: continue
                name = Triple(h.title, h.artist, h.album)
                break
            }
            out[id] = Missing(id, name, starts.size, starts.maxOrNull() ?: 0)
        }
        var asked = 0
        for (id in ids) {
            if (out[id]?.name != null || asked >= 200) continue
            val serverId = RemoteLibrary.serverIdEverSeen(context, id) ?: continue
            asked++
            RemoteLibrary.server(context)?.songName(serverId)?.let { out[id] = out[id]!!.copy(name = it) }
        }
        return out
    }

    /** A library song with the same title and artist (a file that was retagged or moved). */
    fun replacement(vm: AppViewModel, name: Triple<String, String, String>?): Song? {
        val (title, artist) = name ?: return null
        val t = Dedup.matchKey(title)
        val a = Dedup.matchKey(artist)
        return vm.songs.firstOrNull { s ->
            Dedup.matchKey(s.title) == t && (Dedup.matchKey(s.artist) == a || Dedup.matchKey(s.albumArtist) == a)
        }
    }
}

@Composable
internal fun MissingSongsDialog(vm: AppViewModel, playlist: Playlist, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val current = vm.lists.playlists.firstOrNull { it.id == playlist.id } ?: playlist
    val ids = remember(current.songIds, vm.songs) { MissingSongs.ids(vm, current) }
    val names by produceState<Map<Long, MissingSongs.Missing>?>(null, ids.toSet()) {
        value = withContext(Dispatchers.IO) { MissingSongs.lookUp(ctx, ids) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Can't Be Found") },
        text = {
            Column {
                Text(
                    if (ids.isEmpty()) "Every song in this playlist can be found now."
                    else "Songs that were deleted, moved or retagged on your server or this phone. Their names come from the server " +
                        "(if it still remembers them) or your Last.fm history. Replace swaps in the library's copy; Remove takes them " +
                        "out of the playlist on every device.",
                    fontSize = 13.sp, color = Secondary,
                )
                if (names == null && ids.isNotEmpty()) {
                    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Looking up names…", fontSize = 13.sp, color = Secondary)
                    }
                }
                LazyColumn(Modifier.padding(top = 8.dp).heightIn(max = 420.dp)) {
                    items(ids, key = { it }) { id ->
                        val m = names?.get(id) ?: MissingSongs.Missing(id)
                        val replace = remember(m.name, vm.songs) { MissingSongs.replacement(vm, m.name) }
                        MissingRow(m, replace, onRemove = { vm.lists.removeFromPlaylist(current.id, listOf(id)) }) {
                            replace?.let { vm.lists.replaceInPlaylist(current.id, id, it.id) }
                        }
                    }
                }
            }
        },
        confirmButton = { RedTextButton("Done", onClick = onDismiss) },
        dismissButton = if (ids.size > 1) {
            { RedTextButton("Remove All") { vm.lists.removeFromPlaylist(current.id, ids); onDismiss() } }
        } else null,
    )
}

@Composable
private fun MissingRow(m: MissingSongs.Missing, replace: Song?, onRemove: () -> Unit, onReplace: () -> Unit) {
    val (title, sub0) = m.name?.let { (t, ar, al) -> t to listOf(ar, al).filter { it.isNotBlank() }.joinToString(" · ") }
        ?: ("Unknown song" to if (RemoteLibrary.isRemote(m.id)) "No longer on your server" else "No longer on this phone")
    var sub = sub0
    if (m.plays > 0) {
        val played = if (m.plays == 1) "played once" else "played ${m.plays} times"
        val last = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(m.lastPlaySec * 1000))
        sub = listOf(sub, "$played, last $last").filter { it.isNotBlank() }.joinToString(" · ")
    }
    if (replace != null) sub = "In your library: ${replace.album} · $sub"
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, fontSize = 12.sp, color = Secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (replace != null) TextButton(onClick = onReplace) { Text("Replace", fontSize = 13.sp) }
        TextButton(onClick = onRemove) { Text("Remove", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
    }
}
