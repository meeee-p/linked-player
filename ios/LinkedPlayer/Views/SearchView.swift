import SwiftUI

/// Search across artists, albums, songs and playlists.
struct SearchView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui
    @State private var query = ""

    var body: some View {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        List {
            if q.isEmpty {
                Text("Search your library: songs, artists, albums and playlists.").foregroundStyle(.secondary)
            } else {
                let artists = model.library.artists.filter { $0.name.lowercased().contains(q) }.prefix(8)
                let albums = model.library.albums.filter { $0.title.lowercased().contains(q) || $0.artist.lowercased().contains(q) }.prefix(12)
                let songs = Array(model.library.songs.filter { $0.title.lowercased().contains(q) || $0.artist.lowercased().contains(q) }.prefix(60))
                let playlists = model.lists.state.playlists.filter { $0.name.lowercased().contains(q) }
                if !artists.isEmpty {
                    Section("Artists") {
                        ForEach(Array(artists)) { a in
                            Button { open(.artist(a.name)) } label: {
                                HStack(spacing: 12) { ArtworkView(song: a.songs.first, size: 44, corner: 22); Text(a.name) }
                            }.buttonStyle(.plain)
                        }
                    }
                }
                if !albums.isEmpty {
                    Section("Albums") {
                        ForEach(Array(albums)) { a in
                            Button { open(.album(a.id)) } label: {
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
                            Button { open(.playlist(p.id)) } label: {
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

    private func open(_ route: Route) {
        ui.tab = .library
        ui.libraryPath.append(route)
    }
}
