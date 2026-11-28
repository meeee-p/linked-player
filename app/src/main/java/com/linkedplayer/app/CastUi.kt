package com.linkedplayer.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The "play on" button in Now Playing: accent colored while a DLNA device is playing. */
@Composable
internal fun CastButton(tint: Color, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val on = Cast.active != null
    IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() }) {
        Icon(
            if (on) Icons.Filled.CastConnected else Icons.Filled.Cast,
            contentDescription = if (on) "Playing on ${Cast.active?.name}" else "Play on another device",
            tint = if (on) AccentColor else tint,
        )
    }
}

/** Pick where music plays: this phone or a DLNA device on the Wi-Fi. Searches when opened. */
@Composable
internal fun CastDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Cast.search(ctx) }
    val active = Cast.active
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Play on") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DeviceRow(Icons.Filled.PhoneAndroid, "This phone", null, selected = active == null, busy = false) {
                    Cast.choose(null)
                    onDismiss()
                }
                Cast.devices.forEach { d ->
                    DeviceRow(
                        Icons.Filled.Speaker, d.name, d.model.takeIf { it.isNotBlank() && it != d.name },
                        selected = active?.id == d.id, busy = Cast.connecting?.id == d.id,
                    ) { Cast.choose(d) }
                }
                Spacer(Modifier.height(8.dp))
                if (Cast.searching) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Looking for players on your Wi-Fi…", fontSize = 14.sp, color = Secondary)
                    }
                } else {
                    TextButton(onClick = { Cast.search(ctx) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Search again")
                    }
                }
                Cast.message?.let {
                    Text(it, fontSize = 14.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                }
                if (!Cast.searching && Cast.devices.isEmpty()) {
                    Text(
                        "No players found. Put the player on the same Wi-Fi as your phone and turn on " +
                            "DLNA in its settings.",
                        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 6.dp)
                    )
                }
                Text(
                    "Songs play from your phone over the Wi-Fi, so keep the app's music on the phone's network. " +
                        "The equalizer and volume leveling only work on the phone.",
                    fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(top = 10.dp)
                )
            }
        },
        confirmButton = { RedTextButton("Done", onClick = onDismiss) },
    )
}

@Composable
private fun DeviceRow(icon: ImageVector, name: String, detail: String?, selected: Boolean, busy: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) AccentColor else Secondary, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) AccentColor else Color.Unspecified,
            )
            if (detail != null) Text(detail, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            selected -> Icon(Icons.Filled.Check, contentDescription = "Playing here", tint = AccentColor)
        }
    }
}
