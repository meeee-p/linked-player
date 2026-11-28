import Foundation

/// The numbers behind Listening Stats, worked out off the main thread: a long Last.fm history is
/// hundreds of thousands of plays. Everything here is plain data in, plain data out.

/// One play: in Linked Player (any device, through server sync) or a Last.fm scrobble from
/// anywhere. Times are seconds. The keys are the names made comparable (matchKey), worked out once.
struct StatsPlay: Sendable {
    var time: Int64
    var artist: String
    var title: String
    var album: String
    var songId: String?
    var fromApp: Bool
    var artistKey: String
    var songKey: String
    var albumKey: String
    /// Length in seconds when known (songs in the library), else 0.
    var length: Double
}

/// A top song, artist or album.
struct StatsEntry: Identifiable, Sendable, Hashable {
    var id: String
    var name: String
    var detail: String
    var plays: Int
    var appPlays: Int
    var songId: String?
}

/// A bar in a chart: plays from [start] up to [end].
struct StatsBucket: Identifiable, Sendable, Hashable {
    var start: Date
    var end: Date
    var plays: Int
    var id: Date { start }
}

enum StatsUnit: Sendable {
    case day, week, month, year
    var component: Calendar.Component {
        switch self {
        case .day: return .day
        case .week: return .weekOfYear
        case .month: return .month
        case .year: return .year
        }
    }
}

struct StatsSummary: Sendable {
    var count = 0
    var app = 0
    var artists = 0
    var songs = 0
    var seconds = 0.0
    var topSongs: [StatsEntry] = []
    var topArtists: [StatsEntry] = []
    var topAlbums: [StatsEntry] = []
    var recent: [StatsPlay] = []
    var unit: StatsUnit = .day
    var buckets: [StatsBucket] = []
    /// Plays by weekday (0 = Monday … 6 = Sunday) and hour (0…23).
    var heat: [[Int]] = Array(repeating: Array(repeating: 0, count: 24), count: 7)
    var busiestDay: Date? = nil
    var busiestDayPlays = 0
    /// Artists first heard in this period (not for All Time), most played first.
    var discoveries: [StatsEntry] = []
    var daysListened = 0
}

/// Days in a row with at least one play, over the whole history.
struct StatsStreaks: Sendable {
    var longest = 0
    var longestEnd: Date? = nil
    var current = 0
}

/// One song, artist or album's own numbers.
struct StatsDetail: Sendable {
    var count = 0
    var app = 0
    var first: Int64? = nil
    var last: Int64? = nil
    var unit: StatsUnit = .month
    var buckets: [StatsBucket] = []
    var topSongs: [StatsEntry] = []
    var topAlbums: [StatsEntry] = []
    var name = ""
    var detail = ""
    var songId: String? = nil
}

enum StatsEngine {
    /// The local day number of a time (days since 1970 in this time zone), cheaper than Calendar.
    static func day(_ t: Int64, _ offset: Int64) -> Int64 {
        let local = t + offset
        return local >= 0 ? local / 86400 : (local - 86399) / 86400
    }

    /// The first play at or after [t] in plays sorted by time.
    static func lowerBound(_ plays: [StatsPlay], _ t: Int64) -> Int {
        var lo = 0, hi = plays.count
        while lo < hi { let mid = (lo + hi) / 2; if plays[mid].time < t { lo = mid + 1 } else { hi = mid } }
        return lo
    }

    private struct Counter { var first: StatsPlay; var plays = 0; var app = 0; var songId: String? = nil }

    private static func add(_ d: inout [String: Counter], _ k: String, _ p: StatsPlay) {
        var c = d[k] ?? Counter(first: p)
        c.plays += 1
        if p.fromApp { c.app += 1 }
        if c.songId == nil { c.songId = p.songId }
        d[k] = c
    }

