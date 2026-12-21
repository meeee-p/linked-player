package com.linkedplayer.app

import com.linkedplayer.shared.songCount
import com.linkedplayer.shared.ScrobbleChoices
import androidx.compose.foundation.clickable
import kotlin.concurrent.thread
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ---------------- Server tab ----------------

@Composable
internal fun ServerScreen(vm: AppViewModel, reselect: Int = 0) {
    var page by rememberSaveable { mutableStateOf<ServerPage?>(null) }
    val scroll = rememberScrollState()
    OnTabReselect(reselect) { if (page != null) page = null else scroll.animateScrollTo(0) }
    BackHandler(enabled = page != null) { page = null }

    AnimatedContent(
        targetState = page.takeIf { vm.server.address != null },
        transitionSpec = {
            if (targetState != null) {
                (slideInHorizontally(tween(300)) { it } + fadeIn()) togetherWith (slideOutHorizontally(tween(300)) { -it / 4 } + fadeOut())
            } else {
                (slideInHorizontally(tween(300)) { -it / 4 } + fadeIn()) togetherWith (slideOutHorizontally(tween(300)) { it } + fadeOut())
            }
        },
        label = "serverPages"
    ) { current ->
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            if (current == null) {
                Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                    LargeTitle("Server")
                    ServerSection(vm) { page = it }
                    Spacer(Modifier.height(32.dp))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { page = null }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Server", color = MaterialTheme.colorScheme.primary, fontSize = 16.sp)
                        }
                    }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        LargeTitle(current.title)
                        when (current) {
                            ServerPage.Sync -> ServerSyncPage(vm)
                            ServerPage.Streaming -> ServerStreamingPage(vm)
                            ServerPage.Downloads -> ServerDownloadsPage(vm)
                            ServerPage.Cache -> ServerCachePage(vm)
                            ServerPage.Copies -> ServerCopiesPage(vm)
                            ServerPage.Status -> ServerStatusSection(vm)
                        }
                        Spacer(Modifier.height(32.dp))
                    }
                }
            }
        }
    }
}

// ---------------- Last.fm (a Settings page) ----------------

/** Sign-in, scrobbles, play counts and loving favorites. The history import is on the Stats tab. */
@Composable
private fun LastFmPage(vm: AppViewModel) {
    Column {
        LastFmSection(vm)
        if (vm.lastFm.user != null) {
            SectionHeader("Play counts")
            SettingsCard {
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !vm.lastFm.busy) { vm.lastFm.importPlayCounts() }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Column {
                        Text("Import play counts from Last.fm", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
                        Text(
                            "Brings in how many times you've played each song, for Most Played and Recently Played. Run it again any time to update.",
                            fontSize = 13.sp, color = Secondary
                        )
                    }
                }
            }
        }
        if (vm.lastFm.user != null) {
            SectionHeader("When to scrobble")
            SettingsCard {
                val lf = vm.lastFm
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("After playing", fontSize = 15.sp)
                    ChoiceButtons(ScrobbleChoices.PERCENTS, lf.scrobblePercent, { "$it%" }) { lf.changeScrobbleTiming(percent = it) }
                    Text("…or after", fontSize = 15.sp)
                    ChoiceButtons(ScrobbleChoices.MINUTES, lf.scrobbleMinutes, { if (it == 0) "No limit" else "$it min" }) { lf.changeScrobbleTiming(minutes = it) }
                    Text("Skip songs this short or shorter", fontSize = 15.sp)
                    ChoiceButtons(ScrobbleChoices.SHORTEST_SEC, lf.scrobbleShortest, { if (it % 60 == 0) "${it / 60} min" else "$it s" }) { lf.changeScrobbleTiming(shortest = it) }
                    Text(ScrobbleChoices.describe(lf.scrobblePercent, lf.scrobbleMinutes, lf.scrobbleShortest), fontSize = 13.sp, color = Secondary)
                }
            }
        }
        SectionHeader("Favorites")
        SettingsCard {
            SwitchRow(
                "Love favorites on Last.fm",
                "Favoriting a song also marks it as loved on your Last.fm profile.",
                vm.lastFm.loveOnLastFm
            ) { vm.lastFm.changeLoveOnLastFm(it) }
        }
        Text(
            "Your whole Last.fm history can be brought into the Stats tab, next to your plays in Linked Player.",
            fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp)
        )
    }
}

