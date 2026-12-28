package com.linkedplayer.app.player

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.linkedplayer.app.library.LibraryData
import com.linkedplayer.shared.DebugLog

/** Answers what is asked of the player from outside the app: Android Auto, voice, headphones and the system's media controls. */
@OptIn(UnstableApi::class)
internal class SessionCallback(
    private val library: AutoLibrary,
    private val sources: SongSources,
    private val queue: QueueKeeper,
    private val work: ListeningExecutorService,
) : MediaLibrarySession.Callback {
    private val main = Handler(Looper.getMainLooper())

    /** "Resume" from the system media controls or a headset after the app was closed. */
    override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo): ListenableFuture<MediaItemsWithStartPosition> =
        work.submit<MediaItemsWithStartPosition> { queue.savedItems() ?: throw IllegalStateException("Nothing to resume") }

    /** Items from the app arrive without their address, and ones from Auto ("play:album:12|345") without what song they are. */
    private fun playable(item: MediaItem): MediaItem {
        val song = if (item.mediaId.startsWith("play:")) item.mediaId.substringAfterLast('|').toLongOrNull()?.let(library::song) else null
        return sources.resolve(song?.toMediaItem() ?: item)
    }

    override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
        Futures.immediateFuture(mediaItems.map(::playable).toMutableList())

    /**
     * Picking a song in Android Auto plays the whole list it's in, starting there; "Shuffle"
     * items and voice requests ("play Radiohead") are expanded here too.
     */
    override fun onSetMediaItems(
        mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> {
        val single = mediaItems.singleOrNull()
        val spoken = single?.requestMetadata?.searchQuery
        val picked = single?.mediaId?.takeIf { it.startsWith("play:") || it.startsWith("shuffle:") }
        // Songs in the Queue stay, whatever is started; right after the app started they may not be back yet.
        val waiting = queue.notBackYet
        if (picked == null && spoken == null && !waiting) return Futures.immediateFuture(MediaItemsWithStartPosition(mediaItems.map(::playable), startIndex, startPositionMs))
        val here = mediaSession.player.queuedByHand
        return work.submit<MediaItemsWithStartPosition> {
            val queued = if (waiting) queue.savedByHand() else here
            if (picked == null && spoken == null) {
                val items = mediaItems.map(::playable)
                return@submit MediaItemsWithStartPosition(withQueue(items, startIndex.coerceAtLeast(0), queued), startIndex, startPositionMs)
            }
            val list = if (picked != null) library.expand(picked) else library.forVoice(spoken.orEmpty())
            main.post {
                QueueShuffle.reset()
                list?.queuedAs?.let(QueueShuffle::markShuffled)
                QueueShuffle.fromPlaylist(list?.playlistId)
            }
            val start = list?.start ?: 0
            val links = LibraryData.links(list?.playlistId).map { it.songIds }
            MediaItemsWithStartPosition(withQueue(list?.songs.orEmpty().map { sources.resolve(it.toMediaItem()) }, start, queued, links), start, C.TIME_UNSET)
        }
    }

    /**
     * The car is connecting. Answered right away, never from [work]: Media3 (1.11) keeps the main thread waiting for this
     * and needs that same thread to take in a later answer, so the app froze for good. What the car asks for next waits
     * for the library, as [work] does one thing at a time.
     */
    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        work.execute { runCatching { library.refresh() }.onFailure { DebugLog.warn("auto", "Couldn't load the library for ${browser.packageName}", it) } }
        return Futures.immediateFuture(LibraryResult.ofItem(library.root(), LibraryParams.Builder().setExtras(AutoLibrary.rootExtras()).build()))
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = work.submit<LibraryResult<ImmutableList<MediaItem>>> {
        val all = library.children(parentId)
        if (all == null) LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        else LibraryResult.ofItemList(pageOf(all, page, pageSize), params)
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = work.submit<LibraryResult<MediaItem>> {
        val item = library.item(mediaId)
        if (item == null) LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) else LibraryResult.ofItem(item, null)
    }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = work.submit<LibraryResult<Void>> {
        val count = library.search(query).size
        main.post { session.notifySearchResultChanged(browser, query, count, params) }
        LibraryResult.ofVoid()
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = work.submit<LibraryResult<ImmutableList<MediaItem>>> {
        LibraryResult.ofItemList(pageOf(library.searchItems(query), page, pageSize), params)
    }

    private fun pageOf(all: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
        if (pageSize <= 0 || pageSize == Int.MAX_VALUE) return all
        val from = (page.toLong() * pageSize).coerceAtMost(all.size.toLong()).toInt()
        return all.subList(from, minOf(all.size, from + pageSize))
    }
}
