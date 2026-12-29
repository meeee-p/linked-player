package com.linkedplayer.app

import android.Manifest
import android.app.Application
import android.app.assist.AssistStructure
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.util.SparseArray
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewStructure
import android.view.WindowManager
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.session.MediaController
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.IdlingPolicies
import com.linkedplayer.app.library.Backup
import com.linkedplayer.app.library.LibraryData
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.player.StreamCache
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.ServerSync
import com.linkedplayer.app.server.StreamQuality
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.stats.PlayLog
import com.linkedplayer.app.stats.PlayStat
import com.linkedplayer.app.stats.PlayStats
import com.linkedplayer.app.ui.settings.LoginFields
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAutofillManager
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Opens the real app on a made-up phone, with a made-up library, server, links, playlists and plays,
 * goes through its screens in a fixed order and takes a picture of each. Not a test by itself:
 * tools/dev/phone-tour.py runs it before and after a change and compares the pictures.
 *
 * Each class is a tour of its own (they run side by side). A line of a tour is one stop: the
 * picture's name, then what to do before it, separated by |. A step is what to tap (its text or
 * description), or: `~X` hold X, `<` go back (or close the menu or dialog), `>X` scroll the list to its
 * item number X (or the end), `@X` tap the last X instead of the first (a page's own buttons come after its rows),
 * `:X` pause at X seconds, `=X` type X in the page's text field, `!X` jump to page X, `^turn` turn the phone
 * (the screen is made again), `^away` leave the app and come back, `^noserver` the server stops (one of its songs is cached first).
 */
class PhoneTourSongs : PhoneTour(0) {
    @Test fun tour() = tour("""
        home
        songs               Songs
        songs-end           >end
        songs-sort          Sort and filter
        songs-favorites     Favorites
        songs-search        !songs | =night
        songs-menu          !songs | More
        songs-pick          !songs | ~Glow | Polar Night | More
        songs-to-playlist   Add to playlist…
        artists             !artists
        artist              Kepler
        artist-menu         More
        albums              !albums
        album               !albums | Orbit
        album-down          >5
        album-menu          !albums | Orbit | @More options
        album-song-menu     !albums | Orbit | More options
        album-stream        !albums | City Sleeps
        album-stream-menu   @More options
        search              Search
        search-found        =or
        downloaded          !downloaded
        downloaded-songs    Songs
        smart-most          !smart/most
        smart-recent        !smart/recent
        smart-never         !smart/never
        smart-added         !smart/added
    """)
}

class PhoneTourLists : PhoneTour(1) {
    @Test fun tour() = tour("""
        playlists           Playlists
        playlist            Night Drive
        playlist-down       >10
        playlist-search     !playlist/p1 | =ne
        playlist-menu       !playlist/p1 | @More options
        playlist-song-menu  !playlist/p1 | More options
        playlist-groups     !playlist/p1 | @More options | Linked groups in this playlist
        playlist-pick       !playlist/p1 | ~Launch | Orbit III | @More
        playlist-edit       !playlist/p1 | @More options | Edit name, image and description
        playlist-missing    !playlist/p1 | >end | 1 song can't be found ›
        playlist-add        !playlist/p1 | >end | Add Music
        playlist-add-albums Albums
        playlist-delete     !playlist/p1 | Delete playlist
        playlist-empty      !playlist/p2
        playlist-new        !playlists | New playlist
        favorites           !favorites
        favorites-menu      More
        linked              !linked
        linked-down         >4
        linked-color        !linked | Change color
        linked-rename       !linked | Opening
        linked-unlink-all   !linked | Unlink All
        missing             !missing
        duplicates          !duplicates
        edit-song           !songs | More | Edit info
        edit-album          !albums | Orbit | @More options | Edit album info
        edit-artwork        !albums | Orbit | @More options | Add or change artwork
        suggest             !albums | Orbit | @More options | Suggest missing info
    """)
}

class PhoneTourTabs : PhoneTour(2) {
    @Test fun tour() = tour("""
        stats               Stats
        stats-year          Year
        stats-top           >5
        stats-habits        >20
        stats-end           >end
        stats-song          !stats | >0 | Top song
        stats-artist        !stats | >0 | Top artist
        server              Server
        server-sync         Sync
        server-history      Earlier versions
        server-streaming    !server | Streaming
        server-downloads    !server | Downloads
        server-names        File names
        server-cache        !server | Song cache
        server-cached       Songs in the cache
        server-copies       !server | Phone songs
        server-status       !server | Server status
        settings            Settings
        set-appearance      Appearance
        set-sound           !settings | Sound
        set-equalizer       Equalizer
        set-library         !settings | Library
        set-lastfm          !settings | Last.fm
        set-watch           !settings | Watch
        set-backup          !settings | Backup
        set-about           !settings | About
        set-clear           Clear debug log
    """)
}

class PhoneTourPlaying : PhoneTour(3) {
    @Test fun tour() = tour("""
        mini                !playlist/p1 | Launch | :8
        now                 @Launch
        now-menu            More
        now-sleep           < | More | Sleep timer
        now-loop            < | More | Loop from here (A–B)
        now-cast            Play on another device
        now-equalizer       < | More | Equalizer
        now-turned          < | ^turn
        now-back            ^away
        up-next             Show up next
        up-next-shuffle     ~Shuffle off
        up-next-pick        < | ~Taxi | Streetlights
        up-next-link        Link
        up-next-history     >0
        mini-songs          !songs
        now-group           !playlist/p1 | Orbit I | :8 | @Orbit I
        now-group-part      Show up next | Remove from queue | Hide up next
        now-group-moved     %2 5
        queue               !playlist/p1 | Launch | :8 | !songs | More | Add to queue | !songs | >9 | More | Play next | @Launch | Show up next
        queue-shuffled      Shuffle off
        queue-clear         Clear
        queue-undo          Undo
        queue-linked        !playlist/p1 | Orbit II | :8 | @Orbit I | Show up next
    """)
}

class PhoneTourDark : PhoneTour(4) {
    @Test fun tour() = tour("""
        dark-home
        dark-songs          Songs
        dark-album          !albums | Orbit
        dark-playlist       !playlist/p1
        dark-linked         !linked
        dark-stats          Stats
        dark-server         Server
        dark-settings       Settings
        dark-sound          Sound
        dark-now            !playlist/p1 | Launch | :8 | @Launch
    """, dark = true)
}

/** The server goes away while the app is open, with one of its songs in the song cache. */
class PhoneTourOffline : PhoneTour(6) {
    @Test fun tour() = tour("""
        offline-home        ^noserver
        offline-playlist    !playlist/p1
        offline-only        Show only these
        offline-only-down   >6
        offline-search      !playlist/p1 | =city
        offline-all         !playlist/p1 | Show all
        offline-favorites   !favorites
        offline-fav-only    Show only these
        offline-songs       !songs
        offline-server      Server
    """)
}

class PhoneTourOfflineDark : PhoneTour(7) {
    @Test fun tour() = tour("""
        offline-dark        ^noserver | !playlist/p1 | Show only these
    """, dark = true)
}

class PhoneTourNew : PhoneTour(5) {
    @Test fun tour() = tour("""
        new-home
        new-playlists       Playlists
        new-favorites       !favorites
        new-linked          !linked
        new-stats           Stats
        new-server          Server
    """, seeded = false)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class PhoneTour(number: Int) {
    @get:Rule val rule = createEmptyComposeRule()
    /** Songs "play": decoders that pass everything through, at a clock that stands still. */
    @get:Rule val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val out = File(System.getProperty("tour.out")!!).apply { mkdirs() }
    private val port = 4600 + number

    // ---- Going there ----

    private lateinit var activity: ActivityScenario<MainActivity>
    private lateinit var server: Process

    protected fun tour(stops: String, dark: Boolean = false, seeded: Boolean = true) {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        Robolectric.setupContentProvider(FakeMedia::class.java, "media")
        val net = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(net).setNetworkCapabilities(net.activeNetwork, caps)
        prefs("settings") { putString("theme", if (dark) "Dark" else "Light") }
        server = ProcessBuilder("python3", "../tools/dev/fake-server.py", System.getProperty("tour.library"), "$port")
            .redirectErrorStream(true).redirectOutput(File(out, "server-$port.log")).start()
        if (seeded) seed() else FakeMedia.empty = true
        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java), service.onBind(Intent("androidx.media3.session.MediaLibraryService")),
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            activity = scenario
            rule.mainClock.autoAdvance = false // spinners would keep it busy forever
            IdlingPolicies.setMasterPolicyTimeout(1, TimeUnit.SECONDS)
            settle(2000)
            repeat(20) { if (ServerSync.syncing || ServerSync.lastSynced == 0L && seeded) settle() }
            for (line in stops.trim().lines()) {
                val (name, steps) = (line.trim() + " ").split(Regex("\\s+"), limit = 2)
                val failed = steps.split("|").map(String::trim).filter(String::isNotEmpty).firstNotNullOfOrNull { step ->
                    runCatching { go(step) }.exceptionOrNull()?.let { step to it }
                }
                if (failed != null) println("MISSED $name at \"${failed.first}\": ${failed.second.message?.lines()?.first()}  on screen: ${runCatching { onScreen() }.getOrNull()}")
                shot(name)
            }
        }
        server.destroy()
    }

    private fun go(step: String) {
        when (step[0]) {
            '<' -> back()
            '!' -> {
                while (closeTopWindow()) settle(400)
                if (shown("Show up next") || shown("Hide up next")) { back(); settle() }
                val page = step.drop(1)
                val tab = page.takeIf { it in listOf("stats", "server", "settings") }?.replaceFirstChar(Char::uppercase)
                // Twice: to the tab, then to its first page.
                repeat(2) { tap(tab ?: "Library", last = true); settle(400) }
                if (tab == null) activity.onActivity { ViewModelProvider(it)[AppViewModel::class.java].openInLibrary(page) }
            }
            '~' -> node(step.drop(1)).performSemanticsAction(SemanticsActions.OnLongClick)
            '@' -> tap(step.drop(1), last = true)
            '>' -> rule.onAllNodes(hasScrollToIndexAction()).onLast().let { list ->
                if (step == ">end") list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) } else list.performScrollToIndex(step.drop(1).toInt())
            }
            '^' -> when (step) {
                "^turn" -> activity.recreate()
                "^noserver" -> { cacheOne(); server.destroyForcibly().waitFor(); repeat(2) { away(); settle() } } // two misses in a row
                else -> away()
            }
            ':' -> player { pause(); seekTo(step.drop(1).toLong() * 1000) }
            '%' -> step.drop(1).split(" ").map(String::toInt).let { (from, to) -> player { moveMediaItem(from, to) } }
            '=' -> rule.onAllNodes(hasSetTextAction()).onLast().performTextReplacement(step.drop(1))
            else -> tap(step)
        }
        settle()
    }

    private fun away() { activity.moveToState(Lifecycle.State.CREATED); settle(400); activity.moveToState(Lifecycle.State.RESUMED) }

    /** Streams one of the server's songs into the song cache. */
    private fun cacheOne() {
        val id = RemoteLibrary.songIdFor("al-CitySleeps-3")
        val song = DataSpec.Builder().setUri(RemoteLibrary.streamUri(app, id, StreamQuality.Original)!!).setKey(RemoteLibrary.cacheKey(id, StreamQuality.Original)).build()
        CacheWriter(StreamCache.cachedFactory(app).createDataSource(), song, null, null).cache()
    }

    private fun player(act: MediaController.() -> Unit) = activity.onActivity { a ->
        val held = MainActivity::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(a) as State<*>
        (held.value as MediaController).act()
    }

    private fun shown(text: String) = rule.onAllNodes(hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()

    private fun back() { if (!closeTopWindow()) activity.onActivity { it.onBackPressedDispatcher.onBackPressed() } }

    /** Closes the menu or dialog on top, with the back key. */
    private fun closeTopWindow(): Boolean {
        val windows = WindowInspector.getGlobalWindowViews()
        if (windows.size <= 1) return false
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) windows.last().dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
        return true
    }

    private fun node(text: String, last: Boolean = false): SemanticsNodeInteraction {
        val exact = rule.onAllNodes((hasText(text) or hasContentDescription(text)) and hasClickAction())
        val any = if (exact.fetchSemanticsNodes().isNotEmpty()) exact else rule.onAllNodes((hasText(text, substring = true) or hasContentDescription(text, substring = true)) and hasClickAction())
        return if (last) any.onLast() else any.onFirst()
    }
    private fun tap(text: String, last: Boolean = false) { node(text, last).performSemanticsAction(SemanticsActions.OnClick) }

    private fun onScreen() = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().takeLast(40).joinToString(" / ") { n ->
        (n.config.getOrNull(SemanticsProperties.Text)?.joinToString("·") ?: "") + (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("·", "[", "]") ?: "")
    }

    /** Lets [ms] of the app's own time pass, with some real time for what it does in the background. */
    private fun settle(ms: Long = 1200) {
        // A dialog with a text field in it never comes to rest here: after a moment it's as good as it gets.
        repeat((ms / 100).toInt()) { rule.mainClock.advanceTimeBy(100); runCatching { rule.waitForIdle() }.onFailure { return }; Thread.sleep(25) }
    }

    /** Every window (page, dialogs, menus) drawn over each other, like on the screen. */
    private fun shot(name: String) {
        val m = app.resources.displayMetrics
        val bitmap = Bitmap.createBitmap(m.widthPixels, m.heightPixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        for (view in WindowInspector.getGlobalWindowViews()) {
            val at = IntArray(2).also(view::getLocationOnScreen)
            val p = view.layoutParams as? WindowManager.LayoutParams
            if (p != null && p.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) canvas.drawColor((p.dimAmount * 255).toInt() shl 24)
            canvas.save(); canvas.translate(at[0].toFloat(), at[1].toFloat()); view.draw(canvas); canvas.restore()
        }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("shot $name")
    }

    // ---- What's on the phone ----

    private fun prefs(name: String, edit: android.content.SharedPreferences.Editor.() -> Unit) =
        app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().apply(edit).commit()

    /** Two of the artists are on the phone, the rest only on the server; links, playlists and plays. */
    private fun seed() {
        fun song(album: String, n: Int) = FakeMedia.songs.indexOfFirst { it.parentFile!!.name.endsWith(album) && it.name.startsWith("%02d".format(n)) } + 1L
        fun server(album: String, n: Int) = RemoteLibrary.songIdFor("al-${album.replace(" ", "")}-$n")
        fun group(id: String, ids: List<Long>, name: String? = null, color: Int? = null) =
            JSONObject().put("id", id).put("songs", JSONArray(ids)).put("name", name).put("color", color)
        val mix = (1..4).map { song("Orbit", it) } + (1..5).map { server("City Sleeps", it) } + (2..4).map { song("Late Bloom", it) } + 999_999L
        LibraryData.importLegacy(app, mapOf(
            "groups" to JSONArray(listOf(
                group("g1", listOf(song("Orbit", 2), song("Orbit", 3), song("Orbit", 4)), color = -893634),
                group("g2", listOf(song("Northern Lights", 1), song("Northern Lights", 2)), name = "Opening"),
                group("g3", listOf(server("City Sleeps", 4), server("City Sleeps", 5))),
            )).toString(),
            "favorites" to JSONArray(listOf(song("Orbit", 3), server("City Sleeps", 2), song("Northern Lights", 4))).toString(),
            "favAlbums" to "[]", "favArtists" to JSONArray(listOf("kepler")).toString(),
            "playlists" to JSONArray(listOf(
                JSONObject().put("id", "p1").put("name", "Night Drive").put("songs", JSONArray(mix)).put("description", "For the road home.").put("favorite", true)
                    .put("groups", JSONArray(listOf(group("pg1", mix.subList(9, 11), color = -10511688)))),
                JSONObject().put("id", "p2").put("name", "Empty One").put("songs", JSONArray()).put("groups", JSONArray()),
            )).toString(),
        ))
        val ids = FakeMedia.songs.indices.map { it + 1L } + (1..6).map { server("Salt & Honey", it) }
        val noon = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0) }.timeInMillis / 1000
        val plays = (0 until 400).map { PlayLog.Entry(ids[(it * it) % ids.size], noon - 3600 - it * 7919L, 25) }
        PlayLog.appendAll(app, plays.reversed())
        PlayStats.update(app) { m -> plays.groupBy { it.songId }.forEach { (id, p) -> m[id] = PlayStat(0, p.size, p.maxOf { it.startedSec }) } }
        prefs("history") { putString("entries", JSONArray(plays.take(30).reversed().map { JSONArray(listOf(it.songId, it.startedSec * 1000)) }).toString()) }
        prefs("server") { putString("url", "http://127.0.0.1:$port"); putString("user", "tour"); putString("salt", "00"); putString("token", "00") }
    }
}

