package com.linkedplayer.shared

import java.util.Calendar
import java.util.TimeZone

/**
 * One play for the stats: in Linked Player (any device) or a Last.fm scrobble from anywhere.
 * [songId] is the library song when there is one (as a string, so every app can use its own ids);
 * the keys are normalized names. [length] is the song's length in seconds when known, else 0.
 */
class StatsPlay(
    val time: Long, val artist: String, val title: String, val album: String, val songId: String?, val fromApp: Boolean,
    val artistKey: String, val songKey: String, val albumKey: String,
    val length: Long = 0,
)

/**
 * The numbers behind the Stats tab, worked out off the main thread from [StatsPlay]s
 * sorted by time (an app's plays, or the Last.fm history joined with them). The same rules as
 * the iPhone app's StatsEngine.swift. Pure: tested in StatsEngineTest.
 */
object StatsEngine {
    enum class Span(val field: Int) { Day(Calendar.DAY_OF_MONTH), Week(Calendar.WEEK_OF_YEAR), Month(Calendar.MONTH), Year(Calendar.YEAR) }

    /** A bar: plays from [start] up to [end] (epoch seconds). */
    data class Bucket(val start: Long, val end: Long, val plays: Int)

    data class Entry(val key: String, val name: String, val detail: String, val plays: Int, val appPlays: Int, val songId: String?)

    class Summary(
        val plays: Int,
        val appPlays: Int,
        val artists: Int,
        val songs: Int,
        val seconds: Long,
        val topSongs: List<Entry>,
        val topArtists: List<Entry>,
        val topAlbums: List<Entry>,
        /** Newest first. */
        val recent: List<StatsPlay>,
        val unit: Span,
        val buckets: List<Bucket>,
        /** Plays by weekday (0 = Monday … 6 = Sunday) and hour. */
        val heat: Array<IntArray>,
        val busiestDay: Long?,
        val busiestDayPlays: Int,
        /** Artists first heard in this period (not for All Time), most played first. */
        val discoveries: List<Entry>,
        val daysListened: Int,
    )

    class Streaks(val longest: Int, val longestEnd: Long?, val current: Int)

    enum class Kind { Song, Artist, Album }

    class Detail(
        val plays: Int, val appPlays: Int, val first: Long?, val last: Long?,
        val unit: Span, val buckets: List<Bucket>,
        val topSongs: List<Entry>, val topAlbums: List<Entry>,
        val name: String, val detail: String, val songId: String?,
    )

    /** The local day number of a time (days since 1970 in this time zone). */
    fun day(t: Long, offset: Long): Long = Math.floorDiv(t + offset, 86_400L)

    fun offsetNow(): Long = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L

    fun lowerBound(plays: List<StatsPlay>, t: Long): Int {
        var lo = 0
        var hi = plays.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (plays[mid].time < t) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private class Counter(val first: StatsPlay) {
        var plays = 0
        var app = 0
        var songId: String? = null
        fun add(p: StatsPlay) {
            plays++
            if (p.fromApp) app++
            if (songId == null) songId = p.songId
        }
    }

    private fun top(
        d: Map<String, Counter>, n: Int,
        name: (StatsPlay) -> String, detail: (StatsPlay) -> String,
    ): List<Entry> = d.entries
        .sortedWith(compareByDescending<Map.Entry<String, Counter>> { it.value.plays }.thenBy { it.key })
        .take(n)
        .map { Entry(it.key, name(it.value.first), detail(it.value.first), it.value.plays, it.value.app, it.value.songId) }

    /** The bars from [start] to [end] (epoch seconds), one per [unit]. */
    fun buckets(plays: List<StatsPlay>, start: Long, end: Long, unit: Span): List<Bucket> {
        val c = Calendar.getInstance()
        c.timeInMillis = start * 1000
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        when (unit) {
            Span.Day -> {}
            Span.Week -> c.set(Calendar.DAY_OF_WEEK, c.firstDayOfWeek).also { if (c.timeInMillis > start * 1000) c.add(Calendar.WEEK_OF_YEAR, -1) }
            Span.Month -> c.set(Calendar.DAY_OF_MONTH, 1)
            Span.Year -> c.set(Calendar.DAY_OF_YEAR, 1)
        }
        val starts = ArrayList<Long>()
        while (c.timeInMillis / 1000 < end && starts.size < 2000) {
            starts += c.timeInMillis / 1000
            c.add(unit.field, 1)
        }
        if (starts.isEmpty()) return emptyList()
        val counts = IntArray(starts.size)
        for (p in plays) {
            var lo = 0
            var hi = starts.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (starts[mid] <= p.time) lo = mid + 1 else hi = mid
            }
            if (lo > 0) counts[lo - 1]++
        }
        val after = c.timeInMillis / 1000
        return starts.indices.map { i -> Bucket(starts[i], if (i + 1 < starts.size) starts[i + 1] else after, counts[i]) }
    }

