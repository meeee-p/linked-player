package com.linkedplayer.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * The imported Last.fm history, shared between devices through the server, so it only has to be
 * imported from Last.fm once (the Android app and the iPhone app use this same format).
 *
 * The history is far too big for the sync document, so it's kept in parts of [HistoryShare.PART_SIZE]
 * scrobbles, oldest first, each the description of its own hidden playlist named [HistoryShare.nameFor].
 * Parts only ever grow at the end (new scrobbles are newer), so a device re-uploads just the parts
 * it has more of than the server. A device without the history takes the parts from the server,
 * then asks Last.fm only for what's newer.
 */

/** One scrobble: time (epoch seconds), artist, title, album. Short names keep the parts small. */
@Serializable
data class HistoryItem(
    @SerialName("t") val time: Long,
    @SerialName("a") val artist: String,
    @SerialName("s") val title: String,
    @SerialName("l") val album: String = "",
)

@Serializable
data class HistoryPart(
    /** The Last.fm account it's from; another account's history is ignored. */
    val user: String,
    /** 1, 2, 3… */
    val part: Int,
    val items: List<HistoryItem>,
)

object HistoryShare {
    const val PART_SIZE = 25_000
    const val PREFIX = "Linked Player Last.fm history (part "

    fun nameFor(part: Int): String = "$PREFIX$part)"

    /** The part number of a playlist named by [nameFor], or null. */
    fun partOf(name: String): Int? =
        if (name.startsWith(PREFIX) && name.endsWith(")")) name.substring(PREFIX.length, name.length - 1).toIntOrNull() else null

    /** The history (sorted by time) cut into parts: 1 = the oldest [PART_SIZE] scrobbles, and so on. */
    fun parts(user: String, items: List<HistoryItem>): List<HistoryPart> =
        items.chunked(PART_SIZE).mapIndexed { i, chunk -> HistoryPart(user, i + 1, chunk) }

    /** Puts histories together: every scrobble once (by time), oldest first. */
    fun merge(a: List<HistoryItem>, b: List<HistoryItem>): List<HistoryItem> =
        (a + b).distinctBy { it.time }.sortedBy { it.time }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun encode(part: HistoryPart): String = json.encodeToString(HistoryPart.serializer(), part)

    @Throws(Exception::class)
    fun decode(text: String): HistoryPart = json.decodeFromString(HistoryPart.serializer(), text)
}
