import SwiftUI
import Charts

/// The Stats tab: Listening Stats. "Linked Player" counts plays in this app on every device
/// (server sync); "Everything" joins the whole Last.fm history (any app) with them. A scrobble
/// came from Linked Player when one of its plays started within 5 seconds of it (the same rule as
/// the Android app's CombinedStats). Charts can be touched, and every top song, artist, album or
/// bar opens its own page.

enum StatsRoute: Hashable {
    case entity(StatsEngine.Kind, String)
    case period(Int64, Int64, String)
}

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

struct StatsRoot: View {
    @Environment(UIState.self) private var ui

    var body: some View {
        @Bindable var ui = ui
        NavigationStack(path: $ui.statsPath) {
            StatsView()
                .navigationDestination(for: StatsRoute.self) { route in
                    switch route {
                    case .entity(let kind, let key): EntityStatsView(kind: kind, key: key)
                    case .period(let from, let to, let label): PeriodStatsView(from: from, to: to, label: label)
                    }
                }
        }
    }
}

struct StatsView: View {
    @Environment(AppModel.self) private var model
    @Environment(LastFmClient.self) private var lastfm
    @State private var data = StatsData.shared
    @State private var period: StatsPeriod = .month
    @State private var summary: StatsSummary? = nil
    @State private var selected: Date? = nil
    @State private var heatCell: (Int, Int)? = nil

