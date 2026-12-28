package com.linkedplayer.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.session.MediaController
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.LinkGroup
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.state.AppViewModel

/**
 * The shuffle button in Up Next. Shuffling rearranges the rest of Continue Playing (keeping linked songs
 * together, and spreading artists out for smart shuffle); turning it off puts the rest back in the
 * order it was started in. The Queue (songs added by hand) stays as it is.
 */
object QueueShuffle {
    var on by mutableStateOf(false)
        private set
    /** Bumped whenever the queue is rearranged here, so the Up Next list reloads. */
    var version by mutableIntStateOf(0)
        private set
    /** Song ids in the order they were queued, before shuffling. */
    private var original: List<String> = emptyList()
    /** The playlist the queue was started from, so its own links count when reshuffling. */
    var playlistId by mutableStateOf<String?>(null)
        private set

    /** The queue was started from [id]'s playlist (call after playList, which clears it). */
    fun fromPlaylist(id: String?) {
        playlistId = id
    }

    /** For saving with the queue: whether shuffle is on, and the order to go back to. */
    fun snapshot(): Pair<Boolean, List<String>> = on to original

    /** Puts back a saved shuffle state (after a restart). */
    fun restore(isOn: Boolean, order: List<String>) {
        on = isOn
        original = order
        version++
    }

    /** A new queue was started in its own order. */
    fun reset() {
        on = false
        original = emptyList()
        playlistId = null
    }

    /** A new queue was started already shuffled from [songs]. */
    fun markShuffled(songs: List<Song>) {
        on = true
        original = songs.map { it.id.toString() }
    }

    /** Shuffles (or reshuffles) Continue Playing after the current song. */
    fun shuffle(vm: AppViewModel, controller: MediaController?, smart: Boolean) {
        val c = controller ?: return
        if (!on) original = c.items.filter { !it.byHand }.map { it.mediaId }
        val upcoming = upcoming(vm, c) ?: run { on = true; vm.settings.smartShuffle = smart; return }
        val playlist = vm.lists.queuePlaylist
        // The rest of the playing song's linked group stays right after it, in order; only the
        // songs after that are shuffled (still keeping their own groups together).
        val currentId = c.currentMediaItem?.mediaId?.toLongOrNull()?.let(Dedup::canonical)
        replaceUpcoming(c, QueueOrder.plan(currentId, upcoming, vm.lists.allGroups(playlist?.id)) { vm.linkedShuffle(it, smart = smart, playlist = playlist) })
        on = true
        vm.showSnack(if (smart) "Smart shuffle on" else "Shuffle on")
    }

    /** Puts Continue Playing after the current song back in the order it was started in. */
    fun turnOff(vm: AppViewModel, controller: MediaController?) {
        val c = controller ?: return
        val upcoming = upcoming(vm, c)
        if (upcoming != null) replaceUpcoming(c, QueueOrder.queuedOrder(upcoming, original))
        on = false
        vm.showSnack("Shuffle off: back to the original order")
    }

    /** The songs of Continue Playing after the current one, or null if they can't all be matched to the library. */
    private fun upcoming(vm: AppViewModel, c: MediaController): List<Song>? {
        val ids = c.items.drop(c.currentMediaItemIndex + 1).filter { !it.byHand }.map { it.mediaId }
        val songs = ids.mapNotNull { it.toLongOrNull()?.let(vm::songById) }
        return songs.takeIf { it.size == ids.size && it.size >= 2 }
    }

    private fun replaceUpcoming(c: MediaController, songs: List<Song>) {
        val first = c.currentMediaItemIndex + 1
        val current = listOfNotNull(c.currentMediaItem)
        val after = withQueue(current + songs.map { it.toMediaItem() }, 0, c.queuedByHand).drop(current.size)
        c.removeMediaItems(first, c.mediaItemCount)
        c.addMediaItems(after)
        version++
    }
}

/** How Up Next is reordered by the shuffle button. Pure, no state, so it can be unit tested. */
object QueueOrder {
    /**
     * The new order of the songs after the playing one: the rest of the playing song's linked
     * group first, in order, then everything else through [shuffle]. Pure (unit tested).
     */
    fun plan(currentId: Long?, upcoming: List<Song>, groups: List<LinkGroup>, shuffle: (List<Song>) -> List<Song>): List<Song> {
        val group = currentId?.let { id -> groups.firstOrNull { id in it.songIds } }
        val upcomingById = upcoming.associateBy { it.id }
        val keep = group?.songIds?.dropWhile { it != currentId }?.drop(1)?.mapNotNull { upcomingById[it] }.orEmpty()
        val keepIds = keep.map { it.id }.toSet()
        return keep + shuffle(upcoming.filter { it.id !in keepIds })
    }

    /**
     * [upcoming] put back in the order of [original] (media ids as queued). Ids go through
     * [Dedup.canonical], since a server song may since be shown as its phone copy. Songs that
     * weren't in the original queue go last. Pure (unit tested).
     */
    fun queuedOrder(upcoming: List<Song>, original: List<String>, canonical: (Long) -> Long = Dedup::canonical): List<Song> {
        val rank = HashMap<Long, Int>()
        original.forEachIndexed { i, id -> id.toLongOrNull()?.let { rank.putIfAbsent(canonical(it), i) } }
        return upcoming.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
    }
}
