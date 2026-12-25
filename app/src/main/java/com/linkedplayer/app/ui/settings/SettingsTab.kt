package com.linkedplayer.app.ui.settings

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import com.linkedplayer.app.BuildConfig
import com.linkedplayer.app.library.AlbumSort
import com.linkedplayer.app.library.Backup
import com.linkedplayer.app.library.Leveling
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.SongSort
import com.linkedplayer.app.library.ThemeMode
import com.linkedplayer.app.player.EqSettings
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.stats.LastFm
import com.linkedplayer.app.ui.parts.Accent
import com.linkedplayer.app.ui.parts.AccentChoice
import com.linkedplayer.app.ui.parts.ActionRow
import com.linkedplayer.app.ui.parts.CATEGORY_INSET
import com.linkedplayer.app.ui.parts.CategoryRow
import com.linkedplayer.app.ui.parts.ChoiceCard
import com.linkedplayer.app.ui.parts.ChoiceRows
import com.linkedplayer.app.ui.parts.ConfirmDialog
import com.linkedplayer.app.ui.parts.OpensRow
import com.linkedplayer.app.ui.parts.PagedTab
import com.linkedplayer.app.ui.parts.RedTextButton
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.SettingsCard
import com.linkedplayer.app.ui.parts.SettingsHeader
import com.linkedplayer.app.ui.parts.SettingsNote
import com.linkedplayer.app.ui.parts.SettingsRow
import com.linkedplayer.app.ui.parts.SwitchRow
import com.linkedplayer.app.watch.WatchSync
import com.linkedplayer.app.watch.WearNodes
import com.linkedplayer.shared.DebugLog
import com.linkedplayer.shared.WearPaths
import com.linkedplayer.shared.songCount
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SettingsPage(val title: String) { Appearance("Appearance"), Sound("Sound"), Library("Library"), LastFm("Last.fm"), Watch("Watch"), Backup("Backup"), About("About") }

/** Settings: a short list of categories, each opening its own page. */
@Composable
internal fun SettingsTab(vm: AppViewModel, reselect: Int) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { EqSettings.load(ctx) }
    PagedTab<SettingsPage>("Settings", reselect, { it.title }, home = { open ->
        SettingsCard(CATEGORY_INSET) {
            CategoryRow("Appearance", "Theme and accent color", Icons.Filled.Palette) { open(SettingsPage.Appearance) }
            CategoryRow(
                "Sound", "Equalizer ${if (EqSettings.enabled) "on" else "off"} · volume leveling ${vm.settings.leveling.label.lowercase()}", Icons.Filled.GraphicEq
            ) { open(SettingsPage.Sound) }
            CategoryRow("Library", "Song order, group colors, rescan", Icons.Filled.LibraryMusic) { open(SettingsPage.Library) }
            CategoryRow("Last.fm", vm.lastFm.user?.let { "Signed in as $it" } ?: "Not signed in", Icons.Filled.Radio) { open(SettingsPage.LastFm) }
            CategoryRow("Watch", "Music to play on your watch", Icons.Filled.Watch) { open(SettingsPage.Watch) }
            CategoryRow("Backup", "Links, playlists and favorites", Icons.Filled.SettingsBackupRestore) { open(SettingsPage.Backup) }
            CategoryRow("About", "Version ${BuildConfig.VERSION_NAME}", Icons.Filled.Info) { open(SettingsPage.About) }
        }
    }) { page ->
        when (page) {
            SettingsPage.Appearance -> AppearancePage(vm)
            SettingsPage.Sound -> SoundPage(vm)
            SettingsPage.Library -> LibrarySettingsPage(vm)
            SettingsPage.LastFm -> LastFmPage(vm)
            SettingsPage.Watch -> WatchPage(vm)
            SettingsPage.Backup -> BackupPage(vm)
            SettingsPage.About -> AboutPage()
        }
    }
}

