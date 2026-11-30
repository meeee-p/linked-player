package com.linkedplayer.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** "#RRGGBB" text to and from colors (pure, tested). */
object HexColor {
    /** Reads "#FF9500", "ff9500", "#f90" or "FFFF9500"; null when it isn't a color. */
    fun parse(text: String): Int? {
        var t = text.trim().removePrefix("#")
        if (t.length == 3) t = t.map { "$it$it" }.joinToString("")
        if (t.length == 8) t = t.substring(2) // drop alpha: bars are always solid
        if (t.length != 6 || t.any { it.lowercaseChar() !in "0123456789abcdef" }) return null
        return (0xFF000000 or t.toLong(16)).toInt()
    }

    fun format(argb: Int): String = "#%06X".format(argb and 0xFFFFFF)
}

/** Colors offered for linked groups. */
internal val PickerColors = listOf(
    0xFFFF453A, 0xFFFF9F0A, 0xFFFFD60A, 0xFF30D158, 0xFF63E6E2, 0xFF30B0C7,
    0xFF0A84FF, 0xFF5E5CE6, 0xFFAF52DE, 0xFFFF375F, 0xFFAC8E68, 0xFF8E8E93,
).map { it.toInt() }

/**
 * Pick a linked group's color: automatic (from the album art), one of the colors in the group's
 * covers, a preset, anything on the color wheel (with a brightness slider), or a pasted hex code.
 */
@Composable
internal fun GroupColorPickerDialog(current: Int?, songIds: List<Long>, onPick: (Int?) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val start = current ?: PickerColors[1]
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(start, it) } }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var sat by remember { mutableFloatStateOf(hsv[1]) }
    var bright by remember { mutableFloatStateOf(hsv[2].coerceAtLeast(0.2f)) }
    var hex by remember { mutableStateOf(HexColor.format(start)) }
    // Nothing chosen yet means "keep what it is" (automatic stays automatic until you pick).
    var chosen by remember { mutableStateOf(current) }
    val fromArt by produceState(emptyList<Int>(), songIds) {
        value = withContext(Dispatchers.IO) { runCatching { ArtColors.suggestionsFor(context, songIds) }.getOrDefault(emptyList()) }
    }

    fun pick(argb: Int) {
        val out = FloatArray(3)
        android.graphics.Color.colorToHSV(argb, out)
        hue = out[0]; sat = out[1]; bright = out[2]
        hex = HexColor.format(argb)
        chosen = argb
    }
    fun fromWheel() {
        val argb = android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, bright))
        hex = HexColor.format(argb)
        chosen = argb
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Group color") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // Automatic
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onPick(null) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("Automatic (from album art)", fontSize = 16.sp, modifier = Modifier.weight(1f))
                    if (current == null && chosen == null) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                }

                if (fromArt.isNotEmpty()) {
                    PickerLabel("From the album cover")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(fromArt) { argb -> Swatch(argb, chosen == argb) { pick(argb) } }
                    }
                }

                PickerLabel("Colors")
                PickerColors.chunked(6).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        row.forEach { argb -> Swatch(argb, chosen == argb) { pick(argb) } }
                    }
                }

                PickerLabel("Any color")
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ColorWheel(hue, sat, bright, Modifier.size(200.dp)) { h, s ->
                        hue = h; sat = s
                        fromWheel()
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Brightness", fontSize = 13.sp, color = Secondary)
                Slider(
                    value = bright, onValueChange = { bright = it; fromWheel() }, valueRange = 0.2f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, bright))),
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                    )
                )

                // Hex code: type or paste.
                val clipboard = LocalClipboardManager.current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(36.dp).clip(CircleShape)
                            .background(chosen?.let { Color(it) } ?: Color.Transparent)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    )
                    Spacer(Modifier.width(10.dp))
                    OutlinedTextField(
                        value = hex,
                        onValueChange = { text ->
                            hex = text.take(9)
                            HexColor.parse(text)?.let { argb ->
                                val out = FloatArray(3)
                                android.graphics.Color.colorToHSV(argb, out)
                                hue = out[0]; sat = out[1]; bright = out[2]
                                chosen = argb
                            }
                        },
                        label = { Text("Hex code") },
                        singleLine = true,
                        isError = HexColor.parse(hex) == null,
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii),
                        trailingIcon = {
                            IconButton(onClick = {
                                val pasted = clipboard.getText()?.text.orEmpty()
                                HexColor.parse(pasted)?.let { pick(it) }
                            }) { Icon(Icons.Filled.ContentPaste, contentDescription = "Paste") }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
        confirmButton = {
            RedTextButton("Done") { if (chosen != null && chosen != current) onPick(chosen) else onDismiss() }
        },
        dismissButton = { RedTextButton("Cancel", onClick = onDismiss) },
    )
}

@Composable
private fun PickerLabel(text: String) {
    Text(text, fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
}

@Composable
private fun Swatch(argb: Int, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(CircleShape).background(Color(argb)).bouncyClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (selected) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = Color.White)
    }
}

/** Hue around the circle, saturation from the middle out; drag or tap to pick. */
@Composable
private fun ColorWheel(hue: Float, sat: Float, value: Float, modifier: Modifier, onChange: (Float, Float) -> Unit) {
    val hues = remember { listOf(0f, 60f, 120f, 180f, 240f, 300f, 360f).map { Color.hsv(it, 1f, 1f) } }
    Canvas(
        modifier.pointerInput(Unit) {
            fun at(p: Offset) {
                val c = Offset(size.width / 2f, size.height / 2f)
                val r = size.width / 2f
                var deg = Math.toDegrees(atan2((p.y - c.y).toDouble(), (p.x - c.x).toDouble())).toFloat()
                if (deg < 0) deg += 360f
                onChange(deg, (hypot(p.x - c.x, p.y - c.y) / r).coerceIn(0f, 1f))
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                at(down.position)
                down.consume()
                drag(down.id) { change -> at(change.position); change.consume() }
            }
        }
    ) {
        val r = size.minDimension / 2f
        drawCircle(Brush.sweepGradient(hues, center), r)
        drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), center, r), r)
        drawCircle(Color.Black.copy(alpha = 1f - value), r)
        val angle = Math.toRadians(hue.toDouble())
        val thumb = Offset(center.x + (cos(angle) * sat * r).toFloat(), center.y + (sin(angle) * sat * r).toFloat())
        drawCircle(Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value))), 11.dp.toPx(), thumb)
        drawCircle(Color.White, 11.dp.toPx(), thumb, style = Stroke(3.dp.toPx()))
    }
}
