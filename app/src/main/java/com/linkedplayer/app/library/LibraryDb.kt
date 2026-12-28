package com.linkedplayer.app.library

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.linkedplayer.app.common.longs
import com.linkedplayer.app.common.objects
import com.linkedplayer.app.common.strings
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.json.JSONArray
import org.json.JSONObject

/*
 * Links, playlists and favorites: everything in the library that only exists in this app.
 *
 * Kept in a small Room database (library.db). Before 1.61 it was JSON in the "library"
 * SharedPreferences file, rewritten whole on the main thread at every change; that is read once
 * and moved over ([LibraryData.open]). The same JSON shapes are still used inside backups, so old
 * backup files restore as before ([LibraryData.exportLegacy] / [LibraryData.importLegacy]).
 *
 * Everyone in the app process (the screens, the player, Android Auto, the watch bridge) shares one
 * copy in memory: reads are instant and always see the latest change, and the database is written
 * in the background, one change after another.
 */

@Entity(tableName = "favorite_songs")
data class FavoriteSongRow(@PrimaryKey val songId: Long, val position: Int)

@Entity(tableName = "favorite_albums")
data class FavoriteAlbumRow(@PrimaryKey val albumId: Long)

@Entity(tableName = "favorite_artists")
data class FavoriteArtistRow(@PrimaryKey val nameKey: String)

@Entity(tableName = "playlists")
data class PlaylistRow(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val favorite: Boolean,
    val artVersion: Long,
    val position: Int,
)

@Entity(tableName = "playlist_songs", primaryKeys = ["playlistId", "position"])
data class PlaylistSongRow(val playlistId: String, val position: Int, val songId: Long)

/** A linked group. [scope] is "" for library-wide links, or the playlist id for a playlist's own. */
@Entity(tableName = "link_groups", primaryKeys = ["scope", "id"])
data class LinkGroupRow(val scope: String, val id: String, val color: Int?, val position: Int, val name: String? = null)

@Entity(tableName = "link_group_songs", primaryKeys = ["scope", "groupId", "position"])
data class LinkGroupSongRow(val scope: String, val groupId: String, val position: Int, val songId: Long)

@Dao
abstract class LibraryDao {
    @Query("SELECT * FROM favorite_songs ORDER BY position") abstract fun favoriteSongs(): List<FavoriteSongRow>
    @Query("SELECT * FROM favorite_albums") abstract fun favoriteAlbums(): List<FavoriteAlbumRow>
    @Query("SELECT * FROM favorite_artists") abstract fun favoriteArtists(): List<FavoriteArtistRow>
    @Query("SELECT * FROM playlists ORDER BY position") abstract fun playlists(): List<PlaylistRow>
    @Query("SELECT * FROM playlist_songs ORDER BY playlistId, position") abstract fun playlistSongs(): List<PlaylistSongRow>
    @Query("SELECT * FROM link_groups ORDER BY scope, position") abstract fun groups(): List<LinkGroupRow>
    @Query("SELECT * FROM link_group_songs ORDER BY scope, groupId, position") abstract fun groupSongs(): List<LinkGroupSongRow>

    @Query("DELETE FROM favorite_songs") abstract fun clearFavoriteSongs()
    @Query("DELETE FROM favorite_albums") abstract fun clearFavoriteAlbums()
    @Query("DELETE FROM favorite_artists") abstract fun clearFavoriteArtists()
    @Query("DELETE FROM playlists") abstract fun clearPlaylists()
    @Query("DELETE FROM playlist_songs") abstract fun clearPlaylistSongs()
    @Query("DELETE FROM link_groups WHERE scope = ''") abstract fun clearLibraryGroups()
    @Query("DELETE FROM link_group_songs WHERE scope = ''") abstract fun clearLibraryGroupSongs()
    @Query("DELETE FROM link_groups WHERE scope != ''") abstract fun clearPlaylistGroups()
    @Query("DELETE FROM link_group_songs WHERE scope != ''") abstract fun clearPlaylistGroupSongs()

