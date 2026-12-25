import Charts
import SwiftUI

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
                        StatTile(value: "\(st.count)", label: "plays", big: true)
                        StatTile(value: "\(st.artists)", label: "artists", big: true)
                        StatTile(value: "\(st.songs)", label: "songs", big: true)
                    }
                }
                TopSections(songs: st.topSongs, artists: st.topArtists, albums: st.topAlbums, source: data.source)
            } else {
                LoadingRow()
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
                        StatTile(value: "\(d.count)", label: "plays")
                        StatTile(value: d.first.map { StatsEngine.shortDate($0) } ?? "–", label: "first played")
                        StatTile(value: d.last.map { agoText(Date(timeIntervalSince1970: Double($0))) } ?? "–", label: "last played")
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
                    SectionTitle("Plays Over Time")
                }
                TopSections(songs: d.topSongs, albums: d.topAlbums, source: data.source)
            } else if detail != nil {
                Text("No plays.").foregroundStyle(.secondary)
            } else {
                LoadingRow()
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
        Group {
            switch kind {
            case .song: Button { player.play([song]) } label: { Label("Play", systemImage: "play.fill") }
            case .artist: Button { ui.open(.artist(song.libraryArtist)) } label: { Label("Open in Library", systemImage: "music.microphone") }
            case .album: Button { ui.open(.album(song.albumId)) } label: { Label("Open in Library", systemImage: "square.stack") }
            }
        }
        .buttonStyle(.bordered).padding(.top, 4)
    }
}

/// How many of the plays were in Linked Player vs elsewhere, as a ring.
private struct LinkedShare: View {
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

private struct DotLabel: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 6) { configuration.icon.font(.system(size: 8)); configuration.title.foregroundStyle(.primary) }
    }
}
