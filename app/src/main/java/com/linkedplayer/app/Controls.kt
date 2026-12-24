package com.linkedplayer.app

import android.content.Context
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LargeTitle(text: String, horizontal: Dp = 20.dp) {
    Text(
        text,
        modifier = Modifier.padding(start = horizontal, end = horizontal, top = 16.dp, bottom = 8.dp),
        style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
    )
}

/**
 * The Play / Shuffle pair at the top of a list: the main one ([solid]) in the accent color (or in
 * [fill], with [onFill] text), the others clear glass.
 */
@Composable
internal fun PillButton(
    text: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, solid: Boolean = false,
    fill: Color = AccentFill, onFill: Color = Color.White, onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    Button(
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() },
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier.height(48.dp).pressScale(interaction).then(if (solid) Modifier else Modifier.clearGlass(CircleShape)),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (solid) fill else Color.Transparent,
            contentColor = if (solid) onFill else MaterialTheme.colorScheme.onBackground,
            disabledContainerColor = if (solid) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        ),
        elevation = null
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable
internal fun RedTextButton(text: String, enabled: Boolean = true, fontSize: Int = 16, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) {
        Text(text, color = if (enabled) MaterialTheme.colorScheme.primary else Secondary, fontSize = fontSize.sp)
    }
}

@Composable
internal fun CenterMessage(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text, textAlign = TextAlign.Center, color = Secondary)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onAction) { Text(action) }
        }
    }
}

/** Opens [url] in a Chrome custom tab (or any browser), on top of the app. */
internal fun openInBrowser(context: android.content.Context, url: String) {
    val uri = android.net.Uri.parse(url)
    try {
        androidx.browser.customtabs.CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
    } catch (e: Exception) {
        runCatching {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
