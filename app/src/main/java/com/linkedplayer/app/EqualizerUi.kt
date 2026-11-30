package com.linkedplayer.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.clickable
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt

private fun freqLabel(f: Int): String = when {
    f < 1000 -> "$f"
    f % 1000 == 0 -> "${f / 1000}k"
    else -> "%.1fk".format(f / 1000.0)
}

/** Full-screen equalizer: on/off, 10 or 15 bands, presets, a curve preview and one slider per band. */
@Composable
internal fun EqualizerDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { EqSettings.load(ctx) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().height(52.dp).padding(start = 20.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Equalizer", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    RedTextButton("Done", onClick = onDismiss)
                }
                if (!EqSettings.supported) {
                    Text(
                        "The equalizer needs Android 9 or newer.",
                        color = Secondary, modifier = Modifier.padding(20.dp)
                    )
                    return@Column
                }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    // On / off
                    Surface(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Equalizer", fontSize = 17.sp, modifier = Modifier.weight(1f))
                            Switch(
                                checked = EqSettings.enabled,
                                onCheckedChange = { EqSettings.changeEnabled(ctx, it) },
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = Color(0xFF34C759), checkedThumbColor = Color.White,
                                    checkedBorderColor = Color.Transparent,
                                )
                            )
                        }
                    }
                    // One setup per output: headphones, a DAC and the speaker each keep their own.
                    Surface(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 10.dp),
                        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Remember for each headphones", fontSize = 17.sp)
                                Text(
                                    if (EqSettings.perDevice) "Now: ${EqSettings.deviceName}. Changes here are kept for it."
                                    else "Each pair of headphones, DAC or speaker keeps its own equalizer and switches when it connects.",
                                    fontSize = 13.sp, color = Secondary
                                )
                            }
                            Switch(
                                checked = EqSettings.perDevice,
                                onCheckedChange = { EqSettings.changePerDevice(ctx, it) },
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = Color(0xFF34C759), checkedThumbColor = Color.White,
                                    checkedBorderColor = Color.Transparent,
                                )
                            )
                        }
                    }
                    EqSettings.problem?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(20.dp, 6.dp))
                    }

                    HeadphoneEqSection()

                    val profile = EqSettings.activeProfile
                    if (profile == null) {
                    // Band count
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(10, 15).forEach { n ->
                            Segment("$n bands", selected = EqSettings.bandCount == n, modifier = Modifier.weight(1f)) {
                                EqSettings.changeBandCount(ctx, n)
                            }
                        }
                    }

                    // Presets
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(EqSettings.PRESETS.map { it.first } + listOfNotNull("Custom".takeIf { EqSettings.preset == "Custom" })) { name ->
                            Segment(name, selected = EqSettings.preset == name) {
                                if (name != "Custom") EqSettings.applyPreset(ctx, name)
                            }
                        }
                    }

                    }

                    // Curve preview (log frequency scale, 20 Hz – 20 kHz)
                    EqCurve()

                    if (profile != null) {
                        Text(
                            "Preamp %.1f dB · %d filters".format(EqSettings.effectiveBands().third, profile.filters.size),
                            fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp)
                        )
                        profile.filters.forEach { f ->
                            Text(
                                f.label, fontSize = 14.sp,
                                color = if (f.enabled) MaterialTheme.colorScheme.onSurface else Secondary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 3.dp)
                            )
                        }
                    }

                    if (profile == null) {

                    // One slider per band
                    EqSettings.frequencies.forEachIndexed { i, f ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                freqLabel(f) + if (f < 1000) " Hz" else "Hz",
                                fontSize = 13.sp, color = Secondary, modifier = Modifier.width(64.dp)
                            )
                            Slider(
                                value = EqSettings.gains[i],
                                onValueChange = { EqSettings.changeGain(ctx, i, (it * 2).roundToInt() / 2f) },
                                valueRange = -EqSettings.MAX_DB..EqSettings.MAX_DB,
                                enabled = EqSettings.enabled,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "%+.1f dB".format(EqSettings.gains[i]),
                                fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(64.dp)
                            )
                        }
                    }

                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.Center) {
                        RedTextButton("Reset to flat") { EqSettings.applyPreset(ctx, "Flat") }
                    }
                    }
                    Text(
                        "Boosts are balanced automatically so loud parts don't distort.",
                        fontSize = 13.sp, color = Secondary, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp)
                    )
                }
            }
        }
    }
}