@Composable
private fun AppearancePage(vm: AppViewModel) {
    val ctx = LocalContext.current
    ChoiceCard(ThemeMode.entries.map { it to it.label }, vm.settings.theme, { vm.settings.theme = it })
    SettingsHeader("Accent color")
    SettingsCard(inset = 52.dp) {
        AccentChoice.entries.forEach { choice ->
            SettingsRow({ Accent.set(ctx, choice) }, vertical = 12.dp) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(choice.color))
                Spacer(Modifier.width(14.dp))
                Text(choice.label, fontSize = 17.sp, modifier = Modifier.weight(1f))
                if (Accent.choice == choice) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = choice.color)
            }
        }
    }
    SettingsNote("Used for buttons, links and highlights throughout the app.")
}

@Composable
private fun SoundPage(vm: AppViewModel) {
    var showEqualizer by remember { mutableStateOf(false) }
    if (showEqualizer) EqualizerDialog { showEqualizer = false }

    SettingsCard {
        OpensRow("Equalizer", if (!EqSettings.enabled) "Off" else EqSettings.activeProfile?.name ?: "On · ${EqSettings.preset}") { showEqualizer = true }
    }
    SettingsHeader("Volume leveling")
    ChoiceCard(Leveling.entries.map { it to it.label }, vm.settings.leveling, { vm.settings.leveling = it })
    Spacer(Modifier.height(12.dp))
    val scan = vm.loudness
    SettingsCard {
        Column {
            ActionRow(
                if (scan.running) "Stop scanning" else "Scan loudness",
                if (scan.running) "Measuring ${scan.done} of ${scan.total} songs…"
                else "${songCount(scan.measured)} measured. Scanning measures how loud each song on this phone is, for songs without ReplayGain info. Your files aren't changed.",
            ) { if (scan.running) scan.stop() else scan.start() }
            if (scan.running && scan.total > 0) LinearProgressIndicator(
                progress = { scan.done.toFloat() / scan.total },
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            )
        }
    }
    SettingsNote(
        "Evens out loud and quiet songs. Uses ReplayGain info in your files; server songs use the numbers your server read from those tags, " +
            "so they work at every streaming quality. Songs without any use the app's own loudness scan. Gapless playback is always on."
    )
}

@Composable
private fun LibrarySettingsPage(vm: AppViewModel) {
    SettingsHeader("Sort songs by")
    ChoiceCard(SongSort.entries.map { it to it.label }, vm.settings.songSort, { vm.settings.songSort = it })
    SettingsHeader("Sort albums by")
    ChoiceCard(AlbumSort.entries.map { it to it.label }, vm.settings.albumSort, { vm.settings.albumSort = it })
    SettingsHeader("Linked songs")
    SettingsCard {
        SwitchRow(
            "Color groups from album art",
            "Groups without a custom color take one from their album art. When off, they use a fixed set of colors.",
            vm.settings.artColors, { vm.settings.artColors = it }
        )
    }
    SettingsHeader("Missing info")
    SettingsCard {
        SwitchRow(
            "Mark songs missing info",
            "Shows an orange mark on songs without a title, artist or album. Library → Missing Info lists every gap, including year, genre and artwork.",
            vm.settings.flagMissingInfo, { vm.settings.flagMissingInfo = it }
        )
    }
    SettingsHeader("Music on this phone")
    SettingsCard { ActionRow("Rescan music") { vm.loadSongs() } }
    SettingsNote("${songCount(vm.songs.size)} · ${vm.albums.size} albums · ${vm.artists.size} artists")
}

