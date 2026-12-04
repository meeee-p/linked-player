package com.linkedplayer.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser

/** A grouped card, like the phones' settings. */
@Composable
fun Card(title: String? = null, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).widthIn(max = 760.dp)) {
        if (title != null) Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Secondary, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
        if (footer != null) Text(footer, fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }
}

@Composable
fun SwitchRow(title: String, detail: String? = null, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) Color.Unspecified else Secondary)
            if (detail != null) Text(detail, fontSize = 12.sp, color = Secondary)
        }
        Switch(checked, onChange, enabled = enabled)
    }
}

// ---------------- Server ----------------

@Composable
fun ServerPage() {
    val c = App.server
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageHeader("Server")
        if (c == null) {
            Card(footer = "Your password isn't saved; the app keeps a secure token instead.") {
                Text("Stream your own music from your Navidrome (or other Subsonic) server. At home, its local address works (like http://192.168.1.20:4533); away from home, use its Tailscale Funnel address (https://…ts.net).", fontSize = 13.sp, color = Secondary)
                OutlinedTextField(url, { url = it }, label = { Text("Server address") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        connecting = true
                        appScope.launch { App.connect(url, user, password); password = ""; connecting = false }
                    }, enabled = !connecting && url.isNotBlank() && user.isNotBlank() && password.isNotBlank()) { Text("Connect") }
                    if (connecting) { Spacer(Modifier.width(12.dp)); CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                }
                App.libraryStatus?.let { Text(it, fontSize = 13.sp, color = Secondary) }
            }
            return@Column
        }
        Card {
            Text("Connected as ${c.user}", fontWeight = FontWeight.SemiBold)
            Text(c.url, color = Secondary, fontSize = 13.sp)
            Text("${songCount(App.serverSongs.size)} on the server", color = Secondary, fontSize = 13.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { appScope.launch { App.syncLibrary(); Sync.sync() } }, enabled = !App.librarySyncing) { Text("Sync Now") }
                if (App.librarySyncing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                TextButton(onClick = { App.disconnect() }) { Text("Disconnect") }
            }
            App.libraryStatus?.let { Text(it, fontSize = 13.sp, color = Secondary) }
        }
        ServerStatusCard(c)
        var showHistory by remember { mutableStateOf(false) }
        Card("Sync", footer = "Favorites, playlists, links, play counts and History stay the same as on your phones. They're kept on your server in a hidden playlist called “${Subsonic.SYNC_PLAYLIST}”, with a copy each day for a week (Earlier Versions) to bring back a playlist or favorites that lost songs.") {
            SwitchRow("Keep in sync through the server", checked = Sync.enabled) { Sync.changeEnabled(it) }
            if (Sync.enabled) {
                val _tick = App.syncTick
                Text(
                    when {
                        Sync.syncing -> "Syncing…"
                        Sync.lastError != null -> Sync.lastError!!
                        Sync.lastSynced > 0 -> "Last synced " + agoText(Sync.lastSynced)
                        else -> "Not synced yet"
                    },
                    fontSize = 13.sp, color = if (Sync.lastError != null && !Sync.syncing) MaterialTheme.colorScheme.error else Secondary
                )
                TextButton(onClick = { showHistory = true }) { Text("Earlier Versions…") }
                SwitchRow(
                    "Copy to Navidrome",
                    "Favorites become stars and playlists ordinary playlists in Navidrome and other Subsonic apps. A one-way copy: changes made there don't come back, and links stay in Linked Player.",
                    Sync.copyToNavidrome
                ) { Sync.changeCopyToNavidrome(it) }
            }
        }
        if (showHistory) SyncHistoryDialog { showHistory = false }
        Card("Offline Mode", footer = "Only shows and plays songs on this PC (your folders and downloads). Turns on by itself while the server can't be reached.") {
            SwitchRow("Offline mode", if (Offline.unreachable) "On now: the server can't be reached." else null, Offline.manual || Offline.unreachable) { Offline.changeManual(it) }
        }
        Card("Streaming Quality", footer = "Original sends each file as it is (FLAC stays FLAC). The others ask the server to convert to MP3, which uses less data.") {
            StreamQuality.entries.forEach { q -> RadioRow(q.label, App.quality == q) { App.changeQuality(q) } }
        }
        Card("Library", footer = "Play the better copy: when this PC's file is compressed (AAC or MP3) and your server has the song lossless, the server's copy plays instead, while streaming quality is Original.") {
            SwitchRow("Hide server copies of songs on this PC", if (App.hideCopies && App.hiddenCopies > 0) "${App.hiddenCopies} server songs are also on this PC, so only the PC's copy is shown." else null, App.hideCopies) { App.changeHideCopies(it) }
            SwitchRow("Play the better copy", checked = App.preferBetterCopy) { App.changePreferBetterCopy(it) }
        }
        Card("Downloads", footer = "Downloaded songs play from this PC, without the server. Right-click a song or use the download button on an album.") {
            Text("Save to: ${Downloads.folder.absolutePath}", fontSize = 13.sp)
            TextButton(onClick = { pickFolder("Where should downloads go?")?.let { Downloads.changeFolder(it) } }) { Text("Change Folder…") }
            Text("Quality", fontWeight = FontWeight.SemiBold)
            StreamQuality.entries.forEach { q -> RadioRow(if (q == StreamQuality.Original) "Original (as on the server)" else "MP3 ${q.label}", Downloads.quality == q) { Downloads.changeQuality(q) } }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Server page → Sync → Earlier Versions: the daily copies (a week) and putting songs back from one. */
@Composable
private fun SyncHistoryDialog(onDismiss: () -> Unit) {
    var days by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var day by remember { mutableStateOf<Pair<String, String>?>(null) }
    var then by remember { mutableStateOf<com.linkedplayer.shared.SyncData?>(null) }
    var now by remember { mutableStateOf(com.linkedplayer.shared.SyncData()) }
    LaunchedEffect(Unit) {
        now = Sync.lastSyncedData()
        try { days = Sync.historyDays() } catch (e: Exception) { error = e.message ?: "Couldn't reach the server." }
    }
    LaunchedEffect(day) {
        val d = day ?: return@LaunchedEffect
        then = null
        try { then = Sync.historyDay(d.first) } catch (e: Exception) { error = e.message ?: "Couldn't read that day." }
    }
    fun restore(id: String?, what: String) {
        val t = then ?: return
        Sync.restore(t, id)
        App.showSnack("Putting back $what from ${day?.second.orEmpty()}…")
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(day?.let { "Sync Data on ${it.second}" } ?: "Earlier Versions") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).widthIn(min = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val d = day
                if (d == null) {
                    val list = days
                    when {
                        list == null && error == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        list != null && list.isEmpty() -> Text("No copies yet. The first sync of each day saves one.", color = Secondary)
                        list != null -> {
                            Text("A copy of your playlists, favorites and links from each day, the last 7 days.", color = Secondary, fontSize = 13.sp)
                            list.forEach { item -> TextButton(onClick = { day = item }) { Text(item.second) } }
                        }
                    }
                } else {
                    val t = then
                    if (t == null && error == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    if (t != null) {
                        Text("Restoring puts back the songs a playlist had that day; songs added since stay.", color = Secondary, fontSize = 13.sp)
                        val favMissing = com.linkedplayer.shared.SyncHistory.missingFavorites(now, t)
                        HistoryRow("Favorite Songs", "${songCount(t.favorites.size)} then" + if (favMissing > 0) " · $favMissing not favorites now" else " · all still there", favMissing > 0) { restore(null, "favorite songs") }
                        com.linkedplayer.shared.SyncHistory.compare(now, t).forEach { p ->
                            val detail = songCount(p.songsThen) + " then · " + when {
                                p.deleted -> "deleted since"
                                p.missingNow > 0 -> "${p.missingNow} not in it now"
                                else -> "all still there"
                            }
                            HistoryRow(p.name, detail, p.deleted || p.missingNow > 0) { restore(p.id, "“${p.name}”") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { if (day != null) TextButton(onClick = { day = null; then = null; error = null }) { Text("Other Days") } },
    )
}

@Composable
private fun HistoryRow(name: String, detail: String, enabled: Boolean, onRestore: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 1)
            Text(detail, fontSize = 12.sp, color = Secondary)
        }
        TextButton(onClick = onRestore, enabled = enabled) { Text("Restore") }
    }
}

/** Server page → Server Status: is it up, what it is, how much music, when it last scanned. */
@Composable
private fun ServerStatusCard(c: ServerConfig) {
    var status by remember { mutableStateOf<Subsonic.Status?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun check() {
        if (checking) return
        checking = true
        scope.launch {
            try { status = Subsonic.status(c); error = null } catch (e: Exception) { error = e.message ?: "Couldn't reach the server." }
            checking = false
        }
    }
    LaunchedEffect(c) { check() }
    Card("Server Status", footer = "Scan for New Music asks the server to look for songs you've uploaded (admin users only). Then Sync Now brings them in.") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(when { error != null -> Color(0xFFFF3B30); status != null -> Color(0xFF34C759); else -> Secondary }))
            Spacer(Modifier.width(8.dp))
            Text(when { error != null -> "Not reachable"; status == null -> "Checking…"; else -> "Online · answers in ${status!!.pingMs} ms" }, modifier = Modifier.weight(1f))
            if (checking) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        error?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.error) }
        status?.let { st ->
            Text("${st.software} ${st.version}".trim(), fontSize = 13.sp, color = Secondary)
            if (st.songs > 0) Text("${songCount(st.songs)} on the server" + (if (st.folders > 0) " in ${st.folders} folders" else ""), fontSize = 13.sp, color = Secondary)
            if (st.scanning) Text("Scanning for new music now…", fontSize = 13.sp, color = Secondary)
            else if (st.lastScan > 0) Text("Last scanned " + agoText(st.lastScan), fontSize = 13.sp, color = Secondary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { check() }) { Text("Check Again") }
            TextButton(onClick = {
                scope.launch {
                    note = try { Subsonic.startScan(c); DebugLog.info("server", "Asked the server to scan"); "Scanning the server's music…" } catch (e: Exception) { e.message }
                    kotlinx.coroutines.delay(3_000); check()
                }
            }) { Text("Scan for New Music") }
        }
        note?.let { Text(it, fontSize = 13.sp, color = Secondary) }
    }
}

@Composable
fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick)
        Text(label)
    }
}

