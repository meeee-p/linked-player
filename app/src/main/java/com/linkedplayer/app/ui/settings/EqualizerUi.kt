package com.linkedplayer.app.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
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
import com.linkedplayer.app.player.EqSettings
import com.linkedplayer.app.player.PeqProfile
import com.linkedplayer.app.ui.parts.FullDialog
import com.linkedplayer.app.ui.parts.FullDialogTitle
import com.linkedplayer.app.ui.parts.GreenSwitch
import com.linkedplayer.app.ui.parts.RedTextButton
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.bouncyClickable
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

private fun hertz(f: Int): String = when {
    f < 1000 -> "$f Hz"
    f % 1000 == 0 -> "${f / 1000}kHz"
    else -> "%.1fkHz".format(f / 1000.0)
}

/** Full-screen equalizer: on/off, 10 or 15 bands, presets, a curve preview and one slider per band. */
@Composable
internal fun EqualizerDialog(onDismiss: () -> Unit) = FullDialog(onDismiss) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { EqSettings.load(ctx) }
    FullDialogTitle("Equalizer", "Done", onDismiss)
    if (!EqSettings.supported) {
        Text("The equalizer needs Android 9 or newer.", color = Secondary, modifier = Modifier.padding(20.dp))
        return@FullDialog
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        EqSwitch("Equalizer", null, EqSettings.enabled) { EqSettings.changeEnabled(ctx, it) }
        Spacer(Modifier.height(10.dp))
        // One setup per output: headphones, a DAC and the speaker each keep their own.
        EqSwitch(
            "Remember for each headphones",
            if (EqSettings.perDevice) "Now: ${EqSettings.deviceName}. Changes here are kept for it."
            else "Each pair of headphones, DAC or speaker keeps its own equalizer and switches when it connects.",
            EqSettings.perDevice,
        ) { EqSettings.changePerDevice(ctx, it) }
        EqSettings.problem?.let {
            Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(20.dp, 6.dp))
        }

        HeadphoneEqSection()

        val profile = EqSettings.activeProfile
        if (profile != null) {
            EqCurve()
            Filters(profile)
        } else {
            BandsAndPresets()
            EqCurve()
            EqSettings.frequencies.forEachIndexed { i, f -> BandSlider(i, f) }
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

@Composable
internal fun EqCard(content: @Composable () -> Unit) = Surface(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant, content = content
)

@Composable
private fun EqSwitch(title: String, detail: String?, on: Boolean, onChange: (Boolean) -> Unit) = EqCard {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp)
            if (detail != null) Text(detail, fontSize = 13.sp, color = Secondary)
        }
        GreenSwitch(on, onChange)
    }
}

/** The graphic equalizer: how many bands, and its presets. */
@Composable
private fun BandsAndPresets() {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(10, 15).forEach { n ->
            Segment("$n bands", selected = EqSettings.bandCount == n, modifier = Modifier.weight(1f)) { EqSettings.changeBandCount(ctx, n) }
        }
    }
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(EqSettings.PRESETS.map { it.first } + listOfNotNull("Custom".takeIf { EqSettings.preset == "Custom" })) { name ->
            Segment(name, selected = EqSettings.preset == name) { if (name != "Custom") EqSettings.applyPreset(ctx, name) }
        }
    }
}

@Composable
private fun BandSlider(band: Int, frequency: Int) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(hertz(frequency), fontSize = 13.sp, color = Secondary, modifier = Modifier.width(64.dp))
        Slider(
            value = EqSettings.gains[band],
            onValueChange = { EqSettings.changeGain(ctx, band, (it * 2).roundToInt() / 2f) },
            valueRange = -EqSettings.MAX_DB..EqSettings.MAX_DB,
            enabled = EqSettings.enabled,
            modifier = Modifier.weight(1f)
        )
        Text("%+.1f dB".format(EqSettings.gains[band]), fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(64.dp))
    }
}

/** What an imported headphone equalizer does, line by line. */
@Composable
private fun Filters(profile: PeqProfile) {
    Text(
        "Preamp %.1f dB · %d filters".format(EqSettings.effectiveBands().third, profile.filters.size),
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp)
    )
    profile.filters.forEach { f ->
        Text(
            f.label, fontSize = 14.sp, color = if (f.enabled) MaterialTheme.colorScheme.onSurface else Secondary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 3.dp)
        )
    }
}

/** The EQ curve, drawn on a log frequency scale with gridlines every decade. */
@Composable
private fun EqCurve() {
    val (freqs, gains, _) = EqSettings.effectiveBands()
    val curveColor = if (EqSettings.enabled) MaterialTheme.colorScheme.primary else Secondary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val range = maxOf(EqSettings.MAX_DB, (gains.maxOfOrNull { abs(it) } ?: 0f) + 1f)
    Canvas(Modifier.fillMaxWidth().height(130.dp).padding(horizontal = 24.dp, vertical = 16.dp)) {
        val mid = size.height / 2
        fun x(f: Double) = (size.width * (log10(f / 20.0) / 3.0)).toFloat()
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

@Composable
internal fun Segment(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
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
