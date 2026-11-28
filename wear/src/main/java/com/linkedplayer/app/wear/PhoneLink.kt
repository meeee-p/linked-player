package com.linkedplayer.app.wear

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What the phone is playing. */
data class PhoneState(
    val hasSong: Boolean,
    val id: String,
    val title: String,
    val artist: String,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val favorite: Boolean,
    val volume: Int,
    val maxVolume: Int,
)

/** One row when browsing the library. */
data class Entry(val id: String, val title: String, val subtitle: String, val browsable: Boolean)

class Page(val items: List<Entry>, val total: Int)

class NoPhoneException : Exception("Phone not connected")

/** Sends requests to Linked Player on the phone (see WearBridge in the phone app). */
class PhoneLink(context: Context) {
    private val messages = Wearable.getMessageClient(context)
    private val nodes = Wearable.getNodeClient(context)
    @Volatile private var nodeId: String? = null
    private val artCache = HashMap<String, ImageBitmap?>()

    private suspend fun request(path: String, arg: String = ""): ByteArray {
        val node = nodeId ?: nodes.connectedNodes.await().let { list ->
            (list.firstOrNull { it.isNearby } ?: list.firstOrNull())?.id
        } ?: throw NoPhoneException()
        nodeId = node
        return try {
            messages.sendRequest(node, "/linked/$path", arg.toByteArray()).await()
        } catch (e: Exception) {
            nodeId = null // look for the phone again next time
            throw e
        }
    }

    private fun parseState(bytes: ByteArray): PhoneState {
        val o = JSONObject(String(bytes))
        return PhoneState(
            hasSong = o.optBoolean("hasSong"),
            id = o.optString("id"),
            title = o.optString("title"),
            artist = o.optString("artist"),
            playing = o.optBoolean("playing"),
            positionMs = o.optLong("positionMs"),
            durationMs = o.optLong("durationMs"),
            favorite = o.optBoolean("favorite"),
            volume = o.optInt("volume"),
            maxVolume = o.optInt("maxVolume", 15).coerceAtLeast(1),
        )
    }

    suspend fun state(): PhoneState = parseState(request("state"))

    suspend fun control(action: String): PhoneState = parseState(request("control", action))

    suspend fun play(id: String): PhoneState = parseState(request("play", id))

    suspend fun browse(id: String, offset: Int = 0): Page {
        val o = JSONObject(String(request("browse", JSONObject().put("id", id).put("offset", offset).toString())))
        val arr = o.optJSONArray("items")
        val items = (0 until (arr?.length() ?: 0)).map { i ->
            val e = arr!!.getJSONObject(i)
            Entry(e.optString("id"), e.optString("title"), e.optString("subtitle"), e.optBoolean("browsable"))
        }
        return Page(items, o.optInt("total", items.size))
    }

    suspend fun art(songId: String): ImageBitmap? {
        synchronized(artCache) { if (artCache.containsKey(songId)) return artCache[songId] }
        val bytes = request("art", songId)
        val image = withContext(Dispatchers.Default) {
            if (bytes.isEmpty()) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }
        synchronized(artCache) {
            if (artCache.size > 30) artCache.clear()
            artCache[songId] = image
        }
        return image
    }
}
