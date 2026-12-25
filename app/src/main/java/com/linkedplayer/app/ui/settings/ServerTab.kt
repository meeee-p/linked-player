package com.linkedplayer.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.common.playedAgo
import com.linkedplayer.app.library.BetterCopy
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.server.DownloadNames
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.ServerSync
import com.linkedplayer.app.server.StreamQuality
import com.linkedplayer.app.server.Subsonic
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.state.ServerState
import com.linkedplayer.app.ui.parts.ActionRow
import com.linkedplayer.app.ui.parts.CATEGORY_INSET
import com.linkedplayer.app.ui.parts.CategoryRow
import com.linkedplayer.app.ui.parts.ChoiceCard
import com.linkedplayer.app.ui.parts.ChoiceRows
import com.linkedplayer.app.ui.parts.OpensRow
import com.linkedplayer.app.ui.parts.PagedTab
import com.linkedplayer.app.ui.parts.PillButton
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.SettingsCard
import com.linkedplayer.app.ui.parts.SettingsHeader
import com.linkedplayer.app.ui.parts.SettingsNote
import com.linkedplayer.app.ui.parts.SwitchRow
import com.linkedplayer.shared.songCount
import kotlin.concurrent.thread

private enum class ServerPage(val title: String) {
    Sync("Sync"), Streaming("Streaming"), Downloads("Downloads"), Cache("Song cache"), Copies("Phone songs"), Status("Server status")
}

/** The Server tab: signing in, or your account, Offline mode and a short list of pages (like Settings). */
@Composable
internal fun ServerTab(vm: AppViewModel, reselect: Int) {
    val server = vm.server
    LaunchedEffect(server.address) {
        server.refreshCacheUsage()
        if (server.address != null) server.check()
    }
    PagedTab<ServerPage>("Server", reselect, { it.title }, home = { open -> if (server.address == null) SignIn(server) else Connected(vm, open) }) { page ->
        when (page) {
            ServerPage.Sync -> SyncPage(vm)
            ServerPage.Streaming -> StreamingPage(server)
            ServerPage.Downloads -> DownloadsPage(vm)
            ServerPage.Cache -> CachePage(vm)
            ServerPage.Copies -> CopiesPage(vm)
            ServerPage.Status -> StatusPage(server)
        }
    }
}

@Composable
private fun SignIn(server: ServerState) {
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    SettingsCard {
        Column(Modifier.padding(16.dp)) {
            Text(
                "Stream your own music from a Navidrome (or other Subsonic) server, at home or anywhere with Tailscale.",
                fontSize = 13.sp, color = Secondary
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Server address") }, placeholder = { Text("http://100.64.0.1:4533") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true,
            )
            OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("Username") }, singleLine = true)
            PasswordField(password) { password = it }
            Spacer(Modifier.height(10.dp))
            PillButton(
                "Connect", Icons.Filled.Cloud, Modifier.fillMaxWidth(),
                enabled = !server.busy && url.isNotBlank() && user.isNotBlank() && password.isNotBlank()
            ) { server.connect(url, user, password); password = "" }
            StatusLine(server)
            Text(
                "Your password isn't saved; the app keeps a secure token instead.",
                fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

/** What the server said last. */
@Composable
private fun StatusLine(server: ServerState) {
    server.status?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp)) }
}

