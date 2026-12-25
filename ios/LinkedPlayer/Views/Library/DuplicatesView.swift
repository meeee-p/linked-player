import SwiftUI
import LinkedCore

/// Library → Duplicates: songs in the library more than once (same title and artist, within 3
/// seconds; remaster notes don't count). Shared matching: `Duplicates` in LinkedCore.
struct DuplicatesView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @State private var groups: [[Song]]? = nil

    var body: some View {
        List {
            if let groups {
                if groups.isEmpty {
                    Text("No duplicates found. Every song is in your library once.").foregroundStyle(.secondary)
                } else {
                    Section {
                        Note("Songs that are here more than once: the same title and artist, within 3 seconds. Remasters count; live versions and remixes don't.")
                    }
                    ForEach(Array(groups.enumerated()), id: \.offset) { _, songs in
                        Section {
                            ForEach(songs) { song in
                                SongRow(song: song, detail: detail(song)) { player.play([song], startAt: 0) }
                            }
                        }
                    }
                }
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Duplicates")
        .task(id: model.library.songs.count) {
            let songs = model.library.songs
            let items = songs.map { Duplicates.Item(id: $0.id, title: $0.title, artist: $0.artist, album: $0.album, seconds: Int32($0.duration)) }
            groups = Duplicates.shared.find(items: items, toleranceSec: 3).map { $0.ids.compactMap { model.library.songsById[$0] } }
        }
    }

    private func detail(_ s: Song) -> String {
        [s.album, formatTime(s.duration), s.isDevice ? "On this iPhone" : "Server"].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}
