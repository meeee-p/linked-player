import SwiftUI

/// Listening Stats: this month / this year / all time. "Linked Player" counts plays in this app on
/// every device (server sync); "Everything" joins the whole Last.fm history (any app) with them.
/// A scrobble came from Linked Player when one of its plays started within 5 seconds of it (the same
/// rule as the Android app's CombinedStats).
struct StatsView: View {
    enum Period: String, CaseIterable, Identifiable { case month = "This Month", year = "This Year", all = "All Time"; var id: String { rawValue } }
    enum Source: String, CaseIterable, Identifiable { case app = "Linked Player", everything = "Everything"; var id: String { rawValue } }

    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(LastFmClient.self) private var lastfm
    @Environment(UIState.self) private var ui
    @State private var period: Period = .month
    @State private var source: Source = .app
    @State private var history: [Scrobble] = []
    /// The joined plays (sorted by time) and this period's numbers, worked out in the background:
    /// a long Last.fm history is hundreds of thousands of plays.
    @State private var plays: [Play] = []
    @State private var stats: Stats? = nil

    struct Play: Sendable { var time: Int64; var artist: String; var title: String; var album: String; var songId: String?; var fromApp: Bool; var artistKey: String; var songKey: String; var albumKey: String }
    struct Entry: Identifiable, Sendable { var id: String; var name: String; var detail: String; var plays: Int; var appPlays: Int; var songId: String? }
    struct Stats: Sendable { var count: Int; var app: Int; var artists: Int; var seconds: Double; var songs: [Entry]; var topArtists: [Entry]; var albums: [Entry]; var recent: [Play] }