    private static func top(_ d: [String: Counter], _ n: Int, _ name: (StatsPlay) -> String, _ detail: (StatsPlay) -> String) -> [StatsEntry] {
        d.sorted { $0.value.plays != $1.value.plays ? $0.value.plays > $1.value.plays : $0.key < $1.key }
            .prefix(n)
            .map { StatsEntry(id: $0.key, name: name($0.value.first), detail: detail($0.value.first), plays: $0.value.plays, appPlays: $0.value.app, songId: $0.value.songId) }
    }

    /// The bars for a chart from [start] to [end], one per [unit].
    static func buckets(_ plays: ArraySlice<StatsPlay>, from start: Date, to end: Date, unit: StatsUnit) -> [StatsBucket] {
        let cal = Calendar.current
        guard let first = cal.dateInterval(of: unit.component, for: start)?.start else { return [] }
        var starts: [Date] = []
        var d = first
        while d < end && starts.count < 2000 {
            starts.append(d)
            guard let next = cal.date(byAdding: unit.component, value: 1, to: d) else { break }
            d = next
        }
        guard !starts.isEmpty else { return [] }
        var counts = [Int](repeating: 0, count: starts.count)
        let times = starts.map { Int64($0.timeIntervalSince1970) }
        for p in plays {
            // The last bar starting at or before the play.
            var lo = 0, hi = times.count
            while lo < hi { let mid = (lo + hi) / 2; if times[mid] <= p.time { lo = mid + 1 } else { hi = mid } }
            if lo > 0 { counts[lo - 1] += 1 }
        }
        return starts.indices.map { i in
            StatsBucket(start: starts[i], end: i + 1 < starts.count ? starts[i + 1] : (cal.date(byAdding: unit.component, value: 1, to: starts[i]) ?? end), plays: counts[i])
        }
    }

    /// Everything for one period. [all]: every play, sorted by time.
    static func summary(_ all: [StatsPlay], from: Int64, to: Int64 = .max, unit: StatsUnit? = nil, topCount: Int = 10) -> StatsSummary {
        var s = StatsSummary()
        let lo = lowerBound(all, from)
        let hi = to == .max ? all.count : lowerBound(all, to)
        guard lo < hi else { return s }
        let slice = all[lo..<hi]
        let offset = Int64(TimeZone.current.secondsFromGMT())
        var songs: [String: Counter] = [:], artists: [String: Counter] = [:], albums: [String: Counter] = [:]
        var perDay: [Int64: Int] = [:]
        for p in slice {
            if p.fromApp { s.app += 1 }
            s.seconds += p.length
            add(&songs, p.songKey, p)
            add(&artists, p.artistKey, p)
            if !p.albumKey.isEmpty { add(&albums, p.albumKey, p) }
            let dayNumber = day(p.time, offset)
            perDay[dayNumber, default: 0] += 1
            let weekday = Int(((dayNumber + 3) % 7 + 7) % 7) // 1970-01-01 was a Thursday: Monday = 0
            let hour = Int((((p.time + offset) % 86400) + 86400) % 86400 / 3600)
            s.heat[weekday][hour] += 1
        }
        s.count = slice.count
        s.artists = artists.count
        s.songs = songs.count
        s.daysListened = perDay.count
        if let best = perDay.max(by: { $0.value != $1.value ? $0.value < $1.value : $0.key > $1.key }) {
            s.busiestDay = Date(timeIntervalSince1970: TimeInterval(best.key * 86400 - offset + 43200))
            s.busiestDayPlays = best.value
        }
        s.topSongs = top(songs, topCount, { $0.title }, { $0.artist })
        s.topArtists = top(artists, topCount, { $0.artist }, { _ in "" })
        s.topAlbums = top(albums, topCount, { $0.album }, { $0.artist })
        s.recent = Array(slice.suffix(50).reversed())

        // The chart: days in a month, weeks in a year, months or years for all time.
        let start = Date(timeIntervalSince1970: TimeInterval(from > 0 ? from : slice.first!.time))
        let end = to == .max ? Date() : Date(timeIntervalSince1970: TimeInterval(to))
        let span = end.timeIntervalSince(start)
        s.unit = unit ?? (span <= 40 * 86400 ? .day : (span <= 400 * 86400 ? .week : (span <= 4 * 366 * 86400 ? .month : .year)))
        s.buckets = buckets(slice, from: start, to: end, unit: s.unit)

        // Artists heard for the first time in this period.
        if from > 0 {
            var firstHeard: [String: Int64] = [:]
            for p in all[..<lo] where firstHeard[p.artistKey] == nil { firstHeard[p.artistKey] = p.time }
            let fresh = artists.filter { firstHeard[$0.key] == nil }
            s.discoveries = top(fresh, 10, { $0.artist }, { p in "first played " + shortDate(p.time) })
        }
        return s
    }

