package com.linkedplayer.app

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.media.browse.MediaBrowser
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.player.addByHand
import com.linkedplayer.app.player.byHand
import com.linkedplayer.app.player.items
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Not pictures: connects to the app the way Android Auto does (Android's own MediaBrowser), then browses, plays and asks by
 * voice. The app and the "car" share the main thread here, as the service does with the app on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneTourAuto {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) {
            assertTrue("Android Auto got no answer: $what", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test fun car() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        Robolectric.setupContentProvider(FakeMedia::class.java, "media")
        val name = ComponentName(app, PlaybackService::class.java)
        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.onBind(Intent("android.media.browse.MediaBrowserService")))

        var connected: Boolean? = null
        var froze = false
        val main = Thread.currentThread()
        thread(isDaemon = true) { Thread.sleep(20_000); if (connected == null) { froze = true; main.interrupt() } }
        val browser = MediaBrowser(app, name, object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() { connected = true }
            override fun onConnectionFailed() { connected = false }
        }, null)
        browser.connect()
        waitFor("connecting") { connected != null }
        assertEquals("The app froze when the car connected", false, froze)
        assertEquals(true, connected)

        fun inside(id: String): List<MediaBrowser.MediaItem> {
            var got: List<MediaBrowser.MediaItem>? = null
            browser.subscribe(id, object : MediaBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) { got = children }
            })
            waitFor("what's in $id") { got != null }
            println("auto $id: ${got!!.size} ${got!!.take(4).map { it.description.title }}")
            return got!!
        }
        val tabs = inside(browser.root)
        assertEquals(listOf("Playlists", "Albums", "Artists", "Songs"), tabs.map { it.description.title })
        tabs.forEach { assertTrue("${it.description.title} is empty", inside(it.mediaId!!).isNotEmpty()) }

        val songs = inside(inside("tab:albums").first().mediaId!!)
        assertEquals("Shuffle", songs[0].description.title)
        // Robolectric's stand-in for Android's own remote control does nothing, so picking goes over Media3's: it asks the same of the app.
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.onBind(Intent("androidx.media3.session.MediaLibraryService")))
        val connecting = MediaController.Builder(app, SessionToken(app, name)).buildAsync()
        waitFor("the player") { connecting.isDone }
        val car = connecting.get()
        fun play(item: MediaItem) { car.setMediaItem(item); car.prepare(); car.play() }
        play(MediaItem.Builder().setMediaId(songs[2].mediaId!!).build())
        waitFor("playing a song") { car.mediaItemCount > 1 }
        assertEquals("The whole album is queued", songs.drop(1).map { it.description.title }, (0 until car.mediaItemCount).map { car.getMediaItemAt(it).mediaMetadata.title })
        assertEquals(songs[2].description.title, car.mediaMetadata.title)
        assertTrue(car.playWhenReady)

        // The Queue, in the real player: it stays right after the playing song, wherever you go.
        fun next() = car.items.drop(car.currentMediaItemIndex + 1).map { it.mediaMetadata.title.toString() to it.byHand }
        fun song(id: Long, title: String) = Song(id, title, "By hand", "", 20_000)
        val album = car.items.map { it.mediaMetadata.title.toString() to false }
        val hand = listOf("One" to true, "Two" to true)
        car.addByHand(listOf(song(9, "Two")), next = false)
        car.addByHand(listOf(song(8, "One")), next = true)
        waitFor("the Queue") { next() == hand + album.drop(2) }
        car.seekTo(car.mediaItemCount - 1, 0)
        waitFor("jumping past the Queue") { car.mediaMetadata.title == album.last().first && next() == hand }
        car.seekToPreviousMediaItem()
        waitFor("going back") { next() == hand + album.last() }
        car.repeatMode = Player.REPEAT_MODE_ALL
        repeat(3) { car.seekToNextMediaItem() }
        waitFor("the last song") { car.mediaMetadata.title == album.last().first && next().isEmpty() }
        car.seekToNextMediaItem()
        waitFor("around again without the Queue") { car.items.map { it.mediaMetadata.title.toString() to it.byHand } == album }
        // With two songs, Next after the last one is around again too; Previous goes back.
        car.removeMediaItems(1, car.mediaItemCount)
        car.addByHand(listOf(song(8, "One")), next = true)
        car.seekToNextMediaItem()
        waitFor("the one in the Queue") { car.mediaMetadata.title == "One" }
        car.seekToPreviousMediaItem()
        waitFor("back again") { car.mediaMetadata.title == album[0].first && next() == hand.take(1) }
        car.seekToNextMediaItem()
        car.seekToNextMediaItem()
        waitFor("around again with one song") { car.mediaItemCount == 1 && car.mediaMetadata.title == album[0].first }
        car.repeatMode = Player.REPEAT_MODE_OFF
        car.addByHand(listOf(song(8, "One"), song(9, "Two")), next = true)
        println("auto queue")

        play(MediaItem.Builder().setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery("Kepler").build()).build())
        waitFor("a voice request") { car.mediaMetadata.artist == "Kepler" }
        waitFor("the Queue after the new song") { next().take(3).map { it.second } == listOf(true, true, false) }
        println("auto played")
        car.release()
    }
}