/** One choice out of a few, as a segmented row (Settings → Last.fm's scrobble timing). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceButtons(choices: List<Int>, current: Int, label: (Int) -> String, onPick: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        choices.forEachIndexed { i, c ->
            SegmentedButton(selected = current == c, onClick = { onPick(c) }, shape = SegmentedButtonDefaults.itemShape(i, choices.size)) {
                Text(label(c), fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

// ---------------- Settings tab ----------------

private enum class SettingsPage(val title: String) { Appearance("Appearance"), Sound("Sound"), Library("Library"), LastFm("Last.fm"), Watch("Watch"), Backup("Backup"), About("About") }

/** Settings: a short list of categories, each opening its own page. */
@Composable
internal fun SettingsScreen(vm: AppViewModel, reselect: Int = 0) {
    val ctx = LocalContext.current
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    OnTabReselect(reselect) { page = null }
    LaunchedEffect(Unit) { EqSettings.load(ctx) }
    BackHandler(enabled = page != null) { page = null }

    AnimatedContent(
        targetState = page,
        transitionSpec = {
            if (targetState != null) {
                (slideInHorizontally(tween(300)) { it } + fadeIn()) togetherWith (slideOutHorizontally(tween(300)) { -it / 4 } + fadeOut())
            } else {
                (slideInHorizontally(tween(300)) { -it / 4 } + fadeIn()) togetherWith (slideOutHorizontally(tween(300)) { it } + fadeOut())
            }
        },
        label = "settingsPages"
    ) { current ->
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            if (current == null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    LargeTitle("Settings")
                    SettingsCard {
                        CategoryRow("Appearance", "Theme and accent color", Icons.Filled.Palette, false) { page = SettingsPage.Appearance }
                        CategoryRow(
                            "Sound",
                            "Equalizer ${if (EqSettings.enabled) "on" else "off"} · volume leveling ${vm.leveling.label.lowercase()}",
                            Icons.Filled.GraphicEq, true
                        ) { page = SettingsPage.Sound }
                        CategoryRow("Library", "Song order, group colors, rescan", Icons.Filled.LibraryMusic, true) { page = SettingsPage.Library }
                        CategoryRow(
                            "Last.fm",
                            vm.lastFm.user?.let { "Signed in as $it" } ?: "Not signed in",
                            Icons.Filled.Radio, true
                        ) { page = SettingsPage.LastFm }
                        CategoryRow("Watch", "Music to play on your watch", Icons.Filled.Watch, true) { page = SettingsPage.Watch }
                        CategoryRow("Backup", "Links, playlists and favorites", Icons.Filled.SettingsBackupRestore, true) { page = SettingsPage.Backup }
                        CategoryRow("About", "Version ${BuildConfig.VERSION_NAME}", Icons.Filled.Info, true) { page = SettingsPage.About }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { page = null }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Settings", color = MaterialTheme.colorScheme.primary, fontSize = 16.sp)
                        }
                    }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        LargeTitle(current.title)
                        when (current) {
                            SettingsPage.Appearance -> AppearancePage(vm)
                            SettingsPage.Sound -> SoundPage(vm)
                            SettingsPage.Library -> LibrarySettingsPage(vm)
                            SettingsPage.LastFm -> LastFmPage(vm)
                            SettingsPage.Watch -> WatchPage(vm)
                            SettingsPage.Backup -> BackupPage(vm)
                            SettingsPage.About -> AboutPage()
                        }
                        Spacer(Modifier.height(32.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryRow(title: String, subtitle: String, icon: ImageVector, divider: Boolean, onClick: () -> Unit) {
    Column {
        if (divider) {
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 58.dp))
        }
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 17.sp)
                Text(subtitle, fontSize = 13.sp, color = Secondary, maxLines = 1)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
        }
    }
}

@Composable
private fun AppearancePage(vm: AppViewModel) {
    val ctx = LocalContext.current
    SettingsCard {
        ThemeMode.entries.forEachIndexed { i, mode ->
            CheckRow(mode.label, selected = vm.themeMode == mode, divider = i > 0) { vm.changeTheme(mode) }
        }
    }
    SectionHeader("Accent color")
    SettingsCard {
        AccentChoice.entries.forEachIndexed { i, choice ->
            val selected = Accent.choice == choice
            if (i > 0) HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 52.dp))
            Row(
                Modifier.fillMaxWidth().clickable { Accent.set(ctx, choice) }.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(choice.color))
                Spacer(Modifier.width(14.dp))
                Text(choice.label, fontSize = 17.sp, modifier = Modifier.weight(1f))
                if (selected) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = choice.color)
            }
        }
    }
    Text(
        "Used for buttons, links and highlights throughout the app.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
}

/**
 * Backup: everything that only lives in this app (links, playlists, favorites, play counts,
 * settings) in one file, saved by hand or weekly to a chosen folder; and restoring it.
 */
