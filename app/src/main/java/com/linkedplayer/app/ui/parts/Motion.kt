package com.linkedplayer.app.ui.parts

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.linkedplayer.app.ui.playing.PlayerUi

/** What's playing, available to any screen (for the "now playing" bars on song rows). */
internal val LocalNowPlaying = compositionLocalOf<PlayerUi?> { null }

/** Favorite song ids, so any song row can show its star. */
internal val LocalFavorites = compositionLocalOf<Set<Long>> { emptySet() }

/** Whether song rows mark songs that are missing their title, artist or album. */
internal val LocalFlagMissing = compositionLocalOf { true }

/** Shrinks the element slightly while it's pressed, then springs back. */
internal fun Modifier.pressScale(interaction: MutableInteractionSource, pressedScale: Float = 0.96f): Modifier =
    composed {
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(
            if (pressed) pressedScale else 1f,
            spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
            label = "pressScale"
        )
        graphicsLayer { scaleX = scale; scaleY = scale }
    }

/** A clickable that also presses in when tapped. */
internal fun Modifier.bouncyClickable(pressedScale: Float = 0.96f, onClick: () -> Unit): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    this
        .pressScale(interaction, pressedScale)
        .clickable(interactionSource = interaction, indication = ripple(), onClick = onClick)
}

/** Three little bouncing bars, shown on the song that's playing. They rest when paused. */
@Composable
internal fun PlayingBars(playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "bars")
    val bars = listOf(0, 1, 2).map { i ->
        transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(380 + i * 140, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "bar$i"
        )
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        bars.forEachIndexed { i, bar ->
            val height = if (playing) bar.value else listOf(0.35f, 0.6f, 0.45f)[i]
            Box(
                Modifier.width(3.dp).fillMaxHeight(height)
                    .clip(RoundedCornerShape(1.dp)).background(color)
            )
        }
    }
}

/** The small tick a finger feels when something switches. */
@Composable
internal fun rememberTick(): () -> Unit {
    val haptic = LocalHapticFeedback.current
    return remember(haptic) { { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) } }
}