    var body: some View {
        @Bindable var data = data
        List {
            Section {
                if lastfm.isSignedIn {
                    Picker("Source", selection: $data.source) { ForEach(StatsSource.allCases) { Text($0.rawValue).tag($0) } }.pickerStyle(.segmented)
                }
                Picker("Period", selection: $period) { ForEach(StatsPeriod.allCases) { Text($0.rawValue).tag($0) } }.pickerStyle(.segmented)
            }
            .listRowSeparator(.hidden)
            .listRowBackground(Color.clear)

            if data.source == .everything && lastfm.history.count == 0 {
                // Everything without the Last.fm history would only repeat Linked Player's numbers.
                Section {
                    Text(lastfm.history.busy ? "Bringing in your Last.fm history… \(lastfm.history.status ?? "")"
                         : "Your Last.fm history isn't on this iPhone yet. Import it below to see all your listening here.")
                        .foregroundStyle(.secondary)
                }
            } else if let st = summary, data.ready {
                if st.count == 0 {
                    Section {
                        Text(data.source == .app ? "No plays counted yet. A song counts once you've played half of it (or 4 minutes)." : "No plays in this period.")
                            .foregroundStyle(.secondary)
                    }
                } else {
                    Section { RecapCard(summary: st, title: recapTitle, source: data.source) }
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                    Section {
                        PlaysChart(buckets: st.buckets, unit: st.unit, selected: $selected)
                        if let b = selectedBucket(st) {
                            NavigationLink(value: StatsRoute.period(Int64(b.start.timeIntervalSince1970), Int64(b.end.timeIntervalSince1970), bucketLabel(b, st.unit))) {
                                HStack {
                                    VStack(alignment: .leading) {
                                        Text(bucketLabel(b, st.unit)).font(.headline)
                                        Text(playCount(b.plays)).font(.subheadline).foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    Text("See top").font(.subheadline).foregroundStyle(model.settings.accent.color)
                                }
                            }
                        }
                    } header: {
                        Text("Plays").font(.title3.bold()).foregroundStyle(.primary).textCase(nil)
                    } footer: {
                        Text("Drag across the chart to see each bar; tap one to see its top songs.")
                    }
                    TopSections(summary: st, source: data.source)
                    Section {
                        HeatMap(heat: st.heat, selected: $heatCell)
                        HStack {
                            habit(st.busiestDay.map { $0.formatted(date: .abbreviated, time: .omitted) } ?? "–", "busiest day", st.busiestDayPlays > 0 ? playCount(st.busiestDayPlays) : nil)
                            habit("\(data.streaks.current)", "day streak now", nil)
                            habit("\(data.streaks.longest)", "longest streak", data.streaks.longestEnd.map { "ended " + $0.formatted(date: .abbreviated, time: .omitted) })
                        }
                    } header: {
                        Text("Listening Habits").font(.title3.bold()).foregroundStyle(.primary).textCase(nil)
                    } footer: {
                        Text("When you listen, by weekday and hour. Tap a square for its count. Streaks are days in a row with at least one play.")
                    }
                    if !st.discoveries.isEmpty {
                        Section {
                            ForEach(Array(st.discoveries.enumerated()), id: \.element.id) { i, e in
                                StatsEntryRow(rank: i + 1, entry: e, kind: .artist, source: data.source)
                            }
                        } header: {
                            Text("New to You").font(.title3.bold()).foregroundStyle(.primary).textCase(nil)
                        } footer: {
                            Text("Artists you played for the first time \(period == .month ? "this month" : "this year").")
                        }
                    }
                    if !data.yearAgo.isEmpty {
                        Section {
                            ForEach(Array(data.yearAgo.prefix(15).enumerated()), id: \.offset) { _, p in
                                PlayRow(play: p, showSource: data.source == .everything, showTime: false)
                            }
                        } header: {
                            Text("One Year Ago Today").font(.title3.bold()).foregroundStyle(.primary).textCase(nil)
                        }
                    }
                    if data.source == .everything {
                        Section {
                            ForEach(Array(st.recent.prefix(25).enumerated()), id: \.offset) { _, p in
                                PlayRow(play: p, showSource: true, showTime: true)
                            }
                        } header: {
                            Text("Recent Plays").font(.title3.bold()).foregroundStyle(.primary).textCase(nil)
                        }
                    }
                }
            } else {
                HStack { Spacer(); ProgressView(); Spacer() }.listRowBackground(Color.clear)
            }

            lastFmSection
        }
        .listStyle(.insetGrouped)
        .navigationTitle("Listening Stats")
        .task(id: lastfm.isSignedIn) {
            // Signed in but no Last.fm history on this iPhone yet: bring it in by itself, once per
            // run (from the server when another device already imported it).
            if lastfm.isSignedIn && lastfm.history.count == 0 && !lastfm.history.busy && !lastfm.history.importTried {
                lastfm.history.importTried = true
                DebugLog.info("lastfm", "No Last.fm history on this iPhone yet: bringing it in for Stats")
                await lastfm.history.update()
                if data.source == .everything { await data.loadHistory() }
            }
        }
        .task(id: data.source) {
            if data.source == .everything {
                await data.loadHistory()
                if lastfm.history.count > 0, Date().timeIntervalSince(lastfm.history.updated ?? .distantPast) > 3600 {
                    await lastfm.history.update()
                    await data.loadHistory()
                }
            }
        }
        .task(id: "\(data.source.rawValue)|\(data.history.count)|\(model.lists.state.plays.count)|\(model.library.songs.count)") {
            await data.refresh(model)
            await recount()
        }
        .onChange(of: period) { _, _ in selected = nil; Task { await recount() } }
        .onChange(of: lastfm.isSignedIn) { _, on in if !on { data.source = .app } }
    }

    /// Bring in or update the Last.fm history; greyed out until signed in (in Settings).
    private var lastFmSection: some View {
        Section {
            Button {
                Task {
                    await lastfm.history.update()
                    await data.loadHistory()
                    data.source = .everything
                }
            } label: {
                HStack {
                    VStack(alignment: .leading) {
                        Text(lastfm.history.count == 0 ? "Import your Last.fm history" : "Update from Last.fm")
                        Text(historyText).font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer()
                    if lastfm.history.busy { ProgressView() }
                }
            }
            .disabled(!lastfm.isSignedIn || lastfm.history.busy)
        } header: {
            Text("Last.fm")
        } footer: {
            if !lastfm.isSignedIn { Text("Sign in to Last.fm in Settings to bring in your listening from other apps and devices.") }
        }
    }

    private var historyText: String {
        if !lastfm.isSignedIn { return "Not signed in" }
        if lastfm.history.busy { return lastfm.history.status ?? "Importing…" }
        if let s = lastfm.history.status { return s }
        if lastfm.history.count == 0 { return "Brings in every scrobble, from any app, so you can see all your listening. A long history takes a few minutes (once for all your devices)." }
        return "\(lastfm.history.count) scrobbles · updated \(agoText(lastfm.history.updated ?? Date())) · checks daily"
    }

    private var recapTitle: String {
        let now = Date()
        switch period {
        case .month: return now.formatted(.dateTime.month(.wide).year())
        case .year: return now.formatted(.dateTime.year())
        case .all: return "All Time"
        }
    }

    private func recount() async {
        let plays = data.plays
        let from = startOf(period)
        summary = await Task.detached(priority: .userInitiated) { StatsEngine.summary(plays, from: from) }.value
    }

    private func selectedBucket(_ st: StatsSummary) -> StatsBucket? {
        guard let d = selected else { return nil }
        return st.buckets.last { $0.start <= d }
    }

    private func habit(_ value: String, _ label: String, _ detail: String?) -> some View {
        VStack(spacing: 2) {
            Text(value).font(.headline).foregroundStyle(model.settings.accent.color).lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.caption).foregroundStyle(.secondary)
            if let detail { Text(detail).font(.caption2).foregroundStyle(.tertiary).lineLimit(1).minimumScaleFactor(0.7) }
        }
        .frame(maxWidth: .infinity)
    }

    private func startOf(_ p: StatsPeriod) -> Int64 {
        if p == .all { return 0 }
        let cal = Calendar.current
        let now = Date()
        let comps = p == .year ? cal.dateComponents([.year], from: now) : cal.dateComponents([.year, .month], from: now)
        return Int64(cal.date(from: comps)?.timeIntervalSince1970 ?? 0)
    }
}

/// "Tue 12 Mar", "Week of 4 Mar", "March 2026", "2026".
func bucketLabel(_ b: StatsBucket, _ unit: StatsUnit) -> String {
    switch unit {
    case .day: return b.start.formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated))
    case .week: return "Week of " + b.start.formatted(.dateTime.day().month(.abbreviated))
    case .month: return b.start.formatted(.dateTime.month(.wide).year())
    case .year: return b.start.formatted(.dateTime.year())
    }
}