@Composable
private fun BackupPage(vm: AppViewModel) {
    val ctx = LocalContext.current
    val activity = ctx as? android.app.Activity
    var restoreFrom by remember { mutableStateOf<android.net.Uri?>(null) }
    var folder by remember { mutableStateOf(Backup.autoFolder(ctx)) }
    var last by remember { mutableLongStateOf(Backup.lastBackup(ctx)) }
    val day = remember { java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()) }

    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) Thread {
            val ok = runCatching { Backup.write(ctx, uri) }.isSuccess
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                last = Backup.lastBackup(ctx)
                vm.showSnack(if (ok) "Backup saved" else "Couldn't save the backup")
            }
        }.start()
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoreFrom = uri }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) Thread {
            runCatching { Backup.setAutoFolder(ctx, tree) }
            val ok = Backup.autoBackupIfDue(ctx, force = true)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                folder = Backup.autoFolder(ctx)
                last = Backup.lastBackup(ctx)
                vm.showSnack(if (ok) "Backed up to ${folder?.let(Backup::folderLabel)}. It'll update every week." else "Couldn't write to that folder")
            }
        }.start()
    }

    SettingsCard {
        Row(Modifier.fillMaxWidth().clickable { saveTo.launch("Linked Player backup ${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())}.json") }.padding(horizontal = 16.dp, vertical = 13.dp)) {
            Text("Back up now…", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
        Row(Modifier.fillMaxWidth().clickable { openBackup.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }.padding(horizontal = 16.dp, vertical = 13.dp)) {
            Text("Restore from a backup…", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
    Text(
        "Last backup: " + if (last > 0) day.format(java.util.Date(last)) else "never",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )

    SectionHeader("Automatic backup")
    SettingsCard {
        val f = folder
        Row(
            Modifier.fillMaxWidth().clickable { pickFolder.launch(null) }.padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (f == null) "Choose a folder…" else "Folder", fontSize = 17.sp, color = if (f == null) MaterialTheme.colorScheme.primary else Color.Unspecified, modifier = Modifier.weight(1f))
            if (f != null) Text(Backup.folderLabel(f), fontSize = 15.sp, color = Secondary, maxLines = 1)
        }
        if (f != null) {
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
            Row(Modifier.fillMaxWidth().clickable {
                runCatching { Backup.setAutoFolder(ctx, null) }
                folder = null
            }.padding(horizontal = 16.dp, vertical = 13.dp)) {
                Text("Turn off automatic backup", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    Text(
        "Once a week, when you open the app, it saves \"${Backup.AUTO_NAME}\" in that folder (replacing the last one). " +
            "Pick a folder that's synced, like one in Google Drive, so it's safe if you lose the phone.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
    Text(
        "A backup has your linked songs, playlists (with their links and images), favorites, play counts, history, " +
            "equalizer, watch choices and settings. Not included: your server and Last.fm sign-ins (just sign in again), " +
            "downloads and the song cache.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )

    restoreFrom?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoreFrom = null },
            title = { Text("Restore this backup?") },
            text = { Text("Your links, playlists, favorites, play counts and settings are replaced with the ones in the backup. The app restarts afterwards.") },
            confirmButton = {
                RedTextButton("Restore") {
                    restoreFrom = null
                    Thread {
                        val error = runCatching { Backup.read(ctx, uri) }.exceptionOrNull()
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if (error == null) activity?.let(Backup::restart)
                            else vm.showSnack(error.message ?: "Couldn't restore that backup")
                        }
                    }.start()
                }
            },
            dismissButton = { RedTextButton("Cancel") { restoreFrom = null } }
        )
    }
}

/** What the watch copies to play by itself: favorites and chosen playlists. */
@Composable
private fun WatchPage(vm: AppViewModel) {
    SectionHeader("Copy to the watch")
    SettingsCard {
        SwitchRow("Favorite songs", "Every song in Favorite Songs.", vm.watch.favoriteSongs) { vm.watch.changeFavoriteSongs(it) }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
        SwitchRow("Favorite albums", "Whole albums you've starred.", vm.watch.favoriteAlbums) { vm.watch.changeFavoriteAlbums(it) }
    }
    SectionHeader("Streaming on the watch")
    SettingsCard {
        var address by remember(vm.watch.serverUrl) { mutableStateOf(vm.watch.serverUrl) }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            OutlinedTextField(
                value = address, onValueChange = { address = it }, singleLine = true,
                label = { Text("Server address for the watch") },
                placeholder = { Text("https://yourmachine.your-tailnet.ts.net") },
                modifier = Modifier.fillMaxWidth()
            )
            if (address.trim().trimEnd('/') != vm.watch.serverUrl) {
                RedTextButton("Save") { vm.watch.changeServerUrl(address) }
            }
        }
    }
    Text(
        "The watch can't use Tailscale, so it streams through your Tailscale Funnel address " +
            "(see SERVER_SETUP.md). With an address here, the watch can play your whole server library, " +
            "not just the copied songs, and copies songs straight from the server, which is much faster. " +
            "Leave it empty to only play copied songs.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
    SectionHeader("Stream cache on the watch")
    SettingsCard {
        listOf(500 to "500 MB", 1024 to "1 GB", 2048 to "2 GB", 0 to "No limit").forEachIndexed { i, (mb, label) ->
            CheckRow(label, selected = vm.watch.cacheMb == mb, divider = i > 0) { vm.watch.changeCacheMb(mb) }
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
        Row(Modifier.fillMaxWidth().clickable { vm.watch.clearCache() }.padding(horizontal = 16.dp, vertical = 13.dp)) {
            Text("Clear the watch's stream cache", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
    Text(
        "Songs the watch streams are kept on it as they play (500 MB is about 120 songs), so playing them " +
            "again uses no data and works offline. When it's full, the songs played longest ago make room " +
            "(with No limit: when the watch has less than 2 GB free). " +
            "These aren't the copied songs above, which always stay. A new size applies the next time the watch's player starts.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
    SectionHeader("Playlists")
    SettingsCard {
        val playlists = vm.sortedPlaylists
        if (playlists.isEmpty()) {
            Text("No playlists yet.", color = Secondary, modifier = Modifier.padding(16.dp))
        }
        playlists.forEachIndexed { i, p ->
            if (i > 0) HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
            SwitchRow(p.name, songCount(p.songIds.size), p.id in vm.watch.playlistIds) { vm.watch.setPlaylist(p, it) }
        }
    }
    SettingsCard {
        Row(
            Modifier.fillMaxWidth().clickable { vm.watch.syncNow() }.padding(horizontal = 16.dp, vertical = 13.dp)
        ) {
            Text("Sync now", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
    // What happened last time, to help when syncing doesn't work.
    val ctx = LocalContext.current
    val last = remember(vm.watch.syncTick) { WatchSync.lastEvent(ctx) }
    Text(
        "Last sync: " + (last ?: "the watch hasn't asked for music yet"),
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
    Text(
        "Your watch copies these songs so it can play them through Bluetooth headphones without the phone. " +
            "Songs from your server are copied as MP3 320; songs that are only on this phone are copied as they are. " +
            "The watch syncs when you open Linked Player on it or tap Sync now. Copying is much faster when the watch " +
            "is on Wi-Fi and charging.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
}

@Composable
private fun SoundPage(vm: AppViewModel) {
    var showEqualizer by remember { mutableStateOf(false) }
    if (showEqualizer) EqualizerDialog { showEqualizer = false }

    SettingsCard {
        Row(
            Modifier.fillMaxWidth().clickable { showEqualizer = true }.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Equalizer", fontSize = 17.sp, modifier = Modifier.weight(1f))
            Text(
                when {
                    !EqSettings.enabled -> "Off"
                    EqSettings.activeProfile != null -> EqSettings.activeProfile?.name.orEmpty()
                    else -> "On · ${EqSettings.preset}"
                },
                fontSize = 17.sp, color = Secondary, maxLines = 1, modifier = Modifier.widthIn(max = 180.dp)
            )
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
        }
    }

    SectionHeader("Volume leveling")
    SettingsCard {
        Leveling.entries.forEachIndexed { i, mode ->
            CheckRow(mode.label, selected = vm.leveling == mode, divider = i > 0) { vm.changeLeveling(mode) }
        }
    }
    Spacer(Modifier.height(12.dp))
    SettingsCard {
        Row(
            Modifier.fillMaxWidth()
                .clickable { if (vm.loudness.running) vm.loudness.stop() else vm.loudness.start() }
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Column {
                Text(
                    if (vm.loudness.running) "Stop scanning" else "Scan loudness",
                    fontSize = 17.sp, color = MaterialTheme.colorScheme.primary
                )
                Text(
                    if (vm.loudness.running) "Measuring ${vm.loudness.done} of ${vm.loudness.total} songs…"
                    else "${songCount(vm.loudness.measured)} measured. Scanning measures how loud each song on this phone is, for songs without ReplayGain info. Your files aren't changed.",
                    fontSize = 13.sp, color = Secondary
                )
            }
        }
        if (vm.loudness.running && vm.loudness.total > 0) {
            LinearProgressIndicator(
                progress = { vm.loudness.done.toFloat() / vm.loudness.total },
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            )
        }
    }
    Text(
        "Evens out loud and quiet songs. Uses ReplayGain info in your files; server songs use the numbers your server read from those tags, so they work at every streaming quality. Songs without any use the app's own loudness scan. Gapless playback is always on.",
        fontSize = 13.sp, color = Secondary,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
}

@Composable
private fun LibrarySettingsPage(vm: AppViewModel) {
    SectionHeader("Sort songs by")
    SettingsCard {
        SongSort.entries.forEachIndexed { i, sort ->
            CheckRow(sort.label, selected = vm.songSort == sort, divider = i > 0) { vm.changeSongSort(sort) }
        }
    }
    SectionHeader("Sort albums by")
    SettingsCard {
        AlbumSort.entries.forEachIndexed { i, sort ->
            CheckRow(sort.label, selected = vm.albumSort == sort, divider = i > 0) { vm.changeAlbumSort(sort) }
        }
    }
    SectionHeader("Linked songs")
    SettingsCard {
        SwitchRow(
            "Color groups from album art",
            "Groups without a custom color take one from their album art. When off, they use a fixed set of colors.",
            vm.artColorsEnabled
        ) { vm.changeArtColors(it) }
    }
    SectionHeader("Missing info")
    SettingsCard {
        SwitchRow(
            "Mark songs missing info",
            "Shows an orange mark on songs without a title, artist or album. Library → Missing Info lists every gap, including year, genre and artwork.",
            vm.flagMissingInfo
        ) { vm.changeFlagMissingInfo(it) }
    }
    SectionHeader("Music on this phone")
    SettingsCard {
        Row(
            Modifier.fillMaxWidth().clickable { vm.loadSongs() }.padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Text("Rescan music", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
    Text(
        "${songCount(vm.songs.size)} · ${vm.albums.size} albums · ${vm.artists.size} artists",
        fontSize = 13.sp, color = Secondary,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
}

@Composable
private fun AboutPage() {
    SettingsCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text("Linked Player", fontSize = 17.sp, modifier = Modifier.weight(1f))
            Text("Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})", fontSize = 17.sp, color = Secondary)
        }
    }
    Text(
        "Shuffle that keeps your linked songs in order.",
        fontSize = 13.sp, color = Secondary,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )

    // The debug log: errors and warnings from the last days, the watch's too, ready to paste.
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copying by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    SectionHeader("Debug log")
    SettingsCard {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = !copying) {
                copying = true
                scope.launch {
                    val text = withContext(Dispatchers.IO) {
                        val phone = com.linkedplayer.shared.DebugLog.text(ctx, "Linked Player")
                        val watch = runCatching {
                            WearNodes.request(ctx, com.linkedplayer.shared.WearPaths.WATCH_GET_LOG)?.let { String(it) }
                        }.getOrNull()
                        phone + if (watch.isNullOrBlank()) "\n(No watch log: the watch isn't connected.)\n" else "\n$watch"
                    }
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                    copied = "Copied ${text.lines().size} lines. Paste them to Claude."
                    copying = false
                }
            }.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (copying) "Collecting…" else "Copy debug log", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            if (copying) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().clickable { confirmClear = true }.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text("Clear debug log", fontSize = 17.sp, color = MaterialTheme.colorScheme.error)
        }
    }
    Text(
        copied ?: "Errors and warnings from the last week (playback, server, sync, Last.fm, the watch), " +
            "for when something goes wrong. Passwords, tokens and server addresses are left out.",
        fontSize = 13.sp, color = Secondary,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear the debug log?") },
            text = { Text("Starts it again from now, on this phone.") },
            confirmButton = { RedTextButton("Clear") { confirmClear = false; com.linkedplayer.shared.DebugLog.clear(ctx); copied = "Cleared." } },
            dismissButton = { RedTextButton("Cancel") { confirmClear = false } },
        )
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp)
            Text(detail, fontSize = 13.sp, color = Secondary)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Color(0xFF34C759),
                checkedThumbColor = Color.White,
                checkedBorderColor = Color.Transparent,
            )
        )
    }
}

private enum class ServerPage(val title: String) {
    Sync("Sync"), Streaming("Streaming"), Downloads("Downloads"), Cache("Song cache"), Copies("Phone songs"), Status("Server status")
}

/** The Server tab, connected: your account, Offline mode, then a short list of pages (like Settings). */
@Composable
private fun ServerSection(vm: AppViewModel, open: (ServerPage) -> Unit) {
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    LaunchedEffect(vm.server.address) {
        vm.server.refreshCacheUsage()
        if (vm.server.address != null) vm.server.refreshStatus()
    }

    if (vm.server.address == null) {
        SettingsCard {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "Stream your own music from a Navidrome (or other Subsonic) server, at home or anywhere with Tailscale.",
                    fontSize = 13.sp, color = Secondary
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url, onValueChange = { url = it }, singleLine = true,
                    label = { Text("Server address") }, placeholder = { Text("http://100.64.0.1:4533") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = user, onValueChange = { user = it }, singleLine = true,
                    label = { Text("Username") }, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password, onValueChange = { password = it }, singleLine = true,
                    label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                PillButton(
                    "Connect", Icons.Filled.Cloud, Modifier.fillMaxWidth(),
                    enabled = !vm.server.busy && url.isNotBlank() && user.isNotBlank() && password.isNotBlank()
                ) { vm.server.connect(url, user, password); password = "" }
                vm.server.status?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp)) }
                Text(
                    "Your password isn't saved; the app keeps a secure token instead.",
                    fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
        return
    }

    SettingsCard {
        Column(Modifier.padding(16.dp)) {
            Text("Connected as ${vm.server.username}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(vm.server.address.orEmpty(), fontSize = 13.sp, color = Secondary)
            Text("${songCount(vm.server.songTotal)} from the server", fontSize = 13.sp, color = Secondary)
            Spacer(Modifier.height(10.dp))
            Row {
                PillButton("Sync now", Icons.Filled.Sync, Modifier.weight(1f), enabled = !vm.server.busy) { vm.server.sync() }
                Spacer(Modifier.width(12.dp))
                PillButton("Disconnect", Icons.Filled.CloudOff, Modifier.weight(1f)) { vm.server.disconnect() }
            }
            if (vm.server.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
            vm.server.status?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp)) }
        }
    }


    Spacer(Modifier.height(16.dp))
    val offlineCtx = LocalContext.current
    SettingsCard {
        SwitchRow(
            "Offline mode",
            if (Offline.noNetwork) "On now: there's no connection." else "Only show and play songs you have without a connection.",
            Offline.manual || Offline.noNetwork,
        ) { Offline.changeManual(offlineCtx, it) }
    }
    Text(
        "Shows songs on this phone, downloads, and streamed songs saved whole in the song cache. " +
            "It turns on by itself when there's no connection.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )


    Spacer(Modifier.height(16.dp))
    SettingsCard {
        val syncNote = when {
            !ServerSync.enabled(LocalContext.current) -> "Off"
            ServerSync.syncing -> "Syncing…"
            ServerSync.lastError != null -> ServerSync.lastError!!
            ServerSync.lastSynced > 0 -> "Last synced " + playedAgo(ServerSync.lastSynced)
            else -> "Not synced yet"
        }
        CategoryRow("Sync", syncNote, Icons.Filled.Sync, false) { open(ServerPage.Sync) }
        CategoryRow(
            "Streaming",
            "Wi-Fi ${vm.server.wifiQuality.label} · mobile ${vm.server.mobileQuality.label}",
            Icons.Filled.Wifi, true
        ) { open(ServerPage.Streaming) }
        val done = vm.downloadStates.values.count { it == Downloads.State.Done }
        CategoryRow("Downloads", if (done == 1) "1 song downloaded" else "$done songs downloaded", Icons.Filled.Download, true) { open(ServerPage.Downloads) }
        CategoryRow("Song cache", "${vm.server.cacheUsedMb} MB used", Icons.Filled.Storage, true) { open(ServerPage.Cache) }
        CategoryRow("Phone songs", "Server copies and the better copy", Icons.Filled.PhoneAndroid, true) { open(ServerPage.Copies) }
        val st = vm.server.serverStatus
        CategoryRow(
            "Server status",
            when {
                vm.server.serverStatusError != null -> "Not reachable"
                st == null -> "Checking…"
                else -> "Online · answers in ${st.pingMs} ms"
            },
            Icons.Filled.Dns, true
        ) { open(ServerPage.Status) }
    }
}

@Composable
private fun ServerSyncPage(vm: AppViewModel) {
    val ctx = LocalContext.current
    var syncOn by remember { mutableStateOf(ServerSync.enabled(ctx)) }
    var showHistory by remember { mutableStateOf(false) }
    SectionHeader("Sync")
    SettingsCard {
        SwitchRow(
            "Keep in sync through the server",
            "Favorites, playlists, links, play counts and History stay the same on all your devices, like the iPhone app.",
            syncOn
        ) { syncOn = it; vm.changeServerSync(it) }
        if (syncOn) {
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !ServerSync.syncing) { vm.syncWithServer() }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Sync now", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
                    Text(
                        when {
                            ServerSync.syncing -> "Syncing…"
                            ServerSync.lastError != null -> ServerSync.lastError!!
                            ServerSync.lastSynced > 0 -> "Last synced " + playedAgo(ServerSync.lastSynced)
                            else -> "Not synced yet"
                        },
                        fontSize = 13.sp,
                        color = if (ServerSync.lastError != null && !ServerSync.syncing) MaterialTheme.colorScheme.error else Secondary
                    )
                }
                if (ServerSync.syncing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
            Row(
                Modifier.fillMaxWidth().clickable { showHistory = true }.padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Earlier versions", fontSize = 17.sp, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
            }
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
            var copyOn by remember { mutableStateOf(ServerSync.copyToNavidrome(ctx)) }
            SwitchRow(
                "Copy to Navidrome",
                "Favorites become stars and playlists ordinary playlists in Navidrome and other Subsonic apps. A one-way copy: changes made there don't come back, and links stay in Linked Player.",
                copyOn
            ) { copyOn = it; ServerSync.setCopyToNavidrome(ctx, it); if (it) vm.syncWithServer() }
        }
    }
    if (showHistory) SyncHistoryDialog(vm) { showHistory = false }
    Text(
        "Saved on your server in a hidden playlist called \"${RemoteLibrary.SYNC_PLAYLIST}\". " +
            "It syncs when the app opens, shortly after a change, and when you leave the app. " +
            "A copy is kept each day for a week (Earlier versions), to bring back a playlist or favorites that lost songs.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )

}

@Composable
private fun ServerStreamingPage(vm: AppViewModel) {
    SectionHeader("Streaming quality on Wi-Fi")
    SettingsCard {
        StreamQuality.entries.forEachIndexed { i, q ->
            CheckRow(q.label, selected = vm.server.wifiQuality == q, divider = i > 0) { vm.server.changeWifiQuality(q) }
        }
    }
    SectionHeader("Streaming quality on mobile data")
    SettingsCard {
        StreamQuality.entries.forEachIndexed { i, q ->
            CheckRow(q.label, selected = vm.server.mobileQuality == q, divider = i > 0) { vm.server.changeMobileQuality(q) }
        }
    }
    Text(
        "Original streams the file as it is (lossless stays lossless). Lower settings ask the server to convert to MP3, which starts faster and uses less data.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )

    SectionHeader("Load ahead")
    SettingsCard {
        listOf(0 to "Off", 1 to "Next song", 3 to "Next 3 songs", 5 to "Next 5 songs").forEachIndexed { i, (n, label) ->
            CheckRow(label, selected = vm.server.preloadCount == n, divider = i > 0) { vm.server.changePreloadCount(n) }
        }
    }
    Text(
        "Upcoming songs load in the background while you listen, so they start instantly with no gap, even if the signal drops.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
    SettingsCard {
        SwitchRow(
            "Load whole songs",
            "Loads all of the playing song right away instead of a few minutes at a time.",
            vm.server.wholeSong,
        ) { vm.server.changeWholeSong(it) }
    }
    Text(
        "So a weak signal later in the song can't interrupt it. Uses more data when you skip partway through. " +
            "A change applies the next time the app opens.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )

}

@Composable
private fun ServerDownloadsPage(vm: AppViewModel) {
    val ctx = LocalContext.current
    var nameTemplate by remember { mutableStateOf(DownloadNames.template(ctx)) }
    var editNames by remember { mutableStateOf(false) }
    val sampleSong = remember(vm.songs) { vm.songs.firstOrNull { RemoteLibrary.isRemote(it.id) && it.disc > 0 && it.year > 0 } ?: DownloadNames.sample }
    if (editNames) {
        FileNameDialog(nameTemplate, sampleSong, onDismiss = { editNames = false }) {
            DownloadNames.setTemplate(ctx, it)
            nameTemplate = DownloadNames.template(ctx)
            editNames = false
        }
    }

    SettingsCard {
        val done = vm.downloadStates.values.count { it == Downloads.State.Done }
        val pending = vm.downloadStates.values.count { it == Downloads.State.Pending }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                buildString {
                    append(if (done == 1) "1 song downloaded" else "$done songs downloaded")
                    if (pending > 0) append(" · $pending downloading")
                },
                fontSize = 17.sp
            )
            Text(
                "Download songs, albums or playlists from their ⋯ menu. They're saved to Music/Linked Player, play offline, and other apps can use them too.",
                fontSize = 13.sp, color = Secondary
            )
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
        Row(
            Modifier.fillMaxWidth().clickable { editNames = true }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("File names", fontSize = 17.sp)
                Text(
                    DownloadNames.build(sampleSong, nameTemplate) + ".flac",
                    fontSize = 13.sp, color = Secondary, maxLines = 2
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
        }
        if (done + pending > 0) {
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
            Row(Modifier.fillMaxWidth().clickable { vm.removeAllDownloads() }.padding(horizontal = 16.dp, vertical = 13.dp)) {
                Text("Remove all downloads", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
    }

    SectionHeader("Download quality")
    SettingsCard {
        CheckRow("Ask every time", selected = vm.downloadQuality == null, divider = false) { vm.changeDownloadQuality(null) }
        StreamQuality.entries.forEach { q ->
            CheckRow(
                if (q == StreamQuality.Original) "Original files" else "MP3 ${q.kbps} kbps",
                selected = vm.downloadQuality == q, divider = true
            ) { vm.changeDownloadQuality(q) }
        }
    }
    Text(
        "MP3 downloads take less space. Files already smaller than the chosen quality download as they are.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )

}

@Composable
private fun ServerCachePage(vm: AppViewModel) {
    var showCacheSongs by remember { mutableStateOf(false) }
    SettingsCard {
        listOf(512 to "512 MB", 1024 to "1 GB", 2048 to "2 GB", 5120 to "5 GB", 0 to "No limit").forEachIndexed { i, (mb, label) ->
            CheckRow(label, selected = vm.server.cacheSizeMb == mb, divider = i > 0) { vm.server.changeCacheSize(mb) }
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
        Row(
            Modifier.fillMaxWidth().clickable { showCacheSongs = true }.padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Songs in the cache", fontSize = 17.sp, modifier = Modifier.weight(1f))
            Text("${vm.server.cacheUsedMb} MB used", fontSize = 17.sp, color = Secondary)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
        Row(
            Modifier.fillMaxWidth().clickable { vm.server.clearStreamCache() }.padding(horizontal = 16.dp, vertical = 13.dp)
        ) {
            Text("Clear cache", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
        }
    }
    if (showCacheSongs) CacheSongsDialog(vm) { showCacheSongs = false; vm.server.refreshCacheUsage() }
    Text(
        "Songs you've played or loaded ahead stay in the cache on your phone (these aren't downloads), so replaying them uses no data. " +
            "When the cache is full, the songs you played longest ago are removed to make room, so streaming never gets stuck. " +
            "No limit keeps everything until the phone has less than 2 GB free. " +
            "A new size applies the next time the app opens.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
}

@Composable
private fun ServerCopiesPage(vm: AppViewModel) {
    val ctx = LocalContext.current
    SettingsCard {
        SwitchRow(
            "Hide server copies of phone songs",
            if (vm.hideStreamingCopies && vm.hiddenCopies > 0)
                "${vm.hiddenCopies} server songs are also on your phone, so only the phone copy is shown."
            else "When a song is both on your phone and on the server, show only the phone copy.",
            vm.hideStreamingCopies
        ) { vm.changeHideStreamingCopies(it) }
        var betterCopy by remember { mutableStateOf(BetterCopy.enabled(ctx)) }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
        SwitchRow(
            "Play the better copy",
            "When the phone's copy is compressed (MP3, AAC…) and your server has the song lossless (FLAC…), " +
                "stream the server's copy instead, while streaming quality is Original.",
            betterCopy
        ) {
            betterCopy = it
            BetterCopy.setEnabled(ctx, it)
            if (it) thread(priority = Thread.MIN_PRIORITY) { BetterCopy.scan(ctx, vm.songs.filterNot { s -> RemoteLibrary.isRemote(s.id) }) }
        }
    }

}

/** Pick a preset or write a template for download file names, with a live preview. */
@Composable
private fun FileNameDialog(current: String, sample: Song, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download file names") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Preview", fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 10.dp))
                Text(
                    "Music/Linked Player/" + DownloadNames.build(sample, text.ifBlank { DownloadNames.DEFAULT }) + ".flac",
                    fontSize = 14.sp, fontFamily = FontFamily.Monospace
                )
                Text("Tags (tap to add)", fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                DownloadNames.tokens.forEach { (token, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { text += token }.padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(token, fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(130.dp))
                        Text(label, fontSize = 14.sp, color = Secondary)
                    }
                }
                Text(
                    "/ starts a new folder. Anything in [ ] is left out when a tag inside is empty, so [{disc}-] only appears on albums with disc numbers. The file type is added for you.",
                    fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 8.dp)
                )
                Text("Presets", fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                DownloadNames.presets.forEach { (label, template) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { text = template }.padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(label, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        if (text.trim() == template) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                }
                Text(
                    "Applies to new downloads. Songs already downloaded keep their names.",
                    fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 10.dp)
                )
            }
        },
        confirmButton = { RedTextButton("Save") { onSave(text) } },
        dismissButton = { RedTextButton("Cancel", onClick = onDismiss) }
    )
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text, fontSize = 13.sp, color = Secondary,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 6.dp)
    )
}

@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(content = content)
    }
}

@Composable
private fun CheckRow(label: String, selected: Boolean, divider: Boolean, onClick: () -> Unit) {
    Column {
        if (divider) {
            HorizontalDivider(
                thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(start = 16.dp)
            )
        }
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, fontSize = 17.sp, modifier = Modifier.weight(1f))
            if (selected) {
                Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** Server tab → Server status: what the server is, how big the library is, when it last scanned. */
@Composable
private fun ServerStatusSection(vm: AppViewModel) {
    LaunchedEffect(vm.server.address) { vm.server.refreshStatus() }
    val st = vm.server.serverStatus
    SettingsCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            val err = vm.server.serverStatusError
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (err == null && st != null) Color(0xFF34C759) else if (err != null) Color(0xFFFF3B30) else Secondary))
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        err != null -> "Not reachable"
                        st == null -> "Checking…"
                        else -> "Online · answers in ${st.pingMs} ms"
                    },
                    fontSize = 17.sp, modifier = Modifier.weight(1f)
                )
                if (vm.server.checkingStatus) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            if (err != null) Text(err, fontSize = 13.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
            if (st != null) {
                val lines = listOfNotNull(
                    "${st.software} ${st.version}".trim(),
                    if (st.songs > 0) "${songCount(st.songs)} on the server" + (if (st.folders > 0) " in ${st.folders} folders" else "") else null,
                    when {
                        st.scanning -> "Scanning for new music now…"
                        st.lastScan > 0 -> "Last scanned " + playedAgo(st.lastScan)
                        else -> null
                    },
                )
                lines.forEach { Text(it, fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 2.dp)) }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
        Row(Modifier.fillMaxWidth().clickable { vm.server.refreshStatus() }.padding(horizontal = 16.dp, vertical = 13.dp)) {
            Text("Check again", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
        Row(Modifier.fillMaxWidth().clickable { vm.server.startScan() }.padding(horizontal = 16.dp, vertical = 13.dp)) {
            Text("Scan for new music", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
    Text(
        "Scan for new music asks the server to look for songs you've uploaded (admin users only). " +
            "Then use Sync now on the Server page to bring them into the app.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)
    )
}

/**
 * Server tab → Sync → Earlier versions: the daily copies of the sync data (a week), and putting a
 * playlist's or the favorites' songs from one of those days back.
 */
@Composable
private fun SyncHistoryDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var days by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var day by remember { mutableStateOf<Pair<String, String>?>(null) }
    var then by remember { mutableStateOf<com.linkedplayer.shared.SyncData?>(null) }
    val now = remember { ServerSync.lastSynced(ctx) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { ServerSync.historyDays(ctx) } }
            .onSuccess { days = it }.onFailure { error = it.message ?: "Couldn't reach the server." }
    }
    LaunchedEffect(day) {
        val d = day ?: return@LaunchedEffect
        then = null
        withContext(Dispatchers.IO) { runCatching { ServerSync.historyDay(ctx, d.first) } }
            .onSuccess { then = it }.onFailure { error = it.message ?: "Couldn't read that day." }
    }
    fun restore(id: String?, what: String) {
        val t = then ?: return
        ServerSync.restore(t, id)
        vm.syncWithServer()
        vm.showSnack("Putting back $what from ${day?.second.orEmpty()}…")
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(day?.let { "Sync data on ${it.second}" } ?: "Earlier versions") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 14.sp) }
                val d = day
                if (d == null) {
                    val list = days
                    when {
                        list == null && error == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        list != null && list.isEmpty() -> Text("No copies yet. The first sync of each day saves one.", color = Secondary, fontSize = 14.sp)
                        list != null -> {
                            Text("A copy of your playlists, favorites and links from each day, the last 7 days.", color = Secondary, fontSize = 13.sp)
                            list.forEach { item ->
                                Text(item.second, fontSize = 17.sp, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.fillMaxWidth().clickable { day = item }.padding(vertical = 10.dp))
                            }
                        }
                    }
                } else {
                    val t = then
                    if (t == null && error == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    if (t != null) {
                        Text("Restoring puts back the songs a playlist had that day; songs added since stay.", color = Secondary, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        val favMissing = com.linkedplayer.shared.SyncHistory.missingFavorites(now, t)
                        SyncHistoryRow("Favorite Songs", "${songCount(t.favorites.size)} then" + if (favMissing > 0) " · $favMissing not favorites now" else " · all still there",
                            enabled = favMissing > 0) { restore(null, "favorite songs") }
                        com.linkedplayer.shared.SyncHistory.compare(now, t).forEach { p ->
                            val detail = songCount(p.songsThen) + " then · " + when {
                                p.deleted -> "deleted since"
                                p.missingNow > 0 -> "${p.missingNow} not in it now"
                                else -> "all still there"
                            }
                            SyncHistoryRow(p.name, detail, enabled = p.deleted || p.missingNow > 0) { restore(p.id, "\"${p.name}\"") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { if (day != null) TextButton(onClick = { day = null; then = null; error = null }) { Text("Other days") } },
    )
}

@Composable
private fun SyncHistoryRow(name: String, detail: String, enabled: Boolean, onRestore: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 16.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(detail, fontSize = 13.sp, color = Secondary)
        }
        TextButton(onClick = onRestore, enabled = enabled) { Text("Restore") }
    }
}