    static func streaks(_ all: [StatsPlay]) -> StatsStreaks {
        let offset = Int64(TimeZone.current.secondsFromGMT())
        var days: [Int64] = []
        for p in all {
            let d = day(p.time, offset)
            if days.last != d { days.append(d) }
        }
        days = Array(Set(days)).sorted()
        var r = StatsStreaks()
        var run = 0
        var prev: Int64? = nil
        for d in days {
            run = (prev.map { d == $0 + 1 } ?? false) ? run + 1 : 1
            if run > r.longest {
                r.longest = run
                r.longestEnd = Date(timeIntervalSince1970: TimeInterval(d * 86400 - offset + 43200))
            }
            prev = d
        }
        let today = day(Int64(Date().timeIntervalSince1970), offset)
        if let last = days.last, last >= today - 1 {
            var n = 0
            var expect = last
            for d in days.reversed() { if d == expect { n += 1; expect -= 1 } else { break } }
            r.current = n
        }
        return r
    }

    /// Plays on this day one year ago (one per song, in the order played).
    static func yearAgo(_ all: [StatsPlay]) -> [StatsPlay] {
        let cal = Calendar.current
        guard let ago = cal.date(byAdding: .year, value: -1, to: Date()),
              let day = cal.dateInterval(of: .day, for: ago) else { return [] }
        let lo = lowerBound(all, Int64(day.start.timeIntervalSince1970))
        let hi = lowerBound(all, Int64(day.end.timeIntervalSince1970))
        var seen = Set<String>()
        return all[lo..<hi].filter { seen.insert($0.songKey).inserted }
    }

    enum Kind: String, Sendable, Hashable { case song, artist, album }

    /// One song, artist or album: its plays over time, first and last play, and (for an artist or
    /// album) its top songs and albums.
    static func detail(_ all: [StatsPlay], kind: Kind, key: String) -> StatsDetail {
        var d = StatsDetail()
        var songs: [String: Counter] = [:], albums: [String: Counter] = [:]
        var mine: [StatsPlay] = []
        for p in all {
            let k: String
            switch kind {
            case .song: k = p.songKey
            case .artist: k = p.artistKey
            case .album: k = p.albumKey
            }
            guard k == key else { continue }
            mine.append(p)
            if p.fromApp { d.app += 1 }
            if d.songId == nil { d.songId = p.songId }
            add(&songs, p.songKey, p)
            if !p.albumKey.isEmpty { add(&albums, p.albumKey, p) }
        }
        guard let first = mine.first, let last = mine.last else { return d }
        d.count = mine.count
        d.first = first.time
        d.last = last.time
        switch kind {
        case .song: d.name = first.title; d.detail = first.artist
        case .artist: d.name = first.artist
        case .album: d.name = first.album; d.detail = first.artist
        }
        let start = Date(timeIntervalSince1970: TimeInterval(first.time))
        let span = Date().timeIntervalSince(start)
        d.unit = span <= 60 * 86400 ? .week : (span <= 4 * 366 * 86400 ? .month : .year)
        d.buckets = buckets(mine[...], from: start, to: Date(), unit: d.unit)
        if kind != .song { d.topSongs = top(songs, 15, { $0.title }, { $0.album }) }
        if kind == .artist { d.topAlbums = top(albums, 10, { $0.album }, { _ in "" }) }
        return d
    }

    static func shortDate(_ t: Int64) -> String {
        Date(timeIntervalSince1970: TimeInterval(t)).formatted(date: .abbreviated, time: .omitted)
    }
}
