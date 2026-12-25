import SwiftUI

/// The lists that fill themselves (in Playlists).
enum SmartList: String, CaseIterable, Identifiable {
    case added = "Recently Added", most = "Most Played", recent = "Recently Played", never = "Never Played"
    var id: String { rawValue }

    var icon: String {
        switch self {
        case .added: "clock"
        case .most: "flame"
        case .recent: "play.circle"
        case .never: "moon.zzz"
        }
    }

    @MainActor
    func songs(_ lists: UserLists) -> [Song] {
        switch self {
        case .added: lists.recentlyAdded
        case .most: Array(lists.mostPlayed.prefix(100))
        case .recent: Array(lists.recentlyPlayed.prefix(100))
        case .never: lists.neverPlayed
        }
    }
}

struct SmartListPage: View {
    let list: SmartList
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player

    var body: some View {
        let songs = list.songs(model.lists)
        List {
            PlayShuffleButtons(songs: songs).listRowSeparator(.hidden)
            ForEach(Array(songs.enumerated()), id: \.element.id) { i, song in
                SongRow(song: song, detail: list == .most ? playCount(model.lists.playCount(song)) : nil, around: neighbors(songs, i)) { player.play(songs, startAt: i) }
            }
            if songs.isEmpty {
                Text("Nothing here yet.").foregroundStyle(.secondary)
            }
        }
        .listStyle(.plain)
        .navigationTitle(list.rawValue)
    }
}