/** The phone's music, as Android would list it: two artists of tools/dev/fake-library.py. */
class FakeMedia : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor {
        val c = MatrixCursor(projection!!)
        if (!empty) songs.forEachIndexed { i, f ->
            val (n, title) = f.nameWithoutExtension.split(" - ", limit = 2)
            val (year, album) = f.parentFile!!.name.split(" - ", limit = 2)
            c.addRow(projection.map { col ->
                when (col) {
                    "_id" -> i + 1L; "title" -> title; "artist", "album_artist" -> f.parentFile!!.parentFile!!.name
                    "album" -> album; "duration" -> (15 + (n.toInt() * 7 + title.length) % 16) * 1000L
                    "album_id" -> album.hashCode().toLong() and 0xffff; "year" -> if (n == "05") 0 else year.toInt(); "track" -> 1000 + n.toInt()
                    "date_added" -> 1_700_000_000L + i * 86_400; "_data" -> f.path; "genre" -> "Pop"; "mime_type" -> "audio/flac"; else -> null
                }
            })
        }
        return c
    }
    private fun fd(f: File) = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    private fun song(uri: Uri) = songs[uri.lastPathSegment!!.toInt() - 1]
    override fun openTypedAssetFile(uri: Uri, type: String, opts: Bundle?, signal: CancellationSignal?) =
        AssetFileDescriptor(fd(if (type.startsWith("image")) File(song(uri).parentFile, "cover.jpg") else song(uri)), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = fd(song(uri))
    override fun getType(uri: Uri) = "audio/flac"
    override fun insert(uri: Uri, v: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        var empty = false
        val songs: List<File> by lazy {
            listOf("Aurora Lane", "Kepler").flatMap { a -> File(System.getProperty("tour.library")!!, a).walkTopDown().filter { it.extension == "flac" }.sorted() }
        }
    }
}

