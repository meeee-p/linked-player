package com.linkedplayer.app.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.rememberTick
import com.linkedplayer.shared.StatsEngine
import com.linkedplayer.shared.playCount
import java.text.DateFormat
import java.util.Calendar

/** Plays per bar. Drag across to pick one (it lights up, with a tick); tap to pick it too. */
@Composable
internal fun PlaysChart(buckets: List<StatsEngine.Bucket>, selected: Int?, onSelect: (Int?) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val tick = rememberTick()
    val max = maxOf(1, buckets.maxOfOrNull { it.plays } ?: 1)
    val n = maxOf(1, buckets.size)
    val current by rememberUpdatedState(selected)
    /** Picks the bar at [across] of the width (0 to 1), with a tick when it's another one. */
    fun pick(across: Float) {
        val i = (across * n).toInt().coerceIn(0, n - 1)
        if (i == current) return
        tick()
        onSelect(i)
    }
    Column {
        Box(Modifier.fillMaxWidth().height(24.dp)) {
            selected?.let { buckets.getOrNull(it) }?.let { b ->
                Text("${b.plays} plays", fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.CenterStart))
            }
        }
        Canvas(
            Modifier.fillMaxWidth().height(170.dp)
                .pointerInput(buckets) { detectTapGestures { pick(it.x / size.width) } }
                .pointerInput(buckets) { detectDragGestures(onDragStart = { pick(it.x / size.width) }) { change, _ -> pick(change.position.x / size.width) } }
        ) {
            val slot = size.width / n
            val gap = if (slot > 6f) slot * 0.18f else 0.5f
            buckets.forEachIndexed { i, b ->
                val h = size.height * b.plays / max
                val on = selected == null || selected == i
                drawRoundRect(
                    color = if (on) accent else accent.copy(alpha = 0.3f),
                    topLeft = Offset(i * slot + gap / 2, size.height - h),
                    size = Size(maxOf(1f, slot - gap), h),
                    cornerRadius = CornerRadius(minOf(4f, slot / 4))
                )
            }
            drawLine(Color.Gray.copy(alpha = 0.3f), Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f)
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp)) {
            Text("max ${playCount(max)}", fontSize = 11.sp, color = Secondary)
        }
    }
}

/** Weekday × hour squares, stronger for more plays. Tap one for its count. */
@Composable
internal fun HeatMap(heat: Array<IntArray>, selected: Pair<Int, Int>?, onSelect: (Pair<Int, Int>) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val days = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val most = maxOf(1, heat.maxOf { row -> row.maxOrNull() ?: 0 })
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (d in 0 until 7) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(days[d], fontSize = 10.sp, color = Secondary, modifier = Modifier.width(28.dp))
                for (h in 0 until 24) {
                    val v = heat[d][h]
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(2.dp))
                            .background(if (v == 0) Secondary.copy(alpha = 0.12f) else accent.copy(alpha = 0.18f + 0.82f * v / most))
                            .then(if (selected == d to h) Modifier.border(1.5.dp, MaterialTheme.colorScheme.onBackground, RoundedCornerShape(2.dp)) else Modifier)
                            .clickable { onSelect(d to h) }
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 30.dp)) {
            listOf(0, 6, 12, 18).forEach { h ->
                Text(hourText(h), fontSize = 10.sp, color = Secondary, modifier = Modifier.weight(1f))
            }
        }
        Text(
            selected?.let { (d, h) -> "${days[d]}s, ${hourText(h)}–${hourText((h + 1) % 24)}: ${playCount(heat[d][h])}" } ?: " ",
            fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp)
        )
    }
}

private fun hourText(h: Int): String {
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, h); c.set(Calendar.MINUTE, 0)
    return DateFormat.getTimeInstance(DateFormat.SHORT).format(c.time).replace(":00", "")
}

/** How many plays were in Linked Player vs elsewhere, as a ring. */
@Composable
internal fun LinkedShare(app: Int, total: Int) {
    val accent = MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(64.dp)) {
            val stroke = Stroke(width = size.minDimension * 0.18f)
            val inset = stroke.width / 2
            val arcSize = Size(size.width - stroke.width, size.height - stroke.width)
            val sweep = if (total == 0) 0f else 360f * app / total
            drawArc(Color.Gray.copy(alpha = 0.3f), -90f, 360f, false, Offset(inset, inset), arcSize, style = stroke)
            drawArc(accent, -90f, sweep, false, Offset(inset, inset), arcSize, style = stroke)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text("%,d in Linked Player".format(app), fontSize = 15.sp, color = accent)
            Text("%,d elsewhere".format(total - app), fontSize = 15.sp, color = Secondary)
        }
    }
}
