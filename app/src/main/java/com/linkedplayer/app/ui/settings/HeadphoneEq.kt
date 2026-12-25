package com.linkedplayer.app.ui.settings

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.library.LibrarySearch
import com.linkedplayer.app.player.EqSettings
import com.linkedplayer.app.player.PeqImport
import com.linkedplayer.app.player.PeqImportException
import com.linkedplayer.app.player.PeqdbClient
import com.linkedplayer.app.ui.parts.FormDialog
import com.linkedplayer.app.ui.parts.FullDialog
import com.linkedplayer.app.ui.parts.FullDialogTitle
import com.linkedplayer.app.ui.parts.Secondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pick the graphic EQ or an imported headphone EQ; import from PEQdB, a file, or pasted text. */
@Composable
internal fun HeadphoneEqSection() {
    val ctx = LocalContext.current
    var showSearch by remember { mutableStateOf(false) }
    var showPaste by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }?.substringBeforeLast('.') ?: "Imported EQ"
            EqSettings.addProfile(ctx, PeqImport.parse(text, name))
            error = null
        } catch (e: PeqImportException) {
            error = e.message
        } catch (e: Exception) {
            error = "Couldn't read that file."
        }
    }

    Text(
        "Headphone EQ", fontSize = 13.sp, color = Secondary,
        modifier = Modifier.padding(start = 32.dp, top = 20.dp, bottom = 6.dp)
    )
    EqCard {
        Column {
            ModeRow("Graphic EQ", "Your own 10 or 15-band settings", EqSettings.activeProfileId == null, onDelete = null) {
                EqSettings.selectProfile(ctx, null)
            }
            EqSettings.profiles.forEach { p ->
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 16.dp))
                ModeRow(p.name, "${p.source} · ${p.filters.size} filters", EqSettings.activeProfileId == p.id,
                    onDelete = { EqSettings.deleteProfile(ctx, p.id) }) {
                    EqSettings.selectProfile(ctx, p.id)
                }
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Segment("Search PEQdB", selected = false, modifier = Modifier.weight(1.3f)) { showSearch = true }
        Segment("File", selected = false, modifier = Modifier.weight(0.8f)) { filePicker.launch(arrayOf("text/*", "application/json", "application/octet-stream")) }
        Segment("Paste", selected = false, modifier = Modifier.weight(0.8f)) { showPaste = true }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp)) }
    Text(
        "Imports parametric presets from PEQdB, AutoEq or Equalizer APO.",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp)
    )

    if (showSearch) PeqdbSearchDialog { showSearch = false }
    if (showPaste) PasteDialog { showPaste = false }
}

@Composable
private fun ModeRow(title: String, subtitle: String, selected: Boolean, onDelete: (() -> Unit)?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Filled.Check, contentDescription = "In use", tint = MaterialTheme.colorScheme.primary)
        if (onDelete != null) {
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete $title", tint = Secondary)
            }
        } else {
            Spacer(Modifier.width(12.dp))
        }
    }
}

@Composable
private fun PasteDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    FormDialog("Paste an EQ preset", "Import", onDismiss, {
        try {
            EqSettings.addProfile(ctx, PeqImport.parse(text, name.trim().ifBlank { "Imported EQ" }))
            onDismiss()
        } catch (e: PeqImportException) {
            error = e.message
        } catch (e: Exception) {
            error = "That doesn't look like an EQ preset."
        }
    }, enabled = text.isNotBlank()) {
        Text(
            "Copy a parametric preset from PEQdB (or AutoEq / Equalizer APO) and paste it here. It looks like \"Preamp: -6 dB\" followed by \"Filter 1: ON PK Fc 105 Hz Gain 3 dB Q 0.7\" lines.",
            fontSize = 13.sp, color = Secondary
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = name, onValueChange = { name = it }, singleLine = true,
            label = { Text("Name") }, placeholder = { Text("My headphones") },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = text, onValueChange = { text = it; error = null },
            label = { Text("Preset") }, minLines = 6, maxLines = 12,
            isError = error != null,
            supportingText = if (error != null) { { Text(error.orEmpty()) } } else null,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Search PEQdB's headphone list and download a preset. */
@Composable
private fun PeqdbSearchDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<PeqdbClient.Entry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        try {
            entries = withContext(Dispatchers.IO) { PeqdbClient.entries() }
        } catch (e: Exception) {
            error = "Couldn't reach PEQdB. Check your connection."
        }
    }
    val shown = remember(entries, query) {
        val words = LibrarySearch.norm(query).split(Regex("\\s+")).filter { it.isNotBlank() }
        entries.orEmpty().filter { e ->
            val hay = LibrarySearch.norm("${e.model} ${e.reviewer} ${e.variant}")
            words.all { hay.contains(it) }
        }.take(200)
    }

    fun use(entry: PeqdbClient.Entry) {
        busy = true
        error = null
        scope.launch {
            try {
                EqSettings.addProfile(ctx, withContext(Dispatchers.IO) { PeqdbClient.preset(entry) })
                onDismiss()
            } catch (e: Exception) {
                error = "Couldn't download that preset. Try again."
            }
            busy = false
        }
    }

    FullDialog(onDismiss) {
        FullDialogTitle("PEQdB", "Cancel", onDismiss)
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Search headphones and IEMs") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        )
        if (busy || (entries == null && error == null)) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(20.dp)) }
        entries?.let { all ->
            Text("${all.size} presets · tap one to use it", fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { "${it.model}|${it.reviewer}|${it.variant}" }) { e ->
                Column(Modifier.fillMaxWidth().clickable(enabled = !busy) { use(e) }.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text(e.model, fontSize = 16.sp)
                    Text(e.subtitle, fontSize = 13.sp, color = Secondary)
                }
            }
        }
    }
}