    // IGNORE: a repeated id (which shouldn't happen) is dropped instead of failing the whole save.
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun insertFavoriteSongs(rows: List<FavoriteSongRow>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun insertFavoriteAlbums(rows: List<FavoriteAlbumRow>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun insertFavoriteArtists(rows: List<FavoriteArtistRow>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun insertPlaylists(rows: List<PlaylistRow>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun insertPlaylistSongs(rows: List<PlaylistSongRow>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun insertGroups(rows: List<LinkGroupRow>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun insertGroupSongs(rows: List<LinkGroupSongRow>)

    @Transaction
    open fun replaceFavoriteSongs(ids: List<Long>) {
        clearFavoriteSongs()
        insertFavoriteSongs(ids.mapIndexed { i, id -> FavoriteSongRow(id, i) })
    }

    @Transaction
    open fun replaceFavoriteAlbums(ids: Set<Long>) {
        clearFavoriteAlbums()
        insertFavoriteAlbums(ids.map { FavoriteAlbumRow(it) })
    }

    @Transaction
    open fun replaceFavoriteArtists(keys: Set<String>) {
        clearFavoriteArtists()
        insertFavoriteArtists(keys.map { FavoriteArtistRow(it) })
    }

    @Transaction
    open fun replaceLibraryGroups(groups: List<LinkGroup>) {
        clearLibraryGroups()
        clearLibraryGroupSongs()
        insertGroupRows("", groups)
    }

    /** Playlists, with their songs and their own links. */
    @Transaction
    open fun replacePlaylists(playlists: List<Playlist>) {
        clearPlaylists()
        clearPlaylistSongs()
        clearPlaylistGroups()
        clearPlaylistGroupSongs()
        insertPlaylists(playlists.mapIndexed { i, p -> PlaylistRow(p.id, p.name, p.description, p.favorite, p.artVersion, i) })
        insertPlaylistSongs(playlists.flatMap { p -> p.songIds.mapIndexed { i, id -> PlaylistSongRow(p.id, i, id) } })
        playlists.forEach { p -> insertGroupRows(p.id, p.groups) }
    }

    @Transaction
    open fun replaceAll(c: LibraryContents) {
        replaceFavoriteSongs(c.favorites)
        replaceFavoriteAlbums(c.favoriteAlbums)
        replaceFavoriteArtists(c.favoriteArtists)
        replaceLibraryGroups(c.groups)
        replacePlaylists(c.playlists)
    }

    @Transaction
    open fun readAll(): LibraryContents {
        val groupSongs = groupSongs().groupBy({ it.scope to it.groupId }, { it.songId })
        val groupsByScope = groups().groupBy { it.scope }.mapValues { (_, rows) ->
            rows.map { LinkGroup(it.id, groupSongs[it.scope to it.id].orEmpty(), it.color, it.name) }
        }
        val playlistSongs = playlistSongs().groupBy({ it.playlistId }, { it.songId })
        return LibraryContents(
            favorites = favoriteSongs().map { it.songId },
            favoriteAlbums = favoriteAlbums().map { it.albumId }.toSet(),
            favoriteArtists = favoriteArtists().map { it.nameKey }.toSet(),
            groups = groupsByScope[""].orEmpty(),
            playlists = playlists().map { p ->
                Playlist(p.id, p.name, playlistSongs[p.id].orEmpty(), groupsByScope[p.id].orEmpty(), p.description, p.favorite, p.artVersion)
            },
        )
    }

    private fun insertGroupRows(scope: String, groups: List<LinkGroup>) {
        insertGroups(groups.mapIndexed { i, g -> LinkGroupRow(scope, g.id, g.color, i, g.name) })
        insertGroupSongs(groups.flatMap { g -> g.songIds.mapIndexed { i, id -> LinkGroupSongRow(scope, g.id, i, id) } })
    }
}

@Database(
    entities = [
        FavoriteSongRow::class, FavoriteAlbumRow::class, FavoriteArtistRow::class, PlaylistRow::class,
        PlaylistSongRow::class, LinkGroupRow::class, LinkGroupSongRow::class,
    ],
    // 2: link_groups.name (Android 2.18): a group's own name.
    version = 2,
    exportSchema = false,
)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun dao(): LibraryDao
}

/** 1 → 2: linked groups get a name column (empty = the automatic name). Keeps every link. */
private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE link_groups ADD COLUMN name TEXT")
    }
}

/** Everything the library database holds. */
data class LibraryContents(
    val favorites: List<Long> = emptyList(),
    val favoriteAlbums: Set<Long> = emptySet(),
    val favoriteArtists: Set<String> = emptySet(),
    val groups: List<LinkGroup> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
)

/** The one shared copy of the library data, and the database behind it. */
object LibraryData {
    private val lock = Any()
    private var db: LibraryDatabase? = null
    @Volatile private var current: LibraryContents? = null
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "library-db") }

    /** Called (on the changing thread) after every change made in the app, so server sync can follow. */
    @Volatile
    var onChanged: (() -> Unit)? = null

    /** Opens the database (moving the old prefs data in, the first time) and loads it. Small and quick. */
    private fun open(context: Context): LibraryContents = synchronized(lock) {
        current?.let { return it }
        val app = context.applicationContext
        val database = Room.databaseBuilder(app, LibraryDatabase::class.java, "library.db")
            // Reads happen once per process start (then from memory); the data is small.
            .allowMainThreadQueries()
            .addMigrations(MIGRATION_1_2)
            .build()
        db = database
        val legacy = app.getSharedPreferences("library", Context.MODE_PRIVATE)
        val oldData = legacy.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
        val contents = if (oldData.isNotEmpty()) {
            // Before 1.61: move it over, then clear the old file so this happens once.
            val moved = fromLegacy(oldData)
            database.dao().replaceAll(moved)
            legacy.edit().clear().commit()
            moved
        } else {
            database.dao().readAll()
        }
        current = contents
        contents
    }

    fun get(context: Context): LibraryContents = current ?: open(context)

    /** The links that count in the playlist [playlistId] (its own first), or only the library-wide ones. Nothing before the library was read. */
    fun links(playlistId: String?): List<LinkGroup> =
        current?.let { c -> c.playlists.firstOrNull { it.id == playlistId }?.groups.orEmpty() + c.groups }.orEmpty()

    /** Changes the data at once (for every reader) and saves it in the background. */
    fun update(context: Context, change: (LibraryContents) -> LibraryContents, save: (LibraryDao, LibraryContents) -> Unit) {
        val next = synchronized(lock) {
            val updated = change(get(context))
            current = updated
            updated
        }
        val dao = db!!.dao()
        writer.execute { runCatching { save(dao, next) } }
        onChanged?.invoke()
    }

    /** Replaces everything and waits until it's saved (restoring a backup, before the app restarts). */
    fun replaceAllNow(context: Context, contents: LibraryContents) {
        get(context)
        synchronized(lock) { current = contents }
        val dao = db!!.dao()
        writer.submit { dao.replaceAll(contents) }.get()
    }

    /**
     * Puts [contents] in if nothing changed since [before] was read, checked and swapped in one step
     * so a change made at the same moment is never lost. Returns the save to wait for, or null when
     * the library had changed (then nothing is touched).
     */
    fun replaceIfUnchanged(context: Context, before: LibraryContents, contents: LibraryContents): Future<*>? {
        get(context)
        val dao = db!!.dao()
        return synchronized(lock) {
            if (current != before) null
            else {
                current = contents
                writer.submit { dao.replaceAll(contents) }
            }
        }
    }

    // ---- The JSON shapes used before 1.61, still used inside backup files ----

    /** As the old "library" prefs entries: groups, favorites, favAlbums, favArtists, playlists. */
    fun exportLegacy(context: Context): Map<String, String> {
        val c = get(context)
        val playlists = JSONArray()
        c.playlists.forEach { p ->
            playlists.put(
                JSONObject().put("id", p.id).put("name", p.name).put("songs", JSONArray(p.songIds))
                    .put("groups", groupsJson(p.groups))
                    .put("description", p.description).put("favorite", p.favorite).put("artVersion", p.artVersion)
            )
        }
        return mapOf(
            "groups" to groupsJson(c.groups).toString(),
            "favorites" to JSONArray(c.favorites).toString(),
            "favAlbums" to JSONArray(c.favoriteAlbums.toList()).toString(),
            "favArtists" to JSONArray(c.favoriteArtists.toList()).toString(),
            "playlists" to playlists.toString(),
        )
    }

    fun importLegacy(context: Context, entries: Map<String, String>) = replaceAllNow(context, fromLegacy(entries))

    fun fromLegacy(entries: Map<String, String>): LibraryContents {
        fun array(key: String) = runCatching { JSONArray(entries[key] ?: "[]") }.getOrElse { JSONArray() }
        return LibraryContents(
            favorites = array("favorites").longs(),
            favoriteAlbums = array("favAlbums").longs().toSet(),
            favoriteArtists = array("favArtists").strings().toSet(),
            groups = array("groups").objects().map(::groupFrom),
            playlists = array("playlists").objects().map { o ->
                Playlist(
                    o.getString("id"), o.getString("name"), o.getJSONArray("songs").longs(), o.optJSONArray("groups").objects().map(::groupFrom),
                    description = o.optString("description", ""),
                    favorite = o.optBoolean("favorite", false),
                    artVersion = o.optLong("artVersion", 0L),
                )
            },
        )
    }

    private fun groupFrom(o: JSONObject) = LinkGroup(
        o.getString("id"), o.getJSONArray("songs").longs(),
        if (o.has("color")) o.getInt("color") else null,
        o.optString("name", "").ifBlank { null },
    )

    private fun groupsJson(groups: List<LinkGroup>): JSONArray {
        val arr = JSONArray()
        groups.forEach { g ->
            val o = JSONObject().put("id", g.id).put("songs", JSONArray(g.songIds))
            if (g.color != null) o.put("color", g.color)
            if (g.name != null) o.put("name", g.name)
            arr.put(o)
        }
        return arr
    }
}
