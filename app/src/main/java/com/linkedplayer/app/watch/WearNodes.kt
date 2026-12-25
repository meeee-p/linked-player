package com.linkedplayer.app.watch

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.TimeUnit

/** The connected watch(es), for messages and requests to the watch app. Blocking: call off the main thread. */
object WearNodes {
    fun all(context: Context): List<Node> =
        runCatching { Tasks.await(Wearable.getNodeClient(context.applicationContext).connectedNodes, 10, TimeUnit.SECONDS) }.getOrDefault(emptyList())

    /** The nearest connected watch's id, or null. */
    fun nearest(context: Context): String? = all(context).let { list -> (list.firstOrNull { it.isNearby } ?: list.firstOrNull())?.id }

    /** Sends a message to every connected watch; false if none was there. */
    fun message(context: Context, path: String, data: ByteArray = ByteArray(0)): Boolean {
        val nodes = all(context)
        if (nodes.isEmpty()) return false
        val client = Wearable.getMessageClient(context.applicationContext)
        return nodes.map { runCatching { Tasks.await(client.sendMessage(it.id, path, data), 10, TimeUnit.SECONDS) }.isSuccess }.any { it }
    }

    /** A request to the nearest watch, answered with bytes; null if it couldn't be reached. */
    fun request(context: Context, path: String, data: ByteArray = ByteArray(0)): ByteArray? {
        val node = nearest(context) ?: return null
        return runCatching { Tasks.await(Wearable.getMessageClient(context.applicationContext).sendRequest(node, path, data), 10, TimeUnit.SECONDS) }.getOrNull()
    }
}