/// The period at a glance, like a year-in-review card: plays, time or share, artists, the top
/// artist and song.
struct RecapCard: View {
    let summary: StatsSummary
    let title: String
    let source: StatsSource
    @Environment(AppModel.self) private var model

    var body: some View {
        let st = summary
        VStack(alignment: .leading, spacing: 14) {
            Text(title).font(.headline).foregroundStyle(.white.opacity(0.85))
            HStack(alignment: .firstTextBaseline) {
                stat("\(st.count)", "plays")
                if source == .app || st.seconds > 0 {
                    stat(listened(st.seconds), source == .app ? "listened" : "in your library")
                }
                if source == .everything {
                    stat("\((st.app * 100 + st.count / 2) / max(st.count, 1))%", "in Linked Player")
                } else {
                    stat("\(st.artists)", "artists")
                }
            }
            if let a = st.topArtists.first {
                NavigationLink(value: StatsRoute.entity(.artist, a.id)) {
                    HStack(spacing: 12) {
                        ArtworkView(song: a.songId.flatMap { model.library.song($0) }, size: 54, corner: 27)
                        VStack(alignment: .leading, spacing: 1) {
                            Text("Top artist").font(.caption).foregroundStyle(.white.opacity(0.7))
                            Text(a.name).font(.title3.bold()).foregroundStyle(.white).lineLimit(1)
                            Text(playCount(a.plays)).font(.caption).foregroundStyle(.white.opacity(0.7))
                        }
                        Spacer()
                    }
                }
                .buttonStyle(.plain)
            }
            if let s = st.topSongs.first {
                NavigationLink(value: StatsRoute.entity(.song, s.id)) {
                    HStack(spacing: 12) {
                        ArtworkView(song: s.songId.flatMap { model.library.song($0) }, size: 54, corner: 8)
                        VStack(alignment: .leading, spacing: 1) {
                            Text("Top song").font(.caption).foregroundStyle(.white.opacity(0.7))
                            Text(s.name).font(.title3.bold()).foregroundStyle(.white).lineLimit(1)
                            Text("\(s.detail) · \(playCount(s.plays))").font(.caption).foregroundStyle(.white.opacity(0.7)).lineLimit(1)
                        }
                        Spacer()
                    }
                }
                .buttonStyle(.plain)
            }
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            LinearGradient(colors: [model.settings.accent.color, model.settings.accent.color.opacity(0.55)], startPoint: .topLeading, endPoint: .bottomTrailing),
            in: RoundedRectangle(cornerRadius: 22, style: .continuous)
        )
    }

