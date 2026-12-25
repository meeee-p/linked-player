import Foundation
import Observation

enum StatsSource: String, CaseIterable, Identifiable { case app = "Linked Player", everything = "Everything"; var id: String { rawValue } }
enum StatsPeriod: String, CaseIterable, Identifiable { case month = "Month", year = "Year", all = "All Time"; var id: String { rawValue } }

/// The joined plays, shared by the Stats pages, worked out again only when something changed.
@Observable
@MainActor
final class StatsData {
    static let shared = StatsData()
    var source: StatsSource = .app
    private(set) var plays: [StatsPlay] = []
    private(set) var streaks = StatsStreaks()
    private(set) var yearAgo: [StatsPlay] = []
    private(set) var ready = false
    private(set) var history: [Scrobble] = []
    @ObservationIgnored private var key = ""

    func loadHistory() async {
        history = await Task.detached(priority: .userInitiated) { LastFmHistory.read() }.value
    }

    func refresh(_ model: AppModel) async {
        let k = "\(source.rawValue)|\(history.count)|\(model.lists.state.plays.count)|\(model.library.songs.count)"
        guard k != key else { return }
        key = k
        ready = false
        let joined = await join(model)
        let (s, y) = await Task.detached(priority: .userInitiated) { (StatsEngine.streaks(joined), StatsEngine.yearAgo(joined)) }.value
        guard key == k else { return }
        plays = joined
        streaks = s
        yearAgo = y
        ready = true
    }

    /// The plays counted, sorted by time: this app's, or (Everything) the Last.fm history joined
    /// with them. Song lookups are taken here; the joining runs in the background.
    private func join(_ model: AppModel) async -> [StatsPlay] {
        let appPlays = model.lists.state.plays.sorted { $0.start < $1.start }
        var bySongId: [String: Song] = [:]
        for p in appPlays where bySongId[p.song] == nil { if let s = model.library.song(p.song) { bySongId[p.song] = s } }
        let everything = source == .everything
        var byKey: [String: String] = [:]
        var lengths: [String: Double] = [:]
        for s in model.library.songs { lengths[s.id] = s.duration }
        if everything {
            for s in model.library.songs { let k = matchKey(s.artist) + "|" + matchKey(s.title); if byKey[k] == nil { byKey[k] = s.id } }
        }
        let history = everything ? self.history : []
        let songIds = byKey
        let songsById = bySongId
        let songLengths = lengths
        return await Task.detached(priority: .userInitiated) { () -> [StatsPlay] in
            var keys: [String: String] = [:]
            func key(_ s: String) -> String {
                if let k = keys[s] { return k }
                let k = matchKey(s)
                keys[s] = k
                return k
            }
            func play(_ time: Int64, _ artist: String, _ title: String, _ album: String, _ songId: String?, _ fromApp: Bool, _ length: Double) -> StatsPlay {
                let a = key(artist)
                return StatsPlay(time: time, artist: artist, title: title, album: album, songId: songId, fromApp: fromApp,
                                 artistKey: a, songKey: a + "|" + key(title), albumKey: album.isEmpty ? "" : a + "|" + key(album), length: length)
            }
            func appPlay(_ p: PlayRecord) -> StatsPlay? {
                guard let s = songsById[p.song] else { return nil }
                return play(p.start, s.artist, s.title, s.album, s.id, true, p.length > 0 ? Double(p.length) : s.duration)
            }
            guard everything else { return appPlays.compactMap(appPlay) }
            var used = [Bool](repeating: false, count: appPlays.count)
            let starts = appPlays.map(\.start)
            func claim(_ t: Int64) -> Bool {
                var lo = 0, hi = starts.count
                while lo < hi { let mid = (lo + hi) / 2; if starts[mid] < t - 5 { lo = mid + 1 } else { hi = mid } }
                var i = lo
                while i < starts.count && starts[i] <= t + 5 {
                    if !used[i] { used[i] = true; return true }
                    i += 1
                }
                return false
            }
            var out: [StatsPlay] = []
            out.reserveCapacity(history.count + appPlays.count)
            for h in history {
                let id = songIds[key(h.artist) + "|" + key(h.title)]
                out.append(play(h.time, h.artist, h.title, h.album, id, claim(h.time), id.flatMap { songLengths[$0] } ?? 0))
            }
            for (i, p) in appPlays.enumerated() where !used[i] { if let pl = appPlay(p) { out.append(pl) } }
            out.sort { $0.time < $1.time }
            return out
        }.value
    }
}