/** What the watch copies to play by itself: favorites and chosen playlists. */
@Composable
private fun WatchPage(vm: AppViewModel) {
    val watch = vm.watch
    SettingsHeader("Copy to the watch")
    SettingsCard {
        SwitchRow("Favorite songs", "Every song in Favorite Songs.", watch.favoriteSongs, { watch.favoriteSongs = it })
        SwitchRow("Favorite albums", "Whole albums you've starred.", watch.favoriteAlbums, { watch.favoriteAlbums = it })
    }
    SettingsHeader("Streaming on the watch")
    SettingsCard {
        var address by remember(watch.serverUrl) { mutableStateOf(watch.serverUrl) }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            OutlinedTextField(
                value = address, onValueChange = { address = it }, singleLine = true,
                label = { Text("Server address for the watch") },
                placeholder = { Text("https://yourmachine.your-tailnet.ts.net") },
                modifier = Modifier.fillMaxWidth()
            )
            if (address.trim().trimEnd('/') != watch.serverUrl) RedTextButton("Save") { watch.changeServerUrl(address) }
        }
    }
    SettingsNote(
        "The watch can't use Tailscale, so it streams through your Tailscale Funnel address " +
            "(see SERVER_SETUP.md). With an address here, the watch can play your whole server library, " +
            "not just the copied songs, and copies songs straight from the server, which is much faster. " +
            "Leave it empty to only play copied songs."
    )
    SettingsHeader("Stream cache on the watch")
    SettingsCard {
        ChoiceRows(listOf(500 to "500 MB", 1024 to "1 GB", 2048 to "2 GB", 0 to "No limit"), watch.cacheMb, { watch.cacheMb = it })
        ActionRow("Clear the watch's stream cache") { watch.clearCache() }
    }
    SettingsNote(
        "Songs the watch streams are kept on it as they play (500 MB is about 120 songs), so playing them " +
            "again uses no data and works offline. When it's full, the songs played longest ago make room " +
            "(with No limit: when the watch has less than 2 GB free). " +
            "These aren't the copied songs above, which always stay. A new size applies the next time the watch's player starts."
    )
    SettingsHeader("Playlists")
    SettingsCard {
        val playlists = vm.lists.sortedPlaylists
        if (playlists.isEmpty()) Text("No playlists yet.", color = Secondary, modifier = Modifier.padding(16.dp))
        playlists.forEach { p -> SwitchRow(p.name, songCount(p.songIds.size), p.id in watch.playlistIds) { watch.setPlaylist(p, it) } }
    }
    SettingsCard { ActionRow("Sync now") { watch.syncNow() } }
    // What happened last time, to help when syncing doesn't work.
    val ctx = LocalContext.current
    val last = remember(watch.syncTick) { WatchSync.lastEvent(ctx) }
    SettingsNote("Last sync: " + (last ?: "the watch hasn't asked for music yet"))
    SettingsNote(
        "Your watch copies these songs so it can play them through Bluetooth headphones without the phone. " +
            "Songs from your server are copied as MP3 320; songs that are only on this phone are copied as they are. " +
            "The watch syncs when you open Linked Player on it or tap Sync now. Copying is much faster when the watch " +
            "is on Wi-Fi and charging."
    )
}

/**
 * Backup: everything that only lives in this app (links, playlists, favorites, play counts,
 * settings) in one file, saved by hand or weekly to a chosen folder; and restoring it.
 */
