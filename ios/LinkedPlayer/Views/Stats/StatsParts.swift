import Charts
import SwiftUI

/// A page in the Stats tab: a song's, an artist's or an album's, or a chart's bar.
enum StatsRoute: Hashable {
    case entity(StatsEngine.Kind, String)
    case period(Int64, Int64, String)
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
            if let a = st.topArtists.first { top("Top artist", a, .artist, playCount(a.plays), corner: 27) }
            if let s = st.topSongs.first { top("Top song", s, .song, "\(s.detail) · \(playCount(s.plays))", corner: 8) }
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            LinearGradient(colors: [model.settings.accent.color, model.settings.accent.color.opacity(0.55)], startPoint: .topLeading, endPoint: .bottomTrailing),
            in: RoundedRectangle(cornerRadius: 22, style: .continuous)
        )
    }

    private func top(_ title: String, _ entry: StatsEntry, _ kind: StatsEngine.Kind, _ detail: String, corner: CGFloat) -> some View {
        NavigationLink(value: StatsRoute.entity(kind, entry.id)) {
            HStack(spacing: 12) {
                ArtworkView(song: entry.songId.flatMap { model.library.song($0) }, size: 54, corner: corner)
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).font(.caption).foregroundStyle(.white.opacity(0.7))
                    Text(entry.name).font(.title3.bold()).foregroundStyle(.white).lineLimit(1)
                    Text(detail).font(.caption).foregroundStyle(.white.opacity(0.7)).lineLimit(1)
                }
                Spacer()
            }
        }
        .buttonStyle(.plain)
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

/// Plays per bar; tap one to pick it (it lights up and shows its number), again to let it go.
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
                        // (See-through materials come out black in a chart.)
                        Text("\(b.plays)").font(.caption.bold()).foregroundStyle(.white)
                            .padding(.horizontal, 6).padding(.vertical, 2)
                            .background(model.settings.accent.color, in: .capsule)
                    }
            }
        }
        // Not `chartXSelection`: it takes every drag, so the page didn't scroll from here.
        .chartGesture { chart in
            SpatialTapGesture().onEnded { tap in
                guard let date = chart.value(atX: tap.location.x, as: Date.self), let bar = buckets.last(where: { $0.start <= date }) else { return }
                selected = bar.start == pick?.start ? nil : bar.start
            }
        }
        .chartYAxis { AxisMarks(position: .leading) }
        .frame(height: 180)
        .padding(.top, 12).padding(.bottom, 6) // the picked bar's number stands above the chart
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
            Note(selected.map { s in "\(days[s.0])s, \(hourText(s.1))–\(hourText((s.1 + 1) % 24)): \(playCount(heat[s.0][s.1]))" } ?? " ")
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
    var songs: [StatsEntry] = []
    var artists: [StatsEntry] = []
    var albums: [StatsEntry] = []
    let source: StatsSource

    var body: some View {
        section("Top Songs", songs, .song)
        section("Top Artists", artists, .artist)
        section("Top Albums", albums, .album)
    }

    @ViewBuilder
    private func section(_ title: String, _ entries: [StatsEntry], _ kind: StatsEngine.Kind) -> some View {
        if !entries.isEmpty {
            Section { StatsEntryRows(entries: entries, kind: kind, source: source) } header: { SectionTitle(title) }
        }
    }
}

struct StatsEntryRows: View {
    let entries: [StatsEntry]
    let kind: StatsEngine.Kind
    let source: StatsSource

    var body: some View {
        ForEach(Array(entries.enumerated()), id: \.element.id) { i, e in StatsEntryRow(rank: i + 1, entry: e, kind: kind, source: source) }
    }
}

private struct StatsEntryRow: View {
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

/// A number and what it counts.
struct StatTile: View {
    let value: String
    let label: String
    var big = false
    @Environment(AppModel.self) private var model

    var body: some View {
        VStack {
            Text(value).font(big ? .title2.bold() : .headline).foregroundStyle(big ? Color.primary : model.settings.accent.color).lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }
}