    private func stat(_ value: String, _ label: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(value).font(.title.bold()).foregroundStyle(.white).lineLimit(1).minimumScaleFactor(0.5)
            Text(label).font(.caption).foregroundStyle(.white.opacity(0.75))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

func listened(_ seconds: Double) -> String {
    let m = Int(seconds / 60)
    if m < 60 { return "\(m) min" }
    let h = m / 60
    return h < 100 ? "\(h) h \(m % 60) m" : "\(h) h"
}

/// Plays per bar; drag to pick one (it lights up and shows its number).
struct PlaysChart: View {
    let buckets: [StatsBucket]
    let unit: StatsUnit
    @Binding var selected: Date?
    @Environment(AppModel.self) private var model

    var body: some View {
        let pick = selected.flatMap { d in buckets.last { $0.start <= d } }
        Chart(buckets) { b in
            BarMark(x: .value("When", b.start, unit: unit.component), y: .value("Plays", b.plays))
                .foregroundStyle(pick == nil || pick?.start == b.start ? model.settings.accent.color : model.settings.accent.color.opacity(0.3))
                .cornerRadius(2)
            if let pick, pick.start == b.start {
                RuleMark(x: .value("When", b.start, unit: unit.component))
                    .foregroundStyle(.clear)
                    .annotation(position: .top, overflowResolution: .init(x: .fit(to: .chart), y: .disabled)) {
                        Text("\(b.plays)").font(.caption.bold())
                            .padding(.horizontal, 6).padding(.vertical, 2)
                            .background(.thinMaterial, in: Capsule())
                    }
            }
        }
        .chartXSelection(value: $selected)
        .chartYAxis { AxisMarks(position: .leading) }
        .frame(height: 180)
        .padding(.vertical, 6)
        .sensoryFeedback(.selection, trigger: pick?.start)
    }
}

/// Weekday × hour squares, darker for more plays. Tap one for its number.
struct HeatMap: View {
    let heat: [[Int]]
    @Binding var selected: (Int, Int)?
    @Environment(AppModel.self) private var model
    private let days = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]

    var body: some View {
        let most = max(1, heat.flatMap { $0 }.max() ?? 1)
        VStack(alignment: .leading, spacing: 3) {
            ForEach(0..<7, id: \.self) { d in
                HStack(spacing: 2) {
                    Text(days[d]).font(.system(size: 9)).foregroundStyle(.secondary).frame(width: 26, alignment: .leading)
                    ForEach(0..<24, id: \.self) { h in
                        let n = heat[d][h]
                        RoundedRectangle(cornerRadius: 2)
                            .fill(n == 0 ? Color.secondary.opacity(0.12) : model.settings.accent.color.opacity(0.18 + 0.82 * Double(n) / Double(most)))
                            .aspectRatio(1, contentMode: .fit)
                            .overlay {
                                if let s = selected, s.0 == d, s.1 == h { RoundedRectangle(cornerRadius: 2).stroke(.primary, lineWidth: 1.5) }
                            }
                            .onTapGesture { selected = (d, h); Haptics.tap() }
                    }
                }
            }
            HStack {
                Text("").frame(width: 26)
                ForEach([0, 6, 12, 18], id: \.self) { h in
                    Text(hourText(h)).font(.system(size: 9)).foregroundStyle(.secondary)
                    if h != 18 { Spacer() }
                }
                Spacer()
            }
            Text(selected.map { s in "\(days[s.0])s, \(hourText(s.1))–\(hourText((s.1 + 1) % 24)): \(playCount(heat[s.0][s.1]))" } ?? " ")
                .font(.footnote).foregroundStyle(.secondary)
                .padding(.top, 4)
        }
        .padding(.vertical, 6)
    }

    private func hourText(_ h: Int) -> String {
        var c = DateComponents()
        c.hour = h
        let d = Calendar.current.date(from: c) ?? Date()
        return d.formatted(.dateTime.hour())
    }
}

/// Top Songs, Artists and Albums; each opens its own page.
struct TopSections: View {
    let summary: StatsSummary
    let source: StatsSource