@Composable
private fun BackupPage(vm: AppViewModel) {
    val ctx = LocalContext.current
    var restoreFrom by remember { mutableStateOf<Uri?>(null) }
    var folder by remember { mutableStateOf(Backup.autoFolder(ctx)) }
    var last by remember { mutableLongStateOf(Backup.lastBackup(ctx)) }

    /** Runs [work] in the background, also when you leave this page meanwhile, then [after] with whether it worked. */
    fun inBackground(work: () -> Boolean, after: (Boolean) -> Unit) {
        vm.background(work) {
            val ok = it.getOrDefault(false)
            folder = Backup.autoFolder(ctx)
            last = Backup.lastBackup(ctx)
            after(ok)
        }
    }

    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) inBackground({ Backup.write(ctx, uri); true }) { ok -> vm.showSnack(if (ok) "Backup saved" else "Couldn't save the backup") }
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoreFrom = uri }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) inBackground({ runCatching { Backup.setAutoFolder(ctx, tree) }; Backup.autoBackupIfDue(ctx, force = true) }) { ok ->
            vm.showSnack(if (ok) "Backed up to ${folder?.let(Backup::folderLabel)}. It'll update every week." else "Couldn't write to that folder")
        }
    }

    SettingsCard {
        ActionRow("Back up now…") { saveTo.launch("Linked Player backup ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.json") }
        ActionRow("Restore from a backup…") { openBackup.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
    }
    SettingsNote("Last backup: " + if (last > 0) SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(last)) else "never")

    SettingsHeader("Automatic backup")
    SettingsCard {
        val chosen = folder
        SettingsRow({ pickFolder.launch(null) }) {
            Text(
                if (chosen == null) "Choose a folder…" else "Folder", fontSize = 17.sp, modifier = Modifier.weight(1f),
                color = if (chosen == null) MaterialTheme.colorScheme.primary else Color.Unspecified
            )
            if (chosen != null) Text(Backup.folderLabel(chosen), fontSize = 15.sp, color = Secondary, maxLines = 1)
        }
        if (chosen != null) ActionRow("Turn off automatic backup") {
            runCatching { Backup.setAutoFolder(ctx, null) }
            folder = null
        }
    }
    SettingsNote(
        "Once a week, when you open the app, it saves \"${Backup.AUTO_NAME}\" in that folder (replacing the last one). " +
            "Pick a folder that's synced, like one in Google Drive, so it's safe if you lose the phone."
    )
    SettingsNote(
        "A backup has your linked songs, playlists (with their links and images), favorites, play counts, history, " +
            "equalizer, watch choices and settings. Not included: your server and Last.fm sign-ins (just sign in again), " +
            "downloads and the song cache."
    )

    restoreFrom?.let { uri ->
        ConfirmDialog(
            "Restore this backup?",
            "Your links, playlists, favorites, play counts and settings are replaced with the ones in the backup. The app restarts afterwards.",
            "Restore", { restoreFrom = null },
        ) {
            vm.viewModelScope.launch {
                val error = withContext(Dispatchers.IO) { runCatching { Backup.read(ctx, uri) }.exceptionOrNull() }
                if (error == null) (ctx as? Activity)?.let(Backup::restart)
                else vm.showSnack(error.message ?: "Couldn't restore that backup")
            }
        }
    }
}

@Composable
private fun AboutPage() {
    SettingsCard {
        SettingsRow(null) {
            Text("Linked Player", fontSize = 17.sp, modifier = Modifier.weight(1f))
            Text("Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})", fontSize = 17.sp, color = Secondary)
        }
    }
    SettingsNote("Shuffle that keeps your linked songs in order.")

    // The debug log: errors and warnings from the last days, the watch's too, ready to paste.
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copying by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    SettingsHeader("Debug log")
    SettingsCard {
        ActionRow(if (copying) "Collecting…" else "Copy debug log", enabled = !copying, busy = copying) {
            copying = true
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    val watch = runCatching { WearNodes.request(ctx, WearPaths.WATCH_GET_LOG)?.let { String(it) } }.getOrNull()
                    DebugLog.text(ctx, "Linked Player") + if (watch.isNullOrBlank()) "\n(No watch log: the watch isn't connected.)\n" else "\n$watch"
                }
                clipboard.setText(AnnotatedString(text))
                done = "Copied ${text.lines().size} lines. Paste them to Claude."
                copying = false
            }
        }
        ActionRow("Clear debug log", color = MaterialTheme.colorScheme.error) { confirmClear = true }
    }
    SettingsNote(
        done ?: "Errors and warnings from the last week (playback, server, sync, Last.fm, the watch), " +
            "for when something goes wrong. Passwords, tokens and server addresses are left out."
    )
    if (confirmClear) ConfirmDialog("Clear the debug log?", "Starts it again from now, on this phone.", "Clear", { confirmClear = false }) {
        DebugLog.clear(ctx)
        done = "Cleared."
    }
}
