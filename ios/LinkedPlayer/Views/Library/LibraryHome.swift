import SwiftUI

/// The Library tab's pages.
enum Route: Hashable {
    case playlists, artists, albums, songs, favorites, linked, duplicates
    case smart(SmartList), album(String), artist(String), playlist(String)
}

struct LibraryRoot: View {
    @Environment(UIState.self) private var ui

    var body: some View {
        @Bindable var ui = ui
        NavigationStack(path: $ui.libraryPath) {
            LibraryHome()
                .navigationDestination(for: Route.self) { route in
                    switch route {
                    case .playlists: PlaylistsView()
                    case .artists: ArtistsView()
                    case .albums: AlbumsView()
                    case .songs: SongsView()
                    case .favorites: FavoritesPage()
                    case .linked: LinkedView()
                    case .duplicates: DuplicatesView()
                    case .smart(let list): SmartListPage(list: list)
                    case .album(let id): AlbumPage(albumId: id)
                    case .artist(let name): ArtistPage(name: name)
                    case .playlist(let id): PlaylistPage(playlistId: id)
                    }
                }
        }
    }
}

private struct LibraryHome: View {
    @Environment(AppModel.self) private var model
    @State private var naming = false

    var body: some View {
        List {
            if model.library.offline {
                Section {
                    HStack {
                        Image(systemName: "icloud.slash").foregroundStyle(.secondary)
                        Text(model.library.noConnection ? "Offline: no connection, showing songs you have" : "Offline mode: showing songs you have")
                            .font(.subheadline).foregroundStyle(.secondary)
                        Spacer()
                        if model.settings.offline && !model.library.noConnection { Button("Turn Off") { model.settings.offline = false }.font(.subheadline) }
                    }
                }
            }
            Section {
                row("Playlists", "music.note.list", .playlists)
                row("Artists", "music.microphone", .artists)
                row("Albums", "square.stack", .albums)
                row("Songs", "music.note", .songs)
                row("Linked", "link", .linked)
                row("Duplicates", "plus.square.on.square", .duplicates)
            }
            if !model.library.songs.isEmpty {
                Section {
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: 14) {
                            ForEach(recentAlbums) { album in
                                NavigationLink(value: Route.album(album.id)) {
                                    AlbumTile(album: album, size: 150)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.horizontal, 4)
                    }
                    .listRowInsets(EdgeInsets(top: 8, leading: 12, bottom: 8, trailing: 12))
                } header: {
                    Text("Recently Added").font(.title2.bold()).foregroundStyle(.primary).textCase(nil)
                }
            } else if model.server.config == nil && model.library.deviceSongs.isEmpty {
                Section {
                    Text("Connect your music server in the Server tab, or allow access to the music on this iPhone in Settings.")
                        .foregroundStyle(.secondary)
                }
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle("Library")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { naming = true } label: { Image(systemName: "plus") }
            }
        }
        .newPlaylist($naming)
        .refreshable { await model.server.syncAll(quiet: true) }
    }

    private var recentAlbums: [Album] { Array(model.library.playable(model.library.albums).sorted { $0.created > $1.created }.prefix(20)) }

    private func row(_ title: String, _ icon: String, _ route: Route) -> some View {
        NavigationLink(value: route) {
            Label { Text(title).font(.title3) } icon: { Image(systemName: icon).foregroundStyle(model.settings.accent.color) }
                .padding(.vertical, 4)
        }
    }
}
