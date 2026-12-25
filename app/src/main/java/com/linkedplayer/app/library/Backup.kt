package com.linkedplayer.app.library

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import androidx.core.content.edit
import com.linkedplayer.app.BuildConfig
import com.linkedplayer.app.MainActivity
import com.linkedplayer.app.common.strings
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * One file with everything that only lives in the app: linked groups, playlists (with their own
 * links and images), favorites, play counts and the play log, history, the equalizer, watch
 * choices and settings.
 * Not included: the server login and Last.fm sign-in (sign in again), downloads and caches.
 *
 * Songs and albums on the phone are known by Android's ids, which change on a new phone or after
 * a reset. So the backup also lists each phone song's title, artist and album; a restore matches
 * them to the songs on the phone now ([IdMatcher]) and moves everything over to their new ids.
 * Server songs keep the same id everywhere.
 *
 * Save or restore it by hand (Settings → Backup), or pick a folder for a weekly automatic backup.
 */
object Backup {
    /** SharedPreferences files that go in a backup. ("server" and "lastfm" hold logins; the rest are caches.) */
    private val PREFS = listOf("settings", "plays", "history", "eq", "watch", "loudness")

    /**
     * Links, playlists and favorites live in a database since 1.61, but go in the backup as the
     * "library" prefs entries they used to be, so backups from any version restore in any other.
     */
    private const val LIBRARY = "library"
    private const val APP = "Linked Player"
    const val AUTO_NAME = "Linked Player backup.json"
    private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

    private fun meta(context: Context) = context.getSharedPreferences("backup", Context.MODE_PRIVATE)

    // ---- Making and reading the file ----

