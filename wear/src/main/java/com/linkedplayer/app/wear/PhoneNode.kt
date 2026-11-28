package com.linkedplayer.app.wear

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.TimeUnit

/** The paired phone, for requests and messages to Linked Player there. Blocking: call off the main thread. */
object PhoneNode {
    /** The nearest connected phone's id, or null when it can't be reached. */
    fun id(context: Context): String? = runCatching {
        Tasks.await(Wearable.getNodeClient(context.applicationContext).connectedNodes, 10, TimeUnit.SECONDS)
            .let { list -> (list.firstOrNull { it.isNearby } ?: list.firstOrNull())?.id }
    }.getOrNull()

    /** A request answered with bytes; throws when it fails. */
    fun request(context: Context, node: String, path: String, data: ByteArray, timeoutSec: Long = 20): ByteArray =
        Tasks.await(Wearable.getMessageClient(context.applicationContext).sendRequest(node, path, data), timeoutSec, TimeUnit.SECONDS)

    /** A one-way message to the phone, if it's there. */
    fun message(context: Context, path: String, data: ByteArray) {
        val node = id(context) ?: return
        runCatching { Tasks.await(Wearable.getMessageClient(context.applicationContext).sendMessage(node, path, data), 10, TimeUnit.SECONDS) }
    }
}
