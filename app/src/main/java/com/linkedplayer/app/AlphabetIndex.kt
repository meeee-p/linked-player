package com.linkedplayer.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import java.text.Normalizer

/** The letters on the index bar, in the order lists are sorted (numbers and symbols first). */
internal const val INDEX_LETTERS = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ"

/** The index letter a name files under: "The Beatles" → B, "Édith Piaf" → E, "2Pac" → #. */
internal fun indexLetter(name: String): Char {
    val key = Normalizer.normalize(Sorting.nameKey(name), Normalizer.Form.NFD)
    val c = key.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: return '#'
    return if (c in 'A'..'Z') c else '#'
}

/** For each letter, the position of the first item filed under it. */
internal fun <T> letterPositions(items: List<T>, name: (T) -> String): Map<Char, Int> {
    val out = HashMap<Char, Int>()
    items.forEachIndexed { i, item -> out.putIfAbsent(indexLetter(name(item)), i) }
    return out
}

/**
 * Apple Music-style A–Z bar along the right edge. Tap or slide along it to jump; [onJump] gets
 * the position of the first item for that letter (or the next letter that has items). A large
 * letter shows in the middle while sliding.
 */
@Composable
internal fun AlphabetIndex(positions: Map<Char, Int>, modifier: Modifier = Modifier, onJump: (Int) -> Unit) {
    if (positions.size < 2) return
    val haptic = LocalHapticFeedback.current
    val jump by rememberUpdatedState(onJump)
    val latest by rememberUpdatedState(positions)
    var active by remember { mutableStateOf<Char?>(null) }

    fun select(letterIndex: Int) {
        val i = letterIndex.coerceIn(0, INDEX_LETTERS.lastIndex)
        val letter = INDEX_LETTERS[i]
        if (letter == active) return
        active = letter
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        // This letter, or the nearest one after it that has items (else the last before it).
        val target = (i..INDEX_LETTERS.lastIndex).firstNotNullOfOrNull { latest[INDEX_LETTERS[it]] }
            ?: (i downTo 0).firstNotNullOfOrNull { latest[INDEX_LETTERS[it]] }
            ?: return
        jump(target)
    }

    Box(modifier) {
        BoxWithConstraints(Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp)) {
            val letterHeight = min(16.dp, maxHeight / INDEX_LETTERS.length)
            val letterPx = with(LocalDensity.current) { letterHeight.toPx() }
            Column(
                Modifier.align(Alignment.CenterEnd)
                    .width(22.dp)
                    .pointerInput(letterPx) {
                        detectTapGestures(
                            onPress = { o ->
                                select((o.y / letterPx).toInt())
                                tryAwaitRelease()
                                active = null
                            }
                        )
                    }
                    .pointerInput(letterPx) {
                        detectVerticalDragGestures(
                            onDragStart = { o -> select((o.y / letterPx).toInt()) },
                            onDragEnd = { active = null },
                            onDragCancel = { active = null },
                        ) { change, _ ->
                            change.consume()
                            select((change.position.y / letterPx).toInt())
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                INDEX_LETTERS.forEach { letter ->
                    Box(Modifier.height(letterHeight).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            letter.toString(),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (letter in positions) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                        )
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = active != null,
            enter = fadeIn(tween(100)) + scaleIn(tween(120), initialScale = 0.8f),
            exit = fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.9f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                Modifier.size(84.dp).clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.95f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    (active ?: ' ').toString(), fontSize = 44.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