    fun toJson(context: Context): String {
        val prefs = JSONObject()
        for (name in PREFS) {
            val entries = JSONObject()
            for ((key, value) in context.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                val (type, v) = when (value) {
                    is String -> "s" to value
                    is Int -> "i" to value
                    is Long -> "l" to value
                    is Float -> "f" to value.toDouble()
                    is Boolean -> "b" to value
                    is Set<*> -> "set" to JSONArray(value.map { it.toString() })
                    else -> continue
                }
                entries.put(key, JSONObject().put("t", type).put("v", v))
            }
            prefs.put(name, entries)
        }
        prefs.put(LIBRARY, JSONObject().also { entries ->
            LibraryData.exportLegacy(context).forEach { (k, v) -> entries.put(k, JSONObject().put("t", "s").put("v", v)) }
        })
        val images = JSONObject()
        File(context.filesDir, "playlist-art").listFiles()?.forEach { f ->
            images.put(f.name, Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
        }
        // What each phone song and album is, so a restore on another phone can find them.
        val phoneSongs = JSONObject()
        val phoneAlbums = JSONObject()
        runCatching { MusicRepository.loadSongs(context) }.getOrDefault(emptyList()).forEach { s ->
            phoneSongs.put(s.id.toString(), IdMatcher.songKey(s))
            phoneAlbums.put(s.albumId.toString(), IdMatcher.albumKey(s))
        }
        return JSONObject()
            .put("app", APP).put("format", 1)
            .put("phoneSongs", phoneSongs).put("phoneAlbums", phoneAlbums)
            .put("created", System.currentTimeMillis())
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("prefs", prefs)
            .put("playlistImages", images)
            .put("playLog", File(context.filesDir, "playlog.csv").takeIf { it.exists() }?.readText().orEmpty())
            .toString()
    }

    class NotABackup : Exception("That file isn't a Linked Player backup.")

    /** Replaces the app's data with the backup's. The app should restart afterwards. */
    fun restore(context: Context, json: String) {
        val root = runCatching { JSONObject(json) }.getOrNull()
        // Backups made before the app was renamed say "Inorder Player".
        if (root == null || root.optString("app") !in setOf(APP, "Inorder Player")) throw NotABackup()
        val prefs = root.getJSONObject("prefs")
        val ids = matcherFor(context, root)
        prefs.optJSONObject(LIBRARY)?.let { entries ->
            val strings = entries.keys().asSequence().associateWith { k -> entries.getJSONObject(k).optString("v") }
            LibraryData.replaceAllNow(context, ids.library(LibraryData.fromLegacy(strings)))
        }
        for (name in PREFS) {
            val entries = prefs.optJSONObject(name) ?: continue
            val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            for (key in entries.keys()) {
                val o = entries.getJSONObject(key)
                when (o.getString("t")) {
                    "s" -> editor.putString(key, ids.prefsValue(name, key, o.getString("v")))
                    "i" -> editor.putInt(key, o.getInt("v"))
                    "l" -> editor.putLong(key, o.getLong("v"))
                    "f" -> editor.putFloat(key, o.getDouble("v").toFloat())
                    "b" -> editor.putBoolean(key, o.getBoolean("v"))
                    "set" -> editor.putStringSet(key, o.getJSONArray("v").strings().toSet())
                }
            }
            editor.commit()
        }
        root.optString("playLog").takeIf { it.isNotEmpty() }?.let { File(context.filesDir, "playlog.csv").writeText(ids.playLog(it)) }
        val dir = File(context.filesDir, "playlist-art").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        root.optJSONObject("playlistImages")?.let { images ->
            for (name in images.keys()) {
                if (name.contains('/') || name.contains("..")) continue
                runCatching { File(dir, name).writeBytes(Base64.decode(images.getString(name), Base64.DEFAULT)) }
            }
        }
    }

    /** Old phone id → this phone's id, from the backup's song and album lists (older backups: none). */
    private fun matcherFor(context: Context, root: JSONObject): IdMatcher {
        fun keys(o: JSONObject?): Map<Long, String> =
            o?.keys()?.asSequence()?.mapNotNull { k -> k.toLongOrNull()?.let { it to o.getString(k) } }?.toMap().orEmpty()
        val oldSongs = keys(root.optJSONObject("phoneSongs"))
        if (oldSongs.isEmpty()) return IdMatcher.NONE
        val now = runCatching { MusicRepository.loadSongs(context) }.getOrDefault(emptyList())
        return IdMatcher.build(oldSongs, keys(root.optJSONObject("phoneAlbums")), now)
    }

    fun write(context: Context, uri: Uri) {
        val json = toJson(context)
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray()) }
            ?: throw IllegalStateException("Couldn't write the file")
        meta(context).edit { putLong("last", System.currentTimeMillis()) }
    }

    fun read(context: Context, uri: Uri) {
        val json = context.contentResolver.openInputStream(uri)?.use { String(it.readBytes()) }
            ?: throw IllegalStateException("Couldn't open the file")
        restore(context, json)
    }

    /** Starts the app afresh so every screen and the player load the restored data. */
    fun restart(activity: Activity) {
        val intent = Intent(activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        activity.startActivity(intent)
        activity.finishAffinity()
        Runtime.getRuntime().exit(0)
    }

    // ---- Automatic weekly backup ----

    fun lastBackup(context: Context): Long = meta(context).getLong("last", 0L)

    fun autoFolder(context: Context): Uri? = meta(context).getString("folder", null)?.let(Uri::parse)

    /** Remembers [tree] (from the folder picker) and keeps permission to write there. */
    fun setAutoFolder(context: Context, tree: Uri?) {
        val old = autoFolder(context)
        if (old != null && old != tree) runCatching {
            context.contentResolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        if (tree != null) {
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        meta(context).edit { putString("folder", tree?.toString()) }
    }

    /** "Documents/Backups" for a picked folder. */
    fun folderLabel(tree: Uri): String =
        runCatching { DocumentsContract.getTreeDocumentId(tree).substringAfter(':').ifBlank { "Phone storage" } }.getOrDefault("Chosen folder")

    /** Backs up to the chosen folder if the last backup is a week old. Blocking: call off the main thread. */
    fun autoBackupIfDue(context: Context, force: Boolean = false): Boolean {
        val tree = autoFolder(context) ?: return false
        if (!force && System.currentTimeMillis() - lastBackup(context) < WEEK_MS) return false
        return runCatching {
            write(context, fileInTree(context, tree, AUTO_NAME))
            true
        }.getOrDefault(false)
    }

    /** The document [name] in [tree], made if it isn't there yet (so the weekly backup replaces itself). */
    private fun fileInTree(context: Context, tree: Uri, name: String): Uri {
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeId)
        context.contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name) return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
        }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, treeId)
        return DocumentsContract.createDocument(context.contentResolver, parent, "application/json", name)
            ?: throw IllegalStateException("Couldn't create the backup file")
    }
}