    var body: some View {
        if !summary.topSongs.isEmpty {
            Section {
                ForEach(Array(summary.topSongs.enumerated()), id: \.element.id) { i, e in StatsEntryRow(rank: i + 1, entry: e, kind: .song, source: source) }
            } header: { Text("Top Songs").font(.title3.bold()).foregroundStyle(.primary).textCase(nil) }
        }
        if !summary.topArtists.isEmpty {
            Section {
                ForEach(Array(summary.topArtists.enumerated()), id: \.element.id) { i, e in StatsEntryRow(rank: i + 1, entry: e, kind: .artist, source: source) }
            } header: { Text("Top Artists").font(.title3.bold()).foregroundStyle(.primary).textCase(nil) }
        }
        if !summary.topAlbums.isEmpty {
            Section {
                ForEach(Array(summary.topAlbums.enumerated()), id: \.element.id) { i, e in StatsEntryRow(rank: i + 1, entry: e, kind: .album, source: source) }
            } header: { Text("Top Albums").font(.title3.bold()).foregroundStyle(.primary).textCase(nil) }
        }
    }
}

struct StatsEntryRow: View {
    let rank: Int
    let entry: StatsEntry
    let kind: StatsEngine.Kind
    let source: StatsSource
    @Environment(AppModel.self) private var model

    var body: some View {
        NavigationLink(value: StatsRoute.entity(kind, entry.id)) {
            HStack(spacing: 12) {
                Text("\(rank)").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary).frame(width: 22)
                ArtworkView(song: entry.songId.flatMap { model.library.song($0) }, size: 44, corner: kind == .artist ? 22 : 6)
                VStack(alignment: .leading) {
                    Text(entry.name).lineLimit(1)
                    Text([entry.detail.isEmpty ? nil : entry.detail, playCount(entry.plays), source == .everything && entry.appPlays > 0 ? "\(entry.appPlays) in Linked Player" : nil]
                        .compactMap { $0 }.joined(separator: " · "))
                        .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
            }
        }
    }
}

struct PlayRow: View {
    let play: StatsPlay
    var showSource: Bool
    var showTime: Bool
    @Environment(AppModel.self) private var model

    var body: some View {
        HStack(spacing: 12) {
            ArtworkView(song: play.songId.flatMap { model.library.song($0) }, size: 40)
            VStack(alignment: .leading) {
                Text(play.title).lineLimit(1)
                Text(showTime ? "\(play.artist) · \(agoText(Date(timeIntervalSince1970: Double(play.time))))" : play.artist)
                    .font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer()
            if showSource {
                Text(play.fromApp ? "Linked" : "Elsewhere").font(.caption).foregroundStyle(play.fromApp ? model.settings.accent.color : .secondary)
            }
        }
    }
}

/// One bar's period (a day, week, month or year): its numbers and top lists.
struct PeriodStatsView: View {
    let from: Int64
    let to: Int64
    let label: String
    @State private var data = StatsData.shared
    @State private var summary: StatsSummary? = nil

    var body: some View {
        List {
            if let st = summary {
                Section {
                    HStack {
                        tile("\(st.count)", "plays")
                        tile("\(st.artists)", "artists")
                        tile("\(st.songs)", "songs")
                    }
                }
                TopSections(summary: st, source: data.source)
            } else {
                HStack { Spacer(); ProgressView(); Spacer() }
            }
        }
        .navigationTitle(label)
        .navigationBarTitleDisplayMode(.inline)
        .task {
            let plays = data.plays
            let (f, t) = (from, to)
            summary = await Task.detached(priority: .userInitiated) { StatsEngine.summary(plays, from: f, to: t, unit: .day, topCount: 25) }.value
        }
    }

    private func tile(_ value: String, _ label: String) -> some View {
        VStack {
            Text(value).font(.title2.bold()).lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }
}

/// A song, artist or album: plays over time (touchable), first and last play, how much came from
/// Linked Player, and its top songs (and albums).
struct EntityStatsView: View {
    let kind: StatsEngine.Kind
    let key: String
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui
    @State private var data = StatsData.shared
    @State private var detail: StatsDetail? = nil
    @State private var selected: Date? = nil