fun pickFolder(title: String): String? {
    val chooser = JFileChooser().apply { dialogTitle = title; fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; isAcceptAllFileFilterUsed = false }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile.absolutePath else null
}

// ---------------- Settings ----------------

@Composable
fun SettingsPage() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageHeader("Settings")
        Card("Appearance") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { t -> FilterChip(App.theme == t, onClick = { App.changeTheme(t) }, label = { Text(t.label) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AccentChoice.entries.forEach { a ->
                    Box(Modifier.size(30.dp).clip(CircleShape).background(a.color).clickable { App.changeAccent(a) }, contentAlignment = Alignment.Center) {
                        if (App.accent == a) Icon(Icons.Filled.Check, a.label, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Card("Linked Songs", footer = "Each linked group's bar takes its color from the album cover (gray for black-and-white covers), unless you pick one on the Linked page.") {
            SwitchRow("Link colors from album art", checked = GroupArtColors.enabled) { GroupArtColors.changeEnabled(it) }
        }
        SoundSettings()
        Card("Library", footer = "Every song in these folders (and their subfolders) is in your library, like the songs on your phone.") {
            App.musicFolders.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { App.changeMusicFolders(App.musicFolders - f) }) { Icon(Icons.Filled.Close, "Remove folder", tint = Secondary) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { pickFolder("Add a music folder")?.let { App.changeMusicFolders(App.musicFolders + it) } }) { Text("Add Folder…") }
                TextButton(onClick = { App.scanLocal() }, enabled = !App.localScanning) { Text("Rescan") }
                if (App.localScanning) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text(scanText(), fontSize = 13.sp, color = Secondary) }
                else Text("${songCount(App.localSongs.size)} on this PC", fontSize = 13.sp, color = Secondary)
            }
            SwitchRow("Smart shuffle", "Spreads artists out (linked songs always stay together).", App.smartShuffle) { App.changeSmartShuffle(it) }
        }
        LastFmSettings()
        Card("About") {
            Text("Linked Player for Windows ${BuildInfo.VERSION} (build ${BuildInfo.BUILD})", fontWeight = FontWeight.SemiBold)
            Text(if (Player.available) "Playback: libmpv, WASAPI" else "Playback isn't available: libmpv-2.dll is missing.", fontSize = 13.sp, color = Secondary)
            Text("Shuffle that keeps your linked songs together and in order.", fontSize = 13.sp, color = Secondary)
            Text("Data folder: ${Files.dir.absolutePath}", fontSize = 12.sp, color = Secondary)
        }
        DebugLogCard()
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SoundSettings() {
    LaunchedEffect(Unit) { Player.refreshDevices() }
    Card("Sound", footer = if (Player.bitPerfect)
        "Bit-perfect: Linked Player takes the output device for itself (WASAPI exclusive mode) and sends each file's samples untouched, at its own sample rate. Other apps can't play sound meanwhile, and the volume slider, equalizer and volume leveling are off: use your DAC's volume."
    else "Shared mode: Windows mixes Linked Player with other sounds, and the volume slider, equalizer and volume leveling work.") {
        var deviceMenu by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Output", modifier = Modifier.weight(1f))
            Box {
                TextButton(onClick = { Player.refreshDevices(); deviceMenu = true }) {
                    Text(Player.devices.firstOrNull { it.name == Player.device }?.description ?: if (Player.device == "auto") "Windows default" else Player.device)
                }
                DropdownMenu(deviceMenu, onDismissRequest = { deviceMenu = false }) {
                    Player.devices.forEach { d ->
                        DropdownMenuItem(text = { Text(if (d.name == "auto") "Windows default" else d.description) }, onClick = { deviceMenu = false; Player.changeDevice(d.name) },
                            trailingIcon = { if (d.name == Player.device) Icon(Icons.Filled.Check, null) })
                    }
                }
            }
        }
        SwitchRow("Bit-perfect (exclusive mode)", "For a DAC: the file's own sample rate and bits, nothing changed.", Player.bitPerfect) { Player.changeBitPerfect(it) }
        Text("Volume leveling", color = if (Player.bitPerfect) Secondary else Color.Unspecified)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("no" to "Off", "track" to "By song", "album" to "By album").forEach { (v, l) ->
                FilterChip(Player.leveling == v, onClick = { Player.changeLeveling(v) }, label = { Text(l) }, enabled = !Player.bitPerfect)
            }
        }
        Text("Uses ReplayGain tags in your files.", fontSize = 12.sp, color = Secondary)
    }
    EqualizerSettings()
}

@Composable
private fun EqualizerSettings() {
    var importing by remember { mutableStateOf(false) }
    Card("Equalizer", footer = "Graphic: 10 bands. Headphone EQ: paste or open an AutoEq, Equalizer APO or PEQdB profile (Preamp and Filter lines).") {
        SwitchRow("Equalizer", if (Player.bitPerfect) "Off in bit-perfect mode." else null, Equalizer.enabled, enabled = !Player.bitPerfect) { Equalizer.changeEnabled(it) }
        SwitchRow("Separate equalizer per output", "Each output device (your DAC, the speakers…) keeps its own equalizer; switching the output brings its setup back.", Equalizer.perDevice) { Equalizer.changePerDevice(it) }
        if (Equalizer.enabled && !Player.bitPerfect) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(Equalizer.mode == "graphic", onClick = { Equalizer.changeMode("graphic") }, label = { Text("Graphic") })
                FilterChip(Equalizer.mode == "parametric", onClick = { Equalizer.changeMode("parametric") }, label = { Text("Headphone EQ") })
            }
            if (Equalizer.mode == "graphic") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Equalizer.Preset.entries.forEach { p -> AssistChip(onClick = { Equalizer.usePreset(p) }, label = { Text(p.label, fontSize = 12.sp) }) }
                }
                Equalizer.bands.forEachIndexed { i, f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (f >= 1000) "${f / 1000}k" else "$f", fontSize = 12.sp, modifier = Modifier.width(40.dp))
                        Slider(Equalizer.gains[i].toFloat(), { Equalizer.setGain(i, Math.round(it * 2) / 2.0) }, valueRange = -12f..12f, modifier = Modifier.weight(1f))
                        Text("%+.1f dB".format(Equalizer.gains[i]), fontSize = 12.sp, modifier = Modifier.width(64.dp))
                    }
                }
            } else {
                Text(if (Equalizer.filters.isEmpty()) "No profile yet." else "${Equalizer.profileName.ifBlank { "Profile" }}: ${Equalizer.filters.size} filters, preamp ${Equalizer.preamp} dB", fontSize = 13.sp)
                Row {
                    TextButton(onClick = { importing = true }) { Text("Paste a Profile…") }
                    TextButton(onClick = {
                        val d = FileDialog(null as Frame?, "Open an EQ profile", FileDialog.LOAD).apply { isVisible = true }
                        val name = d.file
                        if (name != null) {
                            val n = Equalizer.importParametric(runCatching { File(d.directory, name).readText() }.getOrDefault(""), name.substringBeforeLast('.'))
                            App.showSnack(if (n > 0) "Loaded $n filters" else "No filters found in that file")
                        }
                    }) { Text("Open a File…") }
                }
            }
        }
    }
    if (importing) {
        var text by remember { mutableStateOf("") }
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { importing = false },
            title = { Text("Headphone EQ Profile") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name (your headphones)") }, singleLine = true)
                    OutlinedTextField(text, { text = it }, label = { Text("Paste the profile text") }, modifier = Modifier.height(220.dp).width(460.dp))
                }
            },
            confirmButton = { TextButton(onClick = { val n = Equalizer.importParametric(text, name); App.showSnack(if (n > 0) "Loaded $n filters" else "No filters found"); importing = false }) { Text("Use") } },
            dismissButton = { TextButton(onClick = { importing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LastFmSettings() {
    Card("Last.fm", footer = "Your whole Last.fm history can be brought into Stats, next to your plays in Linked Player.") {
        when {
            !LastFm.isConfigured -> Text("This build has no Last.fm key, so scrobbling is off.", color = Secondary)
            LastFm.signedIn -> {
                Text("Signed in as ${LastFm.user}", fontWeight = FontWeight.SemiBold)
                Text(if (LastFm.pendingCount > 0) "${LastFm.pendingCount} scrobbles waiting to be sent" else "All scrobbles sent", fontSize = 13.sp, color = Secondary)
                SwitchRow("Love favorites on Last.fm", "Favoriting a song also marks it as loved on your profile.", LastFm.loveFavorites) { LastFm.changeLoveFavorites(it) }
                TextButton(onClick = { LastFm.signOut() }) { Text("Sign Out") }
            }
            else -> {
                Text("Scrobble what you play, love your favorites, and see all your listening in Stats.", fontSize = 13.sp, color = Secondary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { LastFm.signIn() }, enabled = !LastFm.busy) { Text("Sign in with Last.fm") }
                    if (LastFm.busy) { Spacer(Modifier.width(12.dp)); CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                }
                LastFm.status?.let { Text(it, fontSize = 13.sp, color = Secondary) }
            }
        }
    }
}

/** "Looking for music… 3,500 files" or "Reading 1,200 of 20,000 songs". */
fun scanText(): String = when {
    App.scanTotal == 0 -> "Looking for music…"
    App.scanDone == 0 -> "Looking for music… %,d files".format(App.scanTotal)
    else -> "Reading %,d of %,d songs (%d%%)".format(App.scanDone, App.scanTotal, App.scanDone * 100 / maxOf(1, App.scanTotal))
}



/** Settings → Debug log: copy the last week's errors and warnings to paste to Claude. */
@Composable
private fun DebugLogCard() {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var note by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    Card("Debug Log", footer = note ?: "Errors and warnings from the last week (playback, server, sync, Last.fm), for when something goes wrong. Passwords, tokens and server addresses are left out.") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = {
                val text = DebugLog.text()
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                note = "Copied ${text.lines().size} lines. Paste them to Claude."
            }) { Text("Copy debug log") }
            TextButton(onClick = { confirmClear = true }) { Text("Clear") }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear the debug log?") },
        text = { Text("Starts it again from now, on this PC.") },
        confirmButton = { TextButton(onClick = { confirmClear = false; DebugLog.clear(); note = "Cleared." }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
    )
}
