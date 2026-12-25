import SwiftUI

/// Search across artists, albums, songs and playlists.
struct SearchView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui
    @State private var query = ""

    var body: some View {
        let search = SearchText(query)
        List {
            if search.isEmpty {
                Text("Search your library: songs, artists, albums and playlists.").foregroundStyle(.secondary)
            } else {
                let artists = Array(model.library.artists.lazy.filter { search.finds($0.name) }.prefix(8))
                let albums = Array(model.library.albums.lazy.filter { search.finds($0.title, $0.artist) }.prefix(12))
                let songs = Array(model.library.songs.lazy.filter { search.finds($0.title, $0.artist) }.prefix(60))
                let playlists = model.lists.state.playlists.filter { search.finds($0.name) }
                if !artists.isEmpty {
                    Section("Artists") {
                        ForEach(artists) { a in
                            Button { ui.open(.artist(a.name)) } label: {
                                HStack(spacing: 12) { ArtworkView(song: a.songs.first, size: 44, corner: 22); Text(a.name) }
                            }.buttonStyle(.plain)
                        }
                    }
                }
                if !albums.isEmpty {
                    Section("Albums") {
                        ForEach(albums) { a in
                            Button { ui.open(.album(a.id)) } label: {
                                HStack(spacing: 12) {
                                    ArtworkView(song: a.songs.first, size: 44)
                                    VStack(alignment: .leading) { Text(a.title).lineLimit(1); Text(a.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1) }
                                }
                            }.buttonStyle(.plain)
                        }
                    }
                }
                if !playlists.isEmpty {
                    Section("Playlists") {
                        ForEach(playlists) { p in
                            Button { ui.open(.playlist(p.id)) } label: {
                                HStack(spacing: 12) { PlaylistArtView(playlist: p, size: 44); Text(p.name) }
                            }.buttonStyle(.plain)
                        }
                    }
                }
                if !songs.isEmpty {
                    Section("Songs") {
                        ForEach(Array(songs.enumerated()), id: \.element.id) { i, s in
                            SongRow(song: s, grouped: true, around: neighbors(songs, i)) { player.play(songs, startAt: i) }
                        }
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle("Search")
        .searchable(text: $query, prompt: "Songs, artists, albums")
    }
}
