package com.linkedplayer.app.ui.parts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The rows, cards and pages that the Settings and Server tabs are made of.

/** A tab with a short list of pages ([home]), each opening one of [P]. [pageTitle] names them. */
@Composable
internal inline fun <reified P : Enum<P>> PagedTab(
    title: String,
    reselect: Int,
    noinline pageTitle: (P) -> String,
    noinline home: @Composable (open: (P) -> Unit) -> Unit,
    noinline content: @Composable (P) -> Unit,
) = PagedTab(title, reselect, { enumValueOf<P>(it) }, pageTitle, home, content)

@PublishedApi
@Composable
internal fun <P : Enum<P>> PagedTab(
    title: String,
    reselect: Int,
    pageOf: (String) -> P,
    pageTitle: (P) -> String,
    home: @Composable (open: (P) -> Unit) -> Unit,
    content: @Composable (P) -> Unit,
) {
    val top = rememberScrollState()
    val stack = rememberPageStack(reselect) { top.animateScrollTo(0) }
    Pages(stack) { routes ->
        val page = routes.lastOrNull()?.let(pageOf)
        if (page == null) Column(Modifier.fillMaxSize().padding(top = LocalBars.current.calculateTopPadding()).verticalScroll(top)) {
            LargeTitle(title)
            home { stack.open(it.name) }
            BarsSpacer()
        } else GlassPage(bar = { GlassBar(stack::back, title) }, under = false) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                LargeTitle(pageTitle(page))
                content(page)
                BarsSpacer()
            }
        }
    }
}

/** The end of a scrolling page: room to scroll it clear of the floating bars. */
@Composable
private fun BarsSpacer() = Spacer(Modifier.height(LocalBars.current.calculateBottomPadding() + 32.dp))

@Composable
internal fun SettingsHeader(text: String) =
    Text(text, fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 6.dp))

/** An explanation in small print, under a card. */
@Composable
internal fun SettingsNote(text: String) =
    Text(text, fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp))

/** A card of rows, with a thin line between them that starts [inset] from the left. Each row is one element. */
@Composable
internal fun SettingsCard(inset: Dp = 16.dp, rows: @Composable () -> Unit) {
    val line = MaterialTheme.colorScheme.outlineVariant
    var lines by remember { mutableStateOf(emptyList<Int>()) } // where they are, from the top
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface, // titles in full color, only details in gray
    ) {
        Layout(rows, Modifier.drawBehind {
            val thick = 0.5.dp.toPx()
            lines.forEach { y -> drawRect(line, Offset(inset.toPx(), y.toFloat()), Size(size.width - inset.toPx(), thick)) }
        }) { measurables, limits ->
            val placed = measurables.map { it.measure(limits.copy(minHeight = 0)) }.filter { it.height > 0 }
            val between = 0.5.dp.roundToPx().coerceAtLeast(1)
            val tops = placed.runningFold(0) { y, row -> y + row.height + between }
            lines = tops.drop(1).dropLast(1).map { it - between }
            layout(limits.maxWidth, (tops.last() - between).coerceAtLeast(0)) { placed.forEachIndexed { i, row -> row.place(0, tops[i]) } }
        }
    }
}

/** A row of a card: [content], pressed as a whole when there's an [onClick]. */
@Composable
internal fun SettingsRow(onClick: (() -> Unit)?, enabled: Boolean = true, vertical: Dp = 13.dp, content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = vertical),
    verticalAlignment = Alignment.CenterVertically, content = content,
)

/** A row that does something, in the accent color; [detail] says what. It spins while [busy]. */
@Composable
internal fun ActionRow(
    label: String, detail: String? = null, enabled: Boolean = true, busy: Boolean = false,
    color: Color = MaterialTheme.colorScheme.primary, detailColor: Color = Secondary, onClick: () -> Unit,
) = SettingsRow(onClick, enabled) {
    Column(Modifier.weight(1f)) {
        Text(label, fontSize = 17.sp, color = color)
        if (detail != null) Text(detail, fontSize = 13.sp, color = detailColor)
    }
    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
}

/** A row that opens something: what it is, what it's set to now ([value]), and an arrow. */
@Composable
internal fun OpensRow(label: String, value: String? = null, detail: String? = null, onClick: () -> Unit) = SettingsRow(onClick) {
    Column(Modifier.weight(1f)) {
        Text(label, fontSize = 17.sp)
        if (detail != null) Text(detail, fontSize = 13.sp, color = Secondary, maxLines = 2)
    }
    if (value != null) Text(value, fontSize = 17.sp, color = Secondary, maxLines = 1, modifier = Modifier.widthIn(max = 180.dp))
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
}

/** A row of a tab's first page, for a card with an [inset][SettingsCard] of [CATEGORY_INSET]. */
@Composable
internal fun CategoryRow(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) = SettingsRow(onClick, vertical = 12.dp) {
    Box(Modifier.size(30.dp).clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 17.sp)
        Text(subtitle, fontSize = 13.sp, color = Secondary, maxLines = 1)
    }
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
}

internal val CATEGORY_INSET = 58.dp

@Composable
internal fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) = SettingsRow({ onChange(!checked) }, vertical = 10.dp) {
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 17.sp)
        Text(detail, fontSize = 13.sp, color = Secondary)
    }
    Spacer(Modifier.width(8.dp))
    GreenSwitch(checked, onChange)
}

/** A switch in Apple's green. */
@Composable
internal fun GreenSwitch(checked: Boolean, onChange: (Boolean) -> Unit) = Switch(
    checked, onChange,
    colors = SwitchDefaults.colors(checkedTrackColor = Color(0xFF34C759), checkedThumbColor = Color.White, checkedBorderColor = Color.Transparent)
)

/** A card to choose one of a few [options] from, each with its name. */
@Composable
internal fun <T> ChoiceCard(options: List<Pair<T, String>>, current: T, onPick: (T) -> Unit) = SettingsCard { ChoiceRows(options, current, onPick) }

@Composable
internal fun <T> ChoiceRows(options: List<Pair<T, String>>, current: T, onPick: (T) -> Unit) = options.forEach { (option, label) ->
    SettingsRow({ onPick(option) }) {
        Text(label, fontSize = 17.sp, modifier = Modifier.weight(1f))
        if (option == current) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
    }
}

/** One choice out of a few, side by side. */
@Composable
internal fun <T> Segments(options: List<T>, current: T, label: (T) -> String, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { i, option ->
            SegmentedButton(selected = option == current, onClick = { onPick(option) }, shape = SegmentedButtonDefaults.itemShape(i, options.size)) {
                Text(label(option), fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}