@Composable
private fun Connected(vm: AppViewModel, open: (ServerPage) -> Unit) {
    val ctx = LocalContext.current
    val server = vm.server
    SettingsCard {
        Column(Modifier.padding(16.dp)) {
            Text("Connected as ${server.username}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(server.address.orEmpty(), fontSize = 13.sp, color = Secondary)
            Text("${songCount(server.songTotal)} from the server", fontSize = 13.sp, color = Secondary)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton("Sync now", Icons.Filled.Sync, Modifier.weight(1f), enabled = !server.busy) { server.sync() }
                PillButton("Disconnect", Icons.Filled.CloudOff, Modifier.weight(1f)) { server.disconnect() }
            }
            if (server.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
            StatusLine(server)
        }
    }
    Spacer(Modifier.height(16.dp))
    SettingsCard {
        SwitchRow(
            "Offline mode",
            if (Offline.noNetwork) "On now: there's no connection." else "Only show and play songs you have without a connection.",
            Offline.manual || Offline.noNetwork,
        ) { Offline.changeManual(ctx, it) }
    }
    SettingsNote(
        "Shows songs on this phone, downloads, and streamed songs saved whole in the song cache. It turns on by itself when there's no connection."
    )
    Spacer(Modifier.height(16.dp))
    SettingsCard(CATEGORY_INSET) {
        CategoryRow("Sync", if (vm.sync.on) lastSync() else "Off", Icons.Filled.Sync) { open(ServerPage.Sync) }
        CategoryRow("Streaming", "Wi-Fi ${server.wifiQuality.label} · mobile ${server.mobileQuality.label}", Icons.Filled.Wifi) { open(ServerPage.Streaming) }
        CategoryRow("Downloads", downloaded(vm), Icons.Filled.Download) { open(ServerPage.Downloads) }
        CategoryRow("Song cache", "${server.cacheUsedMb} MB used", Icons.Filled.Storage) { open(ServerPage.Cache) }
        CategoryRow("Phone songs", "Server copies and the better copy", Icons.Filled.PhoneAndroid) { open(ServerPage.Copies) }
        CategoryRow("Server status", reachable(server), Icons.Filled.Dns) { open(ServerPage.Status) }
    }
}

private fun lastSync(): String = when {
    ServerSync.syncing -> "Syncing…"
    ServerSync.lastSynced > 0 && ServerSync.lastError == null -> "Last synced " + playedAgo(ServerSync.lastSynced)
    else -> ServerSync.lastError ?: "Not synced yet"
}

private fun downloaded(vm: AppViewModel): String =
    vm.downloads.states.values.count { it == Downloads.State.Done }.let { if (it == 1) "1 song downloaded" else "$it songs downloaded" }

private fun reachable(server: ServerState): String = when {
    server.healthError != null -> "Not reachable"
    else -> server.health?.let { "Online · answers in ${it.pingMs} ms" } ?: "Checking…"
}

@Composable
private fun SyncPage(vm: AppViewModel) {
    val ctx = LocalContext.current
    var copyOn by remember { mutableStateOf(ServerSync.copyToNavidrome(ctx)) }
    var showHistory by remember { mutableStateOf(false) }
    if (showHistory) SyncHistoryDialog(vm) { showHistory = false }
    SettingsHeader("Sync")
    SettingsCard {
        SwitchRow(
            "Keep in sync through the server",
            "Favorites, playlists, links, play counts and History stay the same on all your devices, like the iPhone app.", vm.sync.on
        ) { vm.sync.on = it }
        if (vm.sync.on) {
            ActionRow(
                "Sync now", lastSync(), enabled = !ServerSync.syncing, busy = ServerSync.syncing,
                detailColor = if (ServerSync.lastError != null && !ServerSync.syncing) MaterialTheme.colorScheme.error else Secondary,
            ) { vm.sync.start() }
            OpensRow("Earlier versions") { showHistory = true }
            SwitchRow(
                "Copy to Navidrome",
                "Favorites become stars and playlists ordinary playlists in Navidrome and other Subsonic apps. A one-way copy: changes made there don't come back, and links stay in Linked Player.",
                copyOn
            ) { copyOn = it; ServerSync.setCopyToNavidrome(ctx, it); if (it) vm.sync.start() }
        }
    }
    SettingsNote(
        "Saved on your server in a hidden playlist called \"${ServerSync.SYNC_PLAYLIST}\". " +
            "It syncs when the app opens, shortly after a change, and when you leave the app. " +
            "A copy is kept each day for a week (Earlier versions), to bring back a playlist or favorites that lost songs."
    )
}

@Composable
private fun StreamingPage(server: ServerState) {
    val qualities = StreamQuality.entries.map { it to it.label }
    SettingsHeader("Streaming quality on Wi-Fi")
    ChoiceCard(qualities, server.wifiQuality, { server.wifiQuality = it })
    SettingsHeader("Streaming quality on mobile data")
    ChoiceCard(qualities, server.mobileQuality, { server.mobileQuality = it })
    SettingsNote(
        "Original streams the file as it is (lossless stays lossless). Lower settings ask the server to convert to MP3, which starts faster and uses less data."
    )
    SettingsHeader("Load ahead")
    ChoiceCard(listOf(0 to "Off", 1 to "Next song", 3 to "Next 3 songs", 5 to "Next 5 songs"), server.preloadCount, { server.preloadCount = it })
    SettingsNote("Upcoming songs load in the background while you listen, so they start instantly with no gap, even if the signal drops.")
    SettingsCard {
        SwitchRow(
            "Load whole songs", "Loads all of the playing song right away instead of a few minutes at a time.", server.wholeSong, { server.wholeSong = it }
        )
    }
    SettingsNote(
        "So a weak signal later in the song can't interrupt it. Uses more data when you skip partway through. " +
            "A change applies the next time the app opens."
    )
}

@Composable
private fun DownloadsPage(vm: AppViewModel) {
    val ctx = LocalContext.current
    var names by remember { mutableStateOf(DownloadNames.template(ctx)) }
    var editNames by remember { mutableStateOf(false) }
    val sample = remember(vm.songs) { vm.songs.firstOrNull { RemoteLibrary.isRemote(it.id) && it.disc > 0 && it.year > 0 } ?: DownloadNames.sample }
    if (editNames) FileNameDialog(names, sample, onDismiss = { editNames = false }) {
        DownloadNames.setTemplate(ctx, it)
        names = DownloadNames.template(ctx)
        editNames = false
    }

    val pending = vm.downloads.states.values.count { it == Downloads.State.Pending }
    SettingsCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(downloaded(vm) + if (pending > 0) " · $pending downloading" else "", fontSize = 17.sp)
            Text(
                "Download songs, albums or playlists from their ⋯ menu. They're saved to Music/Linked Player, play offline, and other apps can use them too.",
                fontSize = 13.sp, color = Secondary
            )
        }
        OpensRow("File names", detail = DownloadNames.build(sample, names) + ".flac") { editNames = true }
        if (pending > 0 || Downloads.State.Done in vm.downloads.states.values) ActionRow("Remove all downloads") { vm.downloads.removeAll() }
    }
    SettingsHeader("Download quality")
    val qualities = StreamQuality.entries.map { it to if (it == StreamQuality.Original) "Original files" else "MP3 ${it.kbps} kbps" }
    ChoiceCard(listOf<Pair<StreamQuality?, String>>(null to "Ask every time") + qualities, vm.settings.downloadQuality, { vm.settings.downloadQuality = it })
    SettingsNote("MP3 downloads take less space. Files already smaller than the chosen quality download as they are.")
}