    var body: some View {
        List {
            Section {
                if lastfm.isSignedIn {
                    Picker("Source", selection: $source) { ForEach(Source.allCases) { Text($0.rawValue).tag($0) } }.pickerStyle(.segmented)
                }
                Picker("Period", selection: $period) { ForEach(Period.allCases) { Text($0.rawValue).tag($0) } }.pickerStyle(.segmented)
            }
            .listRowSeparator(.hidden)
            if source == .everything {
                Section {
                    Button {
                        Task {
                            await lastfm.updateHistory()
                            history = await Task.detached(priority: .userInitiated) { LastFmClient.readHistoryFile() }.value
                        }
                    } label: {
                        HStack {
                            VStack(alignment: .leading) {
                                Text(lastfm.historyCount == 0 ? "Import your Last.fm history" : "Update from Last.fm")
                                Text(historyText).font(.footnote).foregroundStyle(.secondary)
                            }
                            Spacer()
                            if lastfm.historyBusy { ProgressView() }
                        }
                    }
                    .disabled(lastfm.historyBusy)
                }
            }
            if stats == nil {
                HStack { Spacer(); ProgressView(); Spacer() }.listRowSeparator(.hidden)
            } else if let st = stats, st.count == 0 {
                Text(source == .app ? "No plays counted yet. A song counts once you've played half of it (or 4 minutes)." : "No plays in this period.")
                    .foregroundStyle(.secondary)
            } else if let st = stats {
                Section {
                    HStack {
                        tile("\(st.count)", "plays")
                        if source == .app {
                            tile(listened(st.seconds), "listened")
                        } else {
                            tile("\((st.app * 100 + st.count / 2) / st.count)%", "in Linked Player")
                        }
                        tile("\(st.artists)", "artists")
                    }
                }
                let songs = st.songs
                if !songs.isEmpty {
                    Section("Top Songs") {
                        ForEach(Array(songs.enumerated()), id: \.element.id) { i, e in
                            row(i + 1, e) { if let s = e.songId.flatMap({ model.song($0) }) { player.play([s]) } else { model.showSnack("That song isn't in your library") } }
                        }
                    }
                }
                let artists = st.topArtists
                Section("Top Artists") {
                    ForEach(Array(artists.enumerated()), id: \.element.id) { i, e in
                        row(i + 1, e, round: true) {
                            if let s = e.songId.flatMap({ model.song($0) }) { ui.libraryPath.append(.artist(s.libraryArtist)) } else { model.showSnack("\(e.name) isn't in your library") }
                        }
                    }
                }
                let albums = st.albums
                if !albums.isEmpty {
                    Section("Top Albums") {
                        ForEach(Array(albums.enumerated()), id: \.element.id) { i, e in
                            row(i + 1, e) {
                                if let s = e.songId.flatMap({ model.song($0) }) { ui.libraryPath.append(.album(s.albumId)) } else { model.showSnack("That album isn't in your library") }
                            }
                        }
                    }
                }
                if source == .everything {
                    Section("Recent Plays") {
                        ForEach(Array(st.recent.enumerated()), id: \.offset) { _, p in
                            HStack(spacing: 12) {
                                ArtworkView(song: p.songId.flatMap { model.song($0) }, size: 40)
                                VStack(alignment: .leading) {
                                    Text(p.title).lineLimit(1)
                                    Text("\(p.artist) · \(agoText(Date(timeIntervalSince1970: Double(p.time))))").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                                Spacer()
                                Text(p.fromApp ? "Linked" : "Elsewhere").font(.caption).foregroundStyle(p.fromApp ? model.accent.color : .secondary)
                            }
                        }
                    }
                }
            }
            Section {
                Text(source == .app
                     ? "Plays on all your devices count here (with server sync on)."
                     : "Everything counts your Last.fm scrobbles from any app or device, plus plays in Linked Player that weren't scrobbled.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Listening Stats")
        .task(id: source) {
            guard source == .everything else { return }
            history = await Task.detached(priority: .userInitiated) { LastFmClient.readHistoryFile() }.value
            if lastfm.historyCount > 0, Date().timeIntervalSince(lastfm.historyUpdated ?? .distantPast) > 3600 {
                await lastfm.updateHistory()
                history = await Task.detached(priority: .userInitiated) { LastFmClient.readHistoryFile() }.value
            }
        }
        // Join again when the plays, the history or the source change; count again per period.
        .task(id: "\(source.rawValue)|\(history.count)|\(model.state.plays.count)|\(model.songs.count)") {
            stats = nil
            plays = await joined()
            stats = await count(from: startOf(period))
        }
        .onChange(of: period) { _, p in
            stats = nil
            Task { stats = await count(from: startOf(p)) }
        }
    }

    /// Counts the plays from [from] on, in the background, in one pass.
    private func count(from: Int64) async -> Stats {
        let all = plays
        let lengths = Dictionary(model.songs.map { ($0.id, $0.duration) }, uniquingKeysWith: { a, _ in a })
        return await Task.detached(priority: .userInitiated) { () -> Stats in
            var lo = 0, hi = all.count
            while lo < hi { let mid = (lo + hi) / 2; if all[mid].time < from { lo = mid + 1 } else { hi = mid } }
            var songs: [String: Counter] = [:], artists: [String: Counter] = [:], albums: [String: Counter] = [:]
            var app = 0
            var seconds = 0.0
            func add(_ d: inout [String: Counter], _ k: String, _ p: Play) {
                var c = d[k] ?? Counter(first: p)
                c.plays += 1
                if p.fromApp { c.app += 1 }
                if c.songId == nil { c.songId = p.songId }
                d[k] = c
            }
            for i in lo..<all.count {
                let p = all[i]
                if p.fromApp { app += 1 }
                if let id = p.songId { seconds += lengths[id] ?? 0 }
                add(&songs, p.songKey, p)
                add(&artists, p.artistKey, p)
                if !p.albumKey.isEmpty { add(&albums, p.albumKey, p) }
            }
            func top(_ d: [String: Counter], _ name: (Play) -> String, _ detail: (Play) -> String) -> [Entry] {
                d.sorted { $0.value.plays > $1.value.plays }.prefix(10).map { item in
                    Entry(id: item.key, name: name(item.value.first), detail: detail(item.value.first), plays: item.value.plays, appPlays: item.value.app, songId: item.value.songId)
                }
            }
            return Stats(count: all.count - lo, app: app, artists: artists.count, seconds: seconds,
                         songs: top(songs, { $0.title }, { $0.artist }), topArtists: top(artists, { $0.artist }, { _ in "" }),
                         albums: top(albums, { $0.album }, { $0.artist }),
                         recent: Array(all[max(lo, all.count - 50)...].reversed()))
        }.value
    }

    struct Counter: Sendable { var first: Play; var plays = 0; var app = 0; var songId: String? = nil }

    private var historyText: String {
        if lastfm.historyBusy { return lastfm.historyStatus ?? "Importing…" }
        if let s = lastfm.historyStatus { return s }
        if lastfm.historyCount == 0 { return "Brings in every scrobble, from any app, so you can see all your listening. A long history takes a few minutes." }
        return "\(lastfm.historyCount) scrobbles · updated \(agoText(lastfm.historyUpdated ?? Date()))"
    }

    /// The plays this view counts, sorted by time: this app's, or (Everything) the Last.fm history
    /// joined with them. Song lookups are taken here; the joining runs in the background.
    private func joined() async -> [Play] {
        let appPlays = model.state.plays.sorted { $0.start < $1.start }
        var bySongId: [String: Song] = [:]
        for p in appPlays where bySongId[p.song] == nil { if let s = model.song(p.song) { bySongId[p.song] = s } }
        let everything = source == .everything
        var byKey: [String: String] = [:]
        if everything {
            for s in model.songs { let k = matchKey(s.artist) + "|" + matchKey(s.title); if byKey[k] == nil { byKey[k] = s.id } }
        }
        let history = self.history
        let songIds = byKey
        let songsById = bySongId
        return await Task.detached(priority: .userInitiated) { () -> [Play] in
            var keys: [String: String] = [:]
            func key(_ s: String) -> String {
                if let k = keys[s] { return k }
                let k = matchKey(s)
                keys[s] = k
                return k
            }
            func play(_ time: Int64, _ artist: String, _ title: String, _ album: String, _ songId: String?, _ fromApp: Bool) -> Play {
                let a = key(artist)
                return Play(time: time, artist: artist, title: title, album: album, songId: songId, fromApp: fromApp,
                            artistKey: a, songKey: a + "|" + key(title), albumKey: album.isEmpty ? "" : a + "|" + key(album))
            }
            func appPlay(_ p: PlayRecord) -> Play? {
                guard let s = songsById[p.song] else { return nil }
                return play(p.start, s.artist, s.title, s.album, s.id, true)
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
            var out: [Play] = []
            out.reserveCapacity(history.count + appPlays.count)
            for h in history {
                out.append(play(h.time, h.artist, h.title, h.album, songIds[key(h.artist) + "|" + key(h.title)], claim(h.time)))
            }
            for (i, p) in appPlays.enumerated() where !used[i] { if let pl = appPlay(p) { out.append(pl) } }
            out.sort { $0.time < $1.time }
            return out
        }.value
    }

    private func row(_ rank: Int, _ e: Entry, round: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Text("\(rank)").foregroundStyle(.secondary).frame(width: 24)
                ArtworkView(song: e.songId.flatMap { model.song($0) }, size: 44, corner: round ? 22 : 6)
                VStack(alignment: .leading) {
                    Text(e.name).lineLimit(1)
                    Text([e.detail.isEmpty ? nil : e.detail, playCount(e.plays), source == .everything && e.appPlays > 0 ? "\(e.appPlays) in Linked Player" : nil]
                        .compactMap { $0 }.joined(separator: " · "))
                        .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
            }
        }
        .buttonStyle(.plain)
    }

    private func tile(_ value: String, _ label: String) -> some View {
        VStack {
            Text(value).font(.title2.bold()).foregroundStyle(model.accent.color).lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }

    private func listened(_ seconds: Double) -> String {
        let m = Int(seconds / 60)
        return m < 60 ? "\(m) min" : "\(m / 60) h \(m % 60) min"
    }

    private func startOf(_ p: Period) -> Int64 {
        if p == .all { return 0 }
        let cal = Calendar.current
        let now = Date()
        let comps = p == .year ? cal.dateComponents([.year], from: now) : cal.dateComponents([.year, .month], from: now)
        return Int64(cal.date(from: comps)?.timeIntervalSince1970 ?? 0)
    }
}
