package com.linkedplayer.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.shared.AudioFormat

/** Badge colors: yellow for CD quality or better, then green, orange, red. */
internal fun QualityTier.color(): Color = when (this) {
    QualityTier.Lossless -> Color(0xFFFFD60A)
    QualityTier.High -> Color(0xFF30D158)
    QualityTier.Medium -> Color(0xFFFF9F0A)
    QualityTier.Low -> Color(0xFFFF453A)
}

@Composable
internal fun QualityBadge(info: AudioInfo, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val color = info.tier.color()
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .clip(shape)
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.55f), shape)
            .bouncyClickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(info.shortBadge, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Where the playing song comes from, as a pill the same height as the quality badge. Tap for words.
 * - Downloaded: the only filled pill, with the same check-arrow as downloaded songs in lists.
 *   Check marks and "downloaded" are kept for real downloads.
 * - Streaming: an outlined cloud (as in song lists). While the song is still loading, a small ring
 *   fills up beside it ([saved], 0–1, from the temporary stream cache); then it's just the cloud.
 * - On the phone: an outlined phone.
 */
@Composable
internal fun SourceBadge(source: SongSource, saved: Float?, modifier: Modifier = Modifier, onClick: (SongSource) -> Unit) {
    val color = Color.White.copy(alpha = 0.75f)
    val shape = RoundedCornerShape(50)
    val kept = source == SongSource.Downloaded
    Box(
        modifier.clip(shape)
            .background(if (kept) Color.White.copy(alpha = 0.85f) else color.copy(alpha = 0.12f))
            .border(1.dp, if (kept) Color.Transparent else color.copy(alpha = 0.35f), shape)
            .bouncyClickable { onClick(source) }
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        val loading = source == SongSource.Streaming && saved != null && saved < 1f
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when (source) {
                    SongSource.Device -> Icons.Filled.PhoneAndroid
                    SongSource.Downloaded -> Icons.Filled.DownloadDone
                    SongSource.Streaming -> Icons.Outlined.Cloud
                },
                contentDescription = source.label,
                tint = if (kept) Color.Black.copy(alpha = 0.8f) else color,
                modifier = Modifier.size(14.dp)
            )
            AnimatedVisibility(loading) {
                val shown by animateFloatAsState(saved ?: 0f, label = "saved")
                CircularProgressIndicator(
                    progress = { shown.coerceIn(0.02f, 1f) },
                    color = color, trackColor = color.copy(alpha = 0.25f), strokeWidth = 1.5.dp,
                    modifier = Modifier.padding(start = 5.dp).size(11.dp)
                )
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String, color: Color = Color.Unspecified) = Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
    Text(label, fontSize = 15.sp, color = Secondary, modifier = Modifier.weight(1f))
    Text(value, fontSize = 15.sp, color = color)
}

/** What the quality badge opens: the file's details, how playing it went, and what the colors mean. */
@Composable
internal fun QualityDialog(info: AudioInfo, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Audio quality") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(info.tier.color()))
                    Spacer(Modifier.width(8.dp))
                    Text(info.tier.label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(info.tier.explanation, fontSize = 14.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
                Text(AudioFormat.describe(info.codec), fontSize = 14.sp, color = Secondary, modifier = Modifier.padding(bottom = 12.dp))
                info.details.forEach { (label, value) -> Fact(label, value) }
                if (!info.lossless && info.mp3EquivalentKbps != null && info.codec != "MP3") {
                    Text(
                        "${info.codec} at ${info.kbps} kbps sounds about like ${info.mp3EquivalentKbps} kbps MP3.",
                        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 8.dp)
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                // Glitches while playing this song, to help track down crackles or gaps.
                Text("This song so far", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                listOf(
                    "Audio dropouts" to PlaybackHealth.dropouts,
                    "Waits for data" to PlaybackHealth.waits,
                    "Connection retries" to PlaybackHealth.connectionErrors,
                ).forEach { (label, n) -> Fact(label, n.toString(), if (n > 0) AccentColor else Color.Unspecified) }
                Text(
                    "Dropouts are tiny gaps when the phone was too busy to keep the sound going. " +
                        "Waits are pauses while more of a streamed song arrives.",
                    fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp)
                )
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                QualityTier.entries.forEach { tier ->
                    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(tier.color()))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when (tier) {
                                QualityTier.Lossless -> "CD quality or better (lossless)"
                                QualityTier.High -> "High: about 256 kbps MP3 or better"
                                QualityTier.Medium -> "Medium: between 128 and 256 kbps MP3"
                                QualityTier.Low -> "Low: 128 kbps MP3 or worse"
                            },
                            fontSize = 13.sp, color = Secondary
                        )
                    }
                }
            }
        },
        confirmButton = { RedTextButton("Done", onClick = onDismiss) }
    )
}