    /** Everything for the plays from [from] up to [to] (epoch seconds). [all] is sorted by time. */
    fun summary(
        all: List<StatsPlay>, from: Long, to: Long = Long.MAX_VALUE, unit: Span? = null, topCount: Int = 10,
        now: Long = System.currentTimeMillis() / 1000, offset: Long = offsetNow(),
    ): Summary {
        val lo = lowerBound(all, from)
        val hi = if (to == Long.MAX_VALUE) all.size else lowerBound(all, to)
        val slice = if (lo < hi) all.subList(lo, hi) else emptyList()
        val songs = HashMap<String, Counter>()
        val artists = HashMap<String, Counter>()
        val albums = HashMap<String, Counter>()
        val perDay = HashMap<Long, Int>()
        val heat = Array(7) { IntArray(24) }
        var app = 0
        var seconds = 0L
        for (p in slice) {
            if (p.fromApp) app++
            seconds += p.length
            songs.getOrPut(p.songKey) { Counter(p) }.add(p)
            artists.getOrPut(p.artistKey) { Counter(p) }.add(p)
            if (p.albumKey.isNotEmpty()) albums.getOrPut(p.albumKey) { Counter(p) }.add(p)
            val d = day(p.time, offset)
            perDay[d] = (perDay[d] ?: 0) + 1
            val weekday = Math.floorMod(d + 3, 7L).toInt() // 1970-01-01 was a Thursday; Monday = 0
            val hour = (Math.floorMod(p.time + offset, 86_400L) / 3600).toInt()
            heat[weekday][hour]++
        }
        val best = perDay.entries.maxWithOrNull(compareBy<Map.Entry<Long, Int>> { it.value }.thenByDescending { it.key })
        val start = if (from > 0) from else slice.firstOrNull()?.time ?: now
        val end = if (to == Long.MAX_VALUE) now else to
        val span = end - start
        val u = unit ?: when {
            span <= 40 * 86_400L -> Span.Day
            span <= 400 * 86_400L -> Span.Week
            span <= 4 * 366 * 86_400L -> Span.Month
            else -> Span.Year
        }
        val discoveries = if (from > 0 && slice.isNotEmpty()) {
            val heardBefore = HashSet<String>()
            for (i in 0 until lo) heardBefore += all[i].artistKey
            top(artists.filterKeys { it !in heardBefore }, 10, { it.artist }, { "first played " + shortDate(it.time) })
        } else emptyList()
        return Summary(
            plays = slice.size, appPlays = app, artists = artists.size, songs = songs.size, seconds = seconds,
            topSongs = top(songs, topCount, { it.title }, { it.artist }),
            topArtists = top(artists, topCount, { it.artist }, { "" }),
            topAlbums = top(albums, topCount, { it.album }, { it.artist }),
            recent = slice.asReversed().take(50),
            unit = u,
            buckets = if (slice.isEmpty()) emptyList() else buckets(slice, start, end, u),
            heat = heat,
            busiestDay = best?.let { it.key * 86_400L - offset + 43_200L },
            busiestDayPlays = best?.value ?: 0,
            discoveries = discoveries,
            daysListened = perDay.size,
        )
    }

    /** Days in a row with at least one play, over the whole history. */
    fun streaks(all: List<StatsPlay>, now: Long = System.currentTimeMillis() / 1000, offset: Long = offsetNow()): Streaks {
        val days = all.asSequence().map { day(it.time, offset) }.toSortedSet().toList()
        var longest = 0
        var longestEnd: Long? = null
        var run = 0
        var prev: Long? = null
        for (d in days) {
            run = if (prev != null && d == prev + 1) run + 1 else 1
            if (run > longest) { longest = run; longestEnd = d * 86_400L - offset + 43_200L }
            prev = d
        }
        var current = 0
        val today = day(now, offset)
        val last = days.lastOrNull()
        if (last != null && last >= today - 1) {
            var expect = last
            for (d in days.asReversed()) { if (d == expect) { current++; expect-- } else break }
        }
        return Streaks(longest, longestEnd, current)
    }

    /** Plays on this day one year ago, one per song. */
    fun yearAgo(all: List<StatsPlay>): List<StatsPlay> {
        val c = Calendar.getInstance()
        c.add(Calendar.YEAR, -1)
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        val start = c.timeInMillis / 1000
        c.add(Calendar.DAY_OF_MONTH, 1)
        val end = c.timeInMillis / 1000
        val seen = HashSet<String>()
        return all.subList(lowerBound(all, start), lowerBound(all, end)).filter { seen.add(it.songKey) }
    }

    /** One song, artist or album: plays over time, first and last play, its top songs (and albums). */
    fun detail(all: List<StatsPlay>, kind: Kind, key: String, now: Long = System.currentTimeMillis() / 1000): Detail {
        val mine = all.filter {
            when (kind) {
                Kind.Song -> it.songKey
                Kind.Artist -> it.artistKey
                Kind.Album -> it.albumKey
            } == key
        }
        val songs = HashMap<String, Counter>()
        val albums = HashMap<String, Counter>()
        for (p in mine) {
            songs.getOrPut(p.songKey) { Counter(p) }.add(p)
            if (p.albumKey.isNotEmpty()) albums.getOrPut(p.albumKey) { Counter(p) }.add(p)
        }
        val first = mine.firstOrNull()
        val span = now - (first?.time ?: now)
        val unit = when {
            span <= 60 * 86_400L -> Span.Week
            span <= 4 * 366 * 86_400L -> Span.Month
            else -> Span.Year
        }
        return Detail(
            plays = mine.size,
            appPlays = mine.count { it.fromApp },
            first = first?.time,
            last = mine.lastOrNull()?.time,
            unit = unit,
            buckets = if (first == null) emptyList() else buckets(mine, first.time, now, unit),
            topSongs = if (kind == Kind.Song) emptyList() else top(songs, 15, { it.title }, { it.album }),
            topAlbums = if (kind == Kind.Artist) top(albums, 10, { it.album }, { "" }) else emptyList(),
            name = when (kind) { Kind.Song -> first?.title; Kind.Artist -> first?.artist; Kind.Album -> first?.album }.orEmpty(),
            detail = if (kind == Kind.Artist) "" else first?.artist.orEmpty(),
            songId = mine.firstNotNullOfOrNull { it.songId },
        )
    }

    fun shortDate(t: Long): String =
        java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(t * 1000))
}