@Composable
private fun CachePage(vm: AppViewModel) {
    val server = vm.server
    var showSongs by remember { mutableStateOf(false) }
    if (showSongs) CacheSongsDialog(vm) { showSongs = false; server.refreshCacheUsage() }
    SettingsCard {
        ChoiceRows(listOf(512 to "512 MB", 1024 to "1 GB", 2048 to "2 GB", 5120 to "5 GB", 0 to "No limit"), server.cacheSizeMb, { server.cacheSizeMb = it })
        OpensRow("Songs in the cache", "${server.cacheUsedMb} MB used") { showSongs = true }
        ActionRow("Clear cache") { server.clearStreamCache() }
    }
    SettingsNote(
        "Songs you've played or loaded ahead stay in the cache on your phone (these aren't downloads), so replaying them uses no data. " +
            "When the cache is full, the songs you played longest ago are removed to make room, so streaming never gets stuck. " +
            "No limit keeps everything until the phone has less than 2 GB free. " +
            "A new size applies the next time the app opens."
    )
}

@Composable
private fun CopiesPage(vm: AppViewModel) {
    val ctx = LocalContext.current
    var betterCopy by remember { mutableStateOf(BetterCopy.enabled(ctx)) }
    SettingsCard {
        SwitchRow(
            "Hide server copies of phone songs",
            if (vm.settings.hideStreamingCopies && vm.hiddenCopies > 0) "${vm.hiddenCopies} server songs are also on your phone, so only the phone copy is shown."
            else "When a song is both on your phone and on the server, show only the phone copy.",
            vm.settings.hideStreamingCopies, { vm.settings.hideStreamingCopies = it; vm.loadSongs() }
        )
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

/** What the server is, how big its library is, and when it last looked for new songs. */
@Composable
private fun StatusPage(server: ServerState) {
    LaunchedEffect(server.address) { server.check() }
    val status = server.health
    val error = server.healthError
    SettingsCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val light = if (error != null) Color(0xFFFF3B30) else if (status != null) Color(0xFF34C759) else Secondary
                Box(Modifier.size(10.dp).clip(CircleShape).background(light))
                Spacer(Modifier.width(8.dp))
                Text(reachable(server), fontSize = 17.sp, modifier = Modifier.weight(1f))
                if (server.checking) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            if (error != null) Text(error, fontSize = 13.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
            if (status != null) listOfNotNull(
                "${status.software} ${status.version}".trim(),
                if (status.songs > 0) "${songCount(status.songs)} on the server" + (if (status.folders > 0) " in ${status.folders} folders" else "") else null,
                when {
                    status.scanning -> "Scanning for new music now…"
                    status.lastScan > 0 -> "Last scanned " + playedAgo(status.lastScan)
                    else -> null
                },
            ).forEach { Text(it, fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 2.dp)) }
        }
        ActionRow("Check again") { server.check() }
        ActionRow("Scan for new music") { server.startScan() }
    }
    SettingsNote(
        "Scan for new music asks the server to look for songs you've uploaded (admin users only). " +
            "Then use Sync now on the Server page to bring them into the app."
    )
}
