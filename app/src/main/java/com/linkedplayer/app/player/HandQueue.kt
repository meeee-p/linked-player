package com.linkedplayer.app.player

import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.LibraryData
import com.linkedplayer.app.library.Song
import com.linkedplayer.shared.HandQueue

/*
 * The Queue (songs added by hand) and Continue Playing in the player's one list: the songs of the Queue carry a mark.
 * Where they go is worked out in :core ([HandQueue]).
 */

private const val BY_HAND = "byHand"

/** Whether this song was added with Play next or Add to queue. */
val MediaItem.byHand: Boolean get() = mediaMetadata.extras?.getBoolean(BY_HAND) == true

/** The same song, in the Queue or not. */
fun MediaItem.byHand(on: Boolean): MediaItem = if (on == byHand) this else
    buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply { putBoolean(BY_HAND, on) }).build()).build()

internal val Player.items: List<MediaItem> get() = (0 until mediaItemCount).map(::getMediaItemAt)

/** The songs of the Queue still to come. */
internal val Player.queuedByHand: List<MediaItem>
    get() = items.drop(currentMediaItemIndex + 1).filter { it.byHand }

/** How many songs after the playing one it takes to get to the end of the Queue. */
internal val Player.handQueueEnd: Int
    get() = HandQueue.parts(items.map { it.byHand }, currentMediaItemIndex).let { it.lead + it.queued }

private val MediaItem.songId: Long? get() = mediaId.toLongOrNull()?.let(Dedup::canonical)

/** The linked group of [item] in the list that plays (its playlist's own links first), or nothing. */
private fun groupOf(item: MediaItem?, groups: List<List<Long>>? = null): List<Long?> {
    val id = item?.songId ?: return emptyList()
    return (groups ?: LibraryData.links(QueueShuffle.playlistId).map { it.songIds }).asSequence().map { it.map(Dedup::canonical) }.firstOrNull { id in it }.orEmpty()
}

/** Puts [songs] in the Queue: at its start ([next]) or its end. */
internal fun Player.addByHand(songs: List<Song>, next: Boolean) = putInQueue(songs.map { it.toMediaItem().byHand(true) }, next)

/** The same with songs of the player, which carry the mark already. */
internal fun Player.putInQueue(songs: List<MediaItem>, next: Boolean) {
    val now = items
    addMediaItems(HandQueue.place(now.map { it.songId }, now.map { it.byHand }, currentMediaItemIndex, groupOf(currentMediaItem), next), songs)
}

/** [list], to be played from [start], with the [queue] after its first song (and that song's linked group, in [groups]). */
internal fun withQueue(list: List<MediaItem>, start: Int, queue: List<MediaItem>, groups: List<List<Long>>? = null): List<MediaItem> {
    if (queue.isEmpty() || list.isEmpty()) return list
    val at = HandQueue.place(list.map { it.songId }, list.map { it.byHand }, start, groupOf(list.getOrNull(start), groups), next = true)
    return list.take(at) + queue + list.drop(at)
}

/**
 * Keeps the Queue right after the playing song (and its linked group) in [player]: jumping to a song further on doesn't skip
 * it, going back doesn't put songs before it, and starting over with Repeat all doesn't play it again. [events]: the
 * player that says when another song starts.
 */
internal class QueueOrderKeeper(private val player: SessionPlayer, events: Player) : Player.Listener {
    init { events.addListener(this) }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        val (from, to) = oldPosition.mediaItemIndex to newPosition.mediaItemIndex
        if (from == to || reason != Player.DISCONTINUITY_REASON_SEEK && reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return
        val now = player.items
        if (now.none { it.byHand } || player.currentMediaItemIndex != to) return
        val auto = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        if (to == 0 && from == now.lastIndex && player.repeatMode == Player.REPEAT_MODE_ALL && (auto || player.goingOn)) {
            // Around again: the Queue has been played.
            for (i in now.lastIndex downTo 1) if (now[i].byHand) player.removeMediaItem(i)
            return
        }
        for (m in HandQueue.moves(now.map { it.songId }, now.map { it.byHand }, from, to, groupOf(now[to]))) player.moveMediaItems(m.from, m.until, m.to)
    }
}