/** The EQ curve, drawn on a log frequency scale with gridlines every decade. */
@Composable
private fun EqCurve() {
    val (freqs, gains, _) = EqSettings.effectiveBands()
    val curveColor = if (EqSettings.enabled) MaterialTheme.colorScheme.primary else Secondary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val range = maxOf(EqSettings.MAX_DB, (gains.maxOfOrNull { kotlin.math.abs(it) } ?: 0f) + 1f)
    Canvas(Modifier.fillMaxWidth().height(130.dp).padding(horizontal = 24.dp, vertical = 16.dp)) {
        val mid = size.height / 2
        fun x(f: Double) = (size.width * (kotlin.math.log10(f / 20.0) / 3.0)).toFloat()
        listOf(100.0, 1000.0, 10000.0).forEach { f ->
            drawLine(gridColor, Offset(x(f), 0f), Offset(x(f), size.height), strokeWidth = 1.5f)
        }
        drawLine(gridColor, Offset(0f, mid), Offset(size.width, mid), strokeWidth = 2f)
        val path = Path()
        gains.forEachIndexed { i, g ->
            val px = x(freqs[i].coerceIn(20.0, 20000.0))
            val py = mid - (g / range) * mid
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, curveColor, style = Stroke(width = 6f, cap = StrokeCap.Round))
    }
}

/** Pick the graphic EQ or an imported headphone EQ; import from PEQdB, a file, or pasted text. */
@Composable
private fun HeadphoneEqSection() {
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
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant
    ) {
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste an EQ preset") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            RedTextButton("Import", enabled = text.isNotBlank()) {
                try {
                    EqSettings.addProfile(ctx, PeqImport.parse(text, name.trim().ifBlank { "Imported EQ" }))
                    onDismiss()
                } catch (e: PeqImportException) {
                    error = e.message
                } catch (e: Exception) {
                    error = "That doesn't look like an EQ preset."
                }
            }
        },
        dismissButton = { RedTextButton("Cancel", onClick = onDismiss) }
    )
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
        (entries ?: emptyList()).filter { e ->
            val hay = LibrarySearch.norm("${e.model} ${e.reviewer} ${e.variant}")
            words.all { hay.contains(it) }
        }.take(200)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().height(52.dp).padding(start = 20.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("PEQdB", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    RedTextButton("Cancel", onClick = onDismiss)
                }
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Search headphones and IEMs") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                )
                if (busy || (entries == null && error == null)) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(20.dp)) }
                entries?.let { all ->
                    Text(
                        "${all.size} presets · tap one to use it",
                        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    )
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { "${it.model}|${it.reviewer}|${it.variant}" }) { e ->
                        Column(
                            Modifier.fillMaxWidth().clickable(enabled = !busy) {
                                busy = true
                                error = null
                                scope.launch {
                                    try {
                                        val profile = withContext(Dispatchers.IO) { PeqdbClient.preset(e) }
                                        EqSettings.addProfile(ctx, profile)
                                        onDismiss()
                                    } catch (ex: Exception) {
                                        error = "Couldn't download that preset. Try again."
                                    }
                                    busy = false
                                }
                            }.padding(horizontal = 20.dp, vertical = 10.dp)
                        ) {
                            Text(e.model, fontSize = 16.sp)
                            Text(e.subtitle, fontSize = 13.sp, color = Secondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Segment(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
            .bouncyClickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface
        )
    }
}
