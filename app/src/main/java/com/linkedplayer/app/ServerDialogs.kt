package com.linkedplayer.app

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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.shared.ScrobbleChoices
import com.linkedplayer.shared.songCount
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.linkedplayer.shared.SyncData
import com.linkedplayer.shared.SyncHistory
import androidx.compose.ui.text.style.TextOverflow

/** Pick a preset or write a template for download file names, with a live preview. */
@Composable
internal fun FileNameDialog(current: String, sample: Song, onDismiss: () -> Unit, onSave: (String) -> Unit) {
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

/**
 * Server tab → Sync → Earlier versions: the daily copies of the sync data (a week), and putting a
 * playlist's or the favorites' songs from one of those days back.
 */
@Composable
internal fun SyncHistoryDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var days by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var day by remember { mutableStateOf<Pair<String, String>?>(null) }
    var then by remember { mutableStateOf<SyncData?>(null) }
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
                        val favMissing = SyncHistory.missingFavorites(now, t)
                        SyncHistoryRow("Favorite Songs", "${songCount(t.favorites.size)} then" + if (favMissing > 0) " · $favMissing not favorites now" else " · all still there",
                            enabled = favMissing > 0) { restore(null, "favorite songs") }
                        SyncHistory.compare(now, t).forEach { p ->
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
            Text(name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, fontSize = 13.sp, color = Secondary)
        }
        TextButton(onClick = onRestore, enabled = enabled) { Text("Restore") }
    }
}
