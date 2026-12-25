import SwiftUI

/// Add Music: search the library and tap to add (✓ when added), like Apple Music's.
struct AddMusicSheet: View {
    let playlistId: String
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    var body: some View {
        NavigationStack {
            let favorites = playlistId == Playlist.favorites
            let inPlaylist = favorites ? model.lists.favoriteIds : Set(model.lists.playlist(playlistId)?.songIds ?? [])
            let search = SearchText(query)
            let results = search.isEmpty ? model.lists.recentlyAdded
                : Array(model.library.songs.lazy.filter { search.finds($0.title, $0.artist, $0.album) }.prefix(200))
            List(results) { song in
                HStack(spacing: 12) {
                    ArtworkView(song: song, size: 44)
                    VStack(alignment: .leading) {
                        Text(song.title).lineLimit(1)
                        Text(song.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Spacer()
                    Button {
                        if favorites {
                            model.lists.toggleFavorite(song)
                        } else if inPlaylist.contains(song.id) {
                            model.lists.removeFromPlaylist(playlistId, [song.id])
                        } else {
                            model.lists.addToPlaylist(playlistId, [song.id])
                        }
                    } label: {
                        Image(systemName: inPlaylist.contains(song.id) ? "checkmark.circle.fill" : "plus.circle")
                            .font(.title2).foregroundStyle(model.settings.accent.color)
                    }
                    .buttonStyle(.plain)
                }
            }
            .listStyle(.plain)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Songs, artists, albums")
            .navigationTitle(search.isEmpty ? "Recently Added" : "Add Music")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}
