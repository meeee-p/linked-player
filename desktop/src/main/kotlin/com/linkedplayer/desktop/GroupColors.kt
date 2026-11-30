package com.linkedplayer.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Link bar colors from album art (like the phones): each group's first cover, made bright enough
 * to show as a thin bar, or gray when the cover is black and white. Worked out once per group.
 */
object GroupArtColors {
    const val GRAY = 0xFF8E8E93.toInt()
    private val colors = mutableStateMapOf<String, Int>()
    private val pending = HashSet<String>()

    var enabled by mutableStateOf(Prefs.bool("artColors", true))
        private set

    fun changeEnabled(on: Boolean) { enabled = on; Prefs.set("artColors", on) }

    fun colorFor(g: LinkGroup): Int? {
        if (!enabled) return null
        val song = App.songs(g.songIds).firstOrNull() ?: return null
        val key = g.id + ":" + song.id
        colors[key]?.let { return it }
        if (pending.add(key)) appScope.launch {
            val img = ArtLoader.load(song, 100) ?: return@launch
            colors[key] = average(img)
        }
        return null
    }

    /** A bar color: the hue kept, made vivid; gray when there's almost no color. */
    fun tune(r: Int, g: Int, b: Int): Int {
        val hsb = java.awt.Color.RGBtoHSB(r, g, b, null)
        if (hsb[1] < 0.12f) return GRAY
        return java.awt.Color.HSBtoRGB(hsb[0], maxOf(hsb[1], 0.5f), maxOf(hsb[2], 0.7f)) or 0xFF000000.toInt()
    }