/**
 * Moves ids from a backup made on another phone (or before a reset) to the songs and albums on
 * this phone, matched by title, artist and album (case, accents and punctuation ignored). Songs that aren't on
 * this phone keep their old id (unless another song here now has it). Pure, so it's unit tested.
 */
class IdMatcher(private val songs: Map<Long, Long>, private val albums: Map<Long, Long>) {
    fun song(id: Long): Long = songs[id] ?: id
    fun album(id: Long): Long = albums[id] ?: id

    fun library(c: LibraryContents): LibraryContents {
        if (songs.isEmpty() && albums.isEmpty()) return c
        fun group(g: LinkGroup) = g.copy(songIds = g.songIds.map(::song))
        return c.copy(
            favorites = c.favorites.map(::song).distinct(),
            favoriteAlbums = c.favoriteAlbums.map(::album).toSet(),
            groups = c.groups.map(::group),
            playlists = c.playlists.map { p -> p.copy(songIds = p.songIds.map(::song), groups = p.groups.map(::group)) },
        )
    }

    /** A string pref from the backup, with song ids moved where that pref holds them. */
    fun prefsValue(file: String, key: String, value: String): String {
        if (songs.isEmpty()) return value
        return runCatching {
            when {
                // {"<songId>": [...]}: play counts and loudness scans
                (file == "plays" && key == "stats") || (file == "loudness" && key == "entries") -> {
                    val o = JSONObject(value)
                    val out = JSONObject()
                    for (k in o.keys()) out.put(k.toLongOrNull()?.let { song(it).toString() } ?: k, o.get(k))
                    out.toString()
                }
                // [[songId, time], ...]: history
                file == "history" && key == "entries" -> {
                    val a = JSONArray(value)
                    JSONArray().also { out ->
                        for (i in 0 until a.length()) {
                            val e = a.getJSONArray(i)
                            out.put(JSONArray().put(song(e.getLong(0))).put(e.get(1)))
                        }
                    }.toString()
                }
                else -> value
            }
        }.getOrDefault(value)
    }

    /** playlog.csv lines "songId,started,length". */
    fun playLog(text: String): String {
        if (songs.isEmpty()) return text
        return text.lineSequence().joinToString("\n") { line ->
            val id = line.substringBefore(',').toLongOrNull()
            if (id == null) line else song(id).toString() + line.substring(line.indexOf(','))
        }
    }

    companion object {
        val NONE = IdMatcher(emptyMap(), emptyMap())

        // The same name matching as hiding server copies of phone songs.
        private fun norm(s: String) = Dedup.matchKey(s)

        fun songKey(s: Song): String = norm(s.title) + "\u0001" + norm(s.artist) + "\u0001" + norm(s.album)
        fun albumKey(s: Song): String = norm(s.album) + "\u0001" + norm(s.libraryArtist)

        /** [oldSongs]/[oldAlbums]: id → key in the backup; [now]: the songs on this phone. */
        fun build(oldSongs: Map<Long, String>, oldAlbums: Map<Long, String>, now: List<Song>): IdMatcher {
            val songByKey = HashMap<String, Long>()
            val albumByKey = HashMap<String, Long>()
            now.forEach { s ->
                songByKey.putIfAbsent(songKey(s), s.id)
                albumByKey.putIfAbsent(albumKey(s), s.albumId)
            }
            val keyOfId = now.associate { it.id to songKey(it) }
            val songs = oldSongs.mapNotNull { (old, key) ->
                val match = songByKey[key]
                when {
                    match != null -> match.takeIf { it != old }?.let { old to it }
                    // Not on this phone, and its old id now belongs to a different song here:
                    // park it on an id nothing uses, so it doesn't turn into that song.
                    keyOfId[old] != null && keyOfId[old] != key -> old to (Long.MAX_VALUE - old)
                    else -> null
                }
            }.toMap()
            val albums = oldAlbums.mapNotNull { (old, key) -> albumByKey[key]?.takeIf { it != old }?.let { old to it } }.toMap()
            return IdMatcher(songs, albums)
        }
    }
}
