import SwiftUI

/// The Stats tab: Listening Stats. "Linked Player" counts plays in this app on every device
/// (server sync); "Everything" joins the whole Last.fm history (any app) with them. Charts can be
/// touched, and every top song, artist, album or bar opens its own page.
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

private struct StatsView: View {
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
                        SectionTitle("Plays")
                    } footer: {
                        Text("Drag across the chart to see each bar; tap one to see its top songs.")
                    }
                    TopSections(songs: st.topSongs, artists: st.topArtists, albums: st.topAlbums, source: data.source)
                    Section {
                        HeatMap(heat: st.heat, selected: $heatCell)
                        HStack {
                            habit(st.busiestDay.map { $0.formatted(date: .abbreviated, time: .omitted) } ?? "–", "busiest day", st.busiestDayPlays > 0 ? playCount(st.busiestDayPlays) : nil)
                            habit("\(data.streaks.current)", "day streak now", nil)
                            habit("\(data.streaks.longest)", "longest streak", data.streaks.longestEnd.map { "ended " + $0.formatted(date: .abbreviated, time: .omitted) })
                        }
                    } header: {
                        SectionTitle("Listening Habits")
                    } footer: {
                        Text("When you listen, by weekday and hour. Tap a square for its count. Streaks are days in a row with at least one play.")
                    }
                    if !st.discoveries.isEmpty {
                        Section {
                            StatsEntryRows(entries: st.discoveries, kind: .artist, source: data.source)
                        } header: {
                            SectionTitle("New to You")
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
                            SectionTitle("One Year Ago Today")
                        }
                    }
                    if data.source == .everything {
                        Section {
                            ForEach(Array(st.recent.prefix(25).enumerated()), id: \.offset) { _, p in
                                PlayRow(play: p, showSource: true, showTime: true)
                            }
                        } header: {
                            SectionTitle("Recent Plays")
                        }
                    }
                }
            } else {
                LoadingRow().listRowBackground(Color.clear)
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
            BusyButton(busy: lastfm.history.busy) {
                Task {
                    await lastfm.history.update()
                    await data.loadHistory()
                    data.source = .everything
                }
            } label: {
                VStack(alignment: .leading) {
                    Text(lastfm.history.count == 0 ? "Import your Last.fm history" : "Update from Last.fm")
                    Note(historyText)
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