    var body: some View {
        List {
            if let d = detail, d.count > 0 {
                let song = d.songId.flatMap { model.library.song($0) }
                Section {
                    VStack(spacing: 8) {
                        ArtworkView(song: song, size: 150, corner: kind == .artist ? 75 : 12).shadow(radius: 10, y: 5)
                        Text(d.name).font(.title2.bold()).multilineTextAlignment(.center)
                        if !d.detail.isEmpty { Text(d.detail).font(.title3).foregroundStyle(.secondary).multilineTextAlignment(.center) }
                        if let song { libraryButton(song) }
                    }
                    .frame(maxWidth: .infinity)
                }
                .listRowBackground(Color.clear)
                Section {
                    HStack {
                        tile("\(d.count)", "plays")
                        tile(d.first.map { StatsEngine.shortDate($0) } ?? "–", "first played")
                        tile(d.last.map { agoText(Date(timeIntervalSince1970: Double($0))) } ?? "–", "last played")
                    }
                    if data.source == .everything {
                        LinkedShare(app: d.app, total: d.count)
                    }
                }
                Section {
                    PlaysChart(buckets: d.buckets, unit: d.unit, selected: $selected)
                    if let b = selected.flatMap({ s in d.buckets.last { $0.start <= s } }) {
                        Text("\(bucketLabel(b, d.unit)): \(playCount(b.plays))").font(.subheadline).foregroundStyle(.secondary)
                    }
                } header: {
                    Text("Plays Over Time").font(.title3.bold()).foregroundStyle(.primary).textCase(nil)
                }
                if !d.topSongs.isEmpty {
                    Section {
                        ForEach(Array(d.topSongs.enumerated()), id: \.element.id) { i, e in StatsEntryRow(rank: i + 1, entry: e, kind: .song, source: data.source) }
                    } header: { Text("Top Songs").font(.title3.bold()).foregroundStyle(.primary).textCase(nil) }
                }
                if !d.topAlbums.isEmpty {
                    Section {
                        ForEach(Array(d.topAlbums.enumerated()), id: \.element.id) { i, e in StatsEntryRow(rank: i + 1, entry: e, kind: .album, source: data.source) }
                    } header: { Text("Top Albums").font(.title3.bold()).foregroundStyle(.primary).textCase(nil) }
                }
            } else if detail != nil {
                Text("No plays.").foregroundStyle(.secondary)
            } else {
                HStack { Spacer(); ProgressView(); Spacer() }
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .task {
            let plays = data.plays
            let (k, key) = (kind, key)
            detail = await Task.detached(priority: .userInitiated) { StatsEngine.detail(plays, kind: k, key: key) }.value
        }
    }

    /// Play the song, or open the artist or album in the Library.
    @ViewBuilder
    private func libraryButton(_ song: Song) -> some View {
        switch kind {
        case .song:
            Button { player.play([song]) } label: { Label("Play", systemImage: "play.fill") }
                .buttonStyle(.bordered).padding(.top, 4)
        case .artist:
            Button { open(.artist(song.libraryArtist)) } label: { Label("Open in Library", systemImage: "music.microphone") }
                .buttonStyle(.bordered).padding(.top, 4)
        case .album:
            Button { open(.album(song.albumId)) } label: { Label("Open in Library", systemImage: "square.stack") }
                .buttonStyle(.bordered).padding(.top, 4)
        }
    }

    private func open(_ route: Route) {
        ui.tab = .library
        ui.libraryPath.append(route)
    }

    private func tile(_ value: String, _ label: String) -> some View {
        VStack {
            Text(value).font(.headline).foregroundStyle(model.settings.accent.color).lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }
}

/// How many of the plays were in Linked Player vs elsewhere, as a ring.
struct LinkedShare: View {
    let app: Int
    let total: Int
    @Environment(AppModel.self) private var model

    var body: some View {
        HStack(spacing: 16) {
            Chart {
                SectorMark(angle: .value("Plays", app), innerRadius: .ratio(0.62)).foregroundStyle(model.settings.accent.color)
                SectorMark(angle: .value("Plays", max(0, total - app)), innerRadius: .ratio(0.62)).foregroundStyle(Color.secondary.opacity(0.3))
            }
            .frame(width: 70, height: 70)
            VStack(alignment: .leading, spacing: 4) {
                Label("\(app) in Linked Player", systemImage: "circle.fill").foregroundStyle(model.settings.accent.color).font(.subheadline)
                Label("\(total - app) elsewhere", systemImage: "circle.fill").foregroundStyle(.secondary).font(.subheadline)
            }
            .labelStyle(DotLabel())
        }
        .padding(.vertical, 4)
    }
}

struct DotLabel: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 6) { configuration.icon.font(.system(size: 8)); configuration.title.foregroundStyle(.primary) }
    }
}