    private fun average(img: ImageBitmap): Int {
        val px = img.toPixelMap()
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        val step = maxOf(1, px.width / 24)
        for (y in 0 until px.height step step) for (x in 0 until px.width step step) {
            val c = px[x, y]; r += (c.red * 255).toInt(); g += (c.green * 255).toInt(); b += (c.blue * 255).toInt(); n++
        }
        if (n == 0) return GRAY
        return tune((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    /** Colors found in a group's covers, for the color picker (a 6×6 grid of each cover, near-duplicates dropped). */
    suspend fun suggestions(songs: List<Song>): List<Int> {
        val out = ArrayList<Int>()
        for (s in songs.distinctBy { it.albumId }.take(6)) {
            val px = ArtLoader.load(s, 100)?.toPixelMap() ?: continue
            val cw = maxOf(1, px.width / 6); val ch = maxOf(1, px.height / 6)
            for (gy in 0 until 6) for (gx in 0 until 6) {
                var r = 0L; var g = 0L; var b = 0L; var n = 0
                for (y in gy * ch until minOf(px.height, (gy + 1) * ch)) for (x in gx * cw until minOf(px.width, (gx + 1) * cw)) {
                    val c = px[x, y]; r += (c.red * 255).toInt(); g += (c.green * 255).toInt(); b += (c.blue * 255).toInt(); n++
                }
                if (n == 0) continue
                val c = tune((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
                if (out.none { close(it, c) }) out += c
            }
        }
        return out.take(10)
    }

    private fun close(a: Int, b: Int): Boolean {
        val dr = ((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)
        val dg = ((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)
        val db = (a and 0xFF) - (b and 0xFF)
        return dr * dr + dg * dg + db * db < 30 * 30
    }
}

private val PresetColors = listOf(
    0xFFFF453A, 0xFFFF9F0A, 0xFFFFD60A, 0xFF30D158, 0xFF63E6E2, 0xFF30B0C7,
    0xFF0A84FF, 0xFF5E5CE6, 0xFFAF52DE, 0xFFFF375F, 0xFFAC8E68, 0xFF8E8E93,
).map { it.toInt() }

/**
 * A linked group's color: automatic (album art), colors from the group's covers, presets, any
 * color on the wheel (with brightness), or a typed or pasted hex code.
 */
@Composable
fun GroupColorDialog(g: LinkGroup, playlistId: String?, onDone: () -> Unit) {
    val start = g.color ?: PresetColors[1]
    val hsb0 = remember { java.awt.Color.RGBtoHSB((start shr 16) and 0xFF, (start shr 8) and 0xFF, start and 0xFF, null) }
    var hue by remember { mutableStateOf(hsb0[0] * 360f) }
    var sat by remember { mutableStateOf(hsb0[1]) }
    var bright by remember { mutableStateOf(hsb0[2].coerceAtLeast(0.2f)) }
    var hex by remember { mutableStateOf(HexColor.format(start)) }
    var chosen by remember { mutableStateOf(g.color) }
    var fromArt by remember { mutableStateOf<List<Int>>(emptyList()) }
    LaunchedEffect(g.id) { fromArt = GroupArtColors.suggestions(App.songs(g.songIds)) }

    fun hsbColor() = java.awt.Color.HSBtoRGB(hue / 360f, sat, bright) or 0xFF000000.toInt()
    fun pick(argb: Int) {
        val h = java.awt.Color.RGBtoHSB((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF, null)
        hue = h[0] * 360f; sat = h[1]; bright = h[2]
        hex = HexColor.format(argb)
        chosen = argb
    }
    fun fromWheel() { val c = hsbColor(); hex = HexColor.format(c); chosen = c }

    Dialog(onDismissRequest = onDone) {
        Surface(shape = RoundedCornerShape(14.dp), tonalElevation = 6.dp, modifier = Modifier.width(440.dp)) {
            Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState())) {
                Text("Group color", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(8.dp))
                        .clickable { App.setGroupColor(g.id, null, playlistId); onDone() }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("Automatic (from album art)", modifier = Modifier.weight(1f))
                    if (g.color == null && chosen == null) Icon(Icons.Filled.Check, "Selected", tint = MaterialTheme.colorScheme.primary)
                }
                if (fromArt.isNotEmpty()) {
                    Label("From the album cover")
                    Swatches(fromArt, chosen) { pick(it) }
                }
                Label("Colors")
                Swatches(PresetColors, chosen) { pick(it) }
                Label("Any color")
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ColorWheel(hue, sat, bright, Modifier.size(200.dp)) { h, s -> hue = h; sat = s; fromWheel() }
                }
                Text("Brightness", fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(top = 8.dp))
                Slider(bright, { bright = it; fromWheel() }, valueRange = 0.2f..1f)
                val clipboard = LocalClipboardManager.current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).clip(CircleShape).background(chosen?.let { Color(it) } ?: Color.Transparent).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    OutlinedTextField(
                        hex,
                        { t -> hex = t.take(9); HexColor.parse(t)?.let { v ->
                            val h = java.awt.Color.RGBtoHSB((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF, null)
                            hue = h[0] * 360f; sat = h[1]; bright = h[2]; chosen = v
                        } },
                        label = { Text("Hex code") }, singleLine = true, isError = HexColor.parse(hex) == null,
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                        trailingIcon = {
                            IconButton(onClick = { clipboard.getText()?.text?.let { HexColor.parse(it) }?.let { pick(it) } }) { Icon(Icons.Filled.ContentPaste, "Paste") }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDone) { Text("Cancel") }
                    Button(onClick = { chosen?.let { if (it != g.color) App.setGroupColor(g.id, it, playlistId) }; onDone() }) { Text("Done") }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))

@Composable
private fun Swatches(colors: List<Int>, chosen: Int?, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        colors.take(12).forEach { c ->
            Box(Modifier.size(28.dp).clip(CircleShape).background(Color(c)).clickable { onPick(c) }, contentAlignment = Alignment.Center) {
                if (chosen == c) Icon(Icons.Filled.Check, "Selected", tint = Color.White, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** Hue around the circle, saturation from the middle out; click or drag to pick. */
@Composable
private fun ColorWheel(hue: Float, sat: Float, value: Float, modifier: Modifier, onChange: (Float, Float) -> Unit) {
    val hues = remember { listOf(0f, 60f, 120f, 180f, 240f, 300f, 360f).map { Color.hsv(it, 1f, 1f) } }
    val latest by rememberUpdatedState(onChange)
    Canvas(
        modifier.pointerInput(Unit) {
            fun at(p: Offset) {
                val cx = size.width / 2f; val cy = size.height / 2f
                var deg = Math.toDegrees(atan2((p.y - cy).toDouble(), (p.x - cx).toDouble())).toFloat()
                if (deg < 0) deg += 360f
                latest(deg, (hypot(p.x - cx, p.y - cy) / (size.width / 2f)).coerceIn(0f, 1f))
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                at(down.position); down.consume()
                drag(down.id) { at(it.position); it.consume() }
            }
        }
    ) {
        val r = size.minDimension / 2f
        drawCircle(Brush.sweepGradient(hues, center), r)
        drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), center, r), r)
        drawCircle(Color.Black.copy(alpha = 1f - value), r)
        val a = Math.toRadians(hue.toDouble())
        val thumb = Offset(center.x + (cos(a) * sat * r).toFloat(), center.y + (sin(a) * sat * r).toFloat())
        drawCircle(Color.hsv(hue.coerceIn(0f, 359.9f), sat.coerceIn(0f, 1f), value.coerceIn(0f, 1f)), 10.dp.toPx(), thumb)
        drawCircle(Color.White, 10.dp.toPx(), thumb, style = Stroke(3.dp.toPx()))
    }
}
