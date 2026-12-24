package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Test

class SyncNamesTest {
    // "P" is this phone's copy of the server's "k"; "Q" is its copy of "q".
    private fun here(keys: List<String>, local: List<String>) = SyncNames.songsHere(
        keys, local,
        nameOf = { when (it) { "P" -> "k"; "Q" -> "q"; "only here" -> null; else -> it } },
        copyOf = { if (it == "q") "Q" else null },
        serverSong = { it },
    )

    @Test fun `the copy that's known wins, one that isn't matched right now stays as it was`() =
        assertEquals(listOf("a", "P", "Q"), here(listOf("a", "k", "q"), listOf("P", "only here")))

    @Test fun `both versions in the list both stay`() = assertEquals(listOf("P", "k"), here(listOf("k"), listOf("P", "k")))

    @Test fun `a second group of the same songs' other copies stays on this device`() {
        fun onlyHere(vararg groups: List<String>) = SyncNames.groupsOnlyHere(groups.toList()) { when (it) { "P" -> "k"; "Q" -> "q"; "only here" -> null; else -> it } }
        assertEquals(setOf(1), onlyHere(listOf("P", "Q"), listOf("k", "q"), listOf("a", "b")))
        assertEquals(setOf(0), onlyHere(listOf("only here", "P"), listOf("k", "q")))
        assertEquals(emptySet<Int>(), onlyHere(listOf("P", "Q"), listOf("a", "b")))
    }

    @Test fun `not in the list here it's the server's song`() = assertEquals(listOf("k"), here(listOf("k"), emptyList()))
}