/** Not pictures: whether a password manager (1Password) can fill in the login on both pages, and offers to save it only when it worked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi", shadows = [AskedToSave::class])
class PhoneTourLogin {
    @get:Rule(order = 0) val known = object : ExternalResource() {
        override fun before() = shadowOf(ApplicationProvider.getApplicationContext<Application>().packageManager)
            .addActivityIfNotPresent(ComponentName(ApplicationProvider.getApplicationContext(), ComponentActivity::class.java)).let {}
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()
    private var user by mutableStateOf("")
    private var password by mutableStateOf("")
    private var showing by mutableStateOf(true)
    private var worked = false

    private fun show() {
        rule.setContent { if (showing) Column { LoginFields(user, { user = it }, password, { password = it }) { worked } } }
        rule.waitForIdle()
        AskedToSave.answers.clear()
    }

    /** What the password manager gets to see, the way Android itself asks for it: each field's hint, inner type and id. */
    private fun seen(): Map<String, AssistStructure.ViewNode> {
        fun <T> make(c: Class<T>) = c.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val root = make(AssistStructure.ViewNode::class.java)
        val builder = Class.forName("android.app.assist.AssistStructure\$ViewNodeBuilder").declaredConstructors.single { it.parameterCount == 3 }
            .apply { isAccessible = true }.newInstance(make(AssistStructure::class.java), root, false) as ViewStructure
        screen().onProvideAutofillVirtualStructure(builder, 0)
        val found = mutableMapOf<String, AssistStructure.ViewNode>()
        fun walk(n: AssistStructure.ViewNode) { n.autofillHints?.forEach { found[it] = n }; for (i in 0 until n.childCount) walk(n.getChildAt(i)) }
        return found.also { walk(root) }
    }

    private fun screen(): View {
        fun find(v: View): View? = if (v.javaClass.simpleName == "AndroidComposeView") v
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(rule.activity.window.decorView)!!
    }

    @Test fun fillsInBoth() {
        show()
        val fields = seen()
        assertEquals(setOf("username", "password"), fields.keys)
        assertEquals(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, fields.getValue("password").inputType)
        val sent = SparseArray<AutofillValue>()
        sent.put(fields.getValue("username").id, AutofillValue.forText("rosie")); sent.put(fields.getValue("password").id, AutofillValue.forText("made up"))
        rule.runOnUiThread { screen().autofill(sent) }
        rule.waitForIdle()
        assertEquals("rosie" to "made up", user to password)
    }

    @Test fun leavingDoesntSave() {
        show(); showing = false; rule.waitForIdle()
        assertEquals("cancel", AskedToSave.answers.first()) // after this there's nothing left to save
    }

    @Test fun signingInSaves() {
        show(); user = "rosie"; password = "made up"; rule.waitForIdle()
        worked = true; showing = false; rule.waitForIdle()
        assertEquals(listOf("commit"), AskedToSave.answers)
    }
}

/** Writes down what Android's side of the password manager is told. */
@Implements(AutofillManager::class)
class AskedToSave : ShadowAutofillManager() {
    @Implementation fun commit() { answers += "commit" }
    @Implementation fun cancel() { answers += "cancel" }
    companion object { val answers = mutableListOf<String>() }
}
