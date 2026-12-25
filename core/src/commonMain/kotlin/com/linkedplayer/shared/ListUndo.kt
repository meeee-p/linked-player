package com.linkedplayer.shared

/** Undo for lists that can change again before it's tapped (by a sync, or by you). */
object ListUndo {
    /**
     * [now] without one change, the one that made [before] into [after]: what it removed goes back to
     * its place, what it added is removed, and what it changed is put back by [restore]. Everything
     * that happened to the list since stays. Items are told apart by [id].
     */
    fun <T> undo(
        now: List<T>, before: List<T>, after: List<T>,
        id: (T) -> Any? = { it },
        restore: (now: T, before: T, after: T) -> T = { _, was, _ -> was },
    ): List<T> {
        val was = before.associateBy(id)
        val became = after.associateBy(id)
        val kept = now.mapNotNull { item ->
            val old = was[id(item)]
            val new = became[id(item)]
            when {
                new == null || old == new -> item // not touched by the change (or already back)
                old == null -> null
                else -> restore(item, old, new)
            }
        }
        // Each removed item goes after the one it followed, or its nearest neighbor before that is still there.
        val present = kept.mapTo(HashSet(), id)
        val start = ArrayList<T>()
        val following = HashMap<Any?, MutableList<T>>()
        var place: MutableList<T> = start
        for (item in before) {
            val key = id(item)
            if (key in present) place = following.getOrPut(key) { ArrayList() } else if (key !in became) place.add(item)
        }
        return start + kept.flatMap { listOf(it) + following[id(it)].orEmpty() }
    }
}
