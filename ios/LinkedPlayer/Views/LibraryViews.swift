import SwiftUI

/// The Library tab's pages.
enum Route: Hashable {
    case playlists, artists, albums, songs, genres, favorites, linked, stats
    case recentlyAdded, mostPlayed, recentlyPlayed, neverPlayed
    case album(String), artist(String), playlist(String), genre(String)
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
                    case .genres: GenresView()
                    case .favorites: SmartListView(kind: .favorites)
                    case .linked: LinkedView()
                    case .stats: StatsView()
                    case .recentlyAdded: SmartListView(kind: .recentlyAdded)
                    case .mostPlayed: SmartListView(kind: .mostPlayed)
                    case .recentlyPlayed: SmartListView(kind: .recentlyPlayed)
                    case .neverPlayed: SmartListView(kind: .neverPlayed)
                    case .album(let id): AlbumDetailView(albumId: id)
                    case .artist(let name): ArtistDetailView(name: name)
                    case .playlist(let id): PlaylistDetailView(playlistId: id)
                    case .genre(let name): GenreView(name: name)
                    }
                }
        }
    }
}

struct LibraryHome: View {
    @Environment(AppModel.self) private var model
    @State private var newPlaylist = false
    @State private var newName = ""

    var body: some View {
        List {
            Section {
                row("Playlists", "music.note.list", .playlists)
                row("Artists", "music.microphone", .artists)
                row("Albums", "square.stack", .albums)
                row("Songs", "music.note", .songs)
                row("Genres", "guitars", .genres)
                row("Favorite Songs", "star", .favorites)
                row("Linked", "link", .linked)
                row("Listening Stats", "chart.bar", .stats)
            }
            if !model.songs.isEmpty {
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
            } else if model.server == nil && model.deviceSongs.isEmpty {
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
                Button { newPlaylist = true } label: { Image(systemName: "plus") }
            }
        }
        .alert("New Playlist", isPresented: $newPlaylist) {
            TextField("Name", text: $newName)
            Button("Create") { model.createPlaylist(name: newName); newName = "" }
            Button("Cancel", role: .cancel) { newName = "" }
        }
        .refreshable { await model.syncLibrary(quiet: true); await SyncEngine.shared.sync(model) }
    }

    private var recentAlbums: [Album] { Array(model.albums.sorted { $0.created > $1.created }.prefix(20)) }

    private func row(_ title: String, _ icon: String, _ route: Route) -> some View {
        NavigationLink(value: route) {
            Label { Text(title).font(.title3) } icon: { Image(systemName: icon).foregroundStyle(model.accent.color) }
                .padding(.vertical, 4)
        }
    }
}

struct AlbumTile: View {
    let album: Album
    var size: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            ArtworkView(song: album.songs.first, size: size, corner: 8)
            Text(album.title).font(.subheadline.weight(.medium)).lineLimit(1)
            Text(album.artist).font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
        .frame(width: size)
    }
}

/// Play and Shuffle, side by side, as in Apple Music.
struct PlayShuffleButtons: View {
    let songs: [Song]
    var playlistId: String? = nil
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model

    var body: some View {
        HStack(spacing: 14) {
            Button { player.play(songs, playlistId: playlistId) } label: {
                Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity)
            }
            Button { player.shufflePlay(songs, playlistId: playlistId) } label: {
                Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity)
            }
            .contextMenu {
                Button("Shuffle") { player.shufflePlay(songs, smart: false, playlistId: playlistId) }
                Button("Smart Shuffle (artists spread out)") { player.shufflePlay(songs, smart: true, playlistId: playlistId) }
            }
        }
        .buttonStyle(.bordered)
        .controlSize(.large)
        .font(.headline)
        .disabled(songs.isEmpty)
    }
}

// MARK: Songs

/// Where songs come from, for the Songs filter.
enum SongWhere: String, CaseIterable, Identifiable {
    case everything = "Everything", device = "On This iPhone", streaming = "Streaming Only"
    var id: String { rawValue }
}

struct SongsView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @State private var selection = Set<String>()
    @State private var editing = false
    @State private var favoritesOnly = false
    @State private var place: SongWhere = .everything

    var body: some View {
        @Bindable var model = model
        let base = favoritesOnly ? model.sortSongs(model.favoriteSongs, model.songSort) : model.sortedSongs(model.songSort)
        let list: [Song] = {
            switch place {
            case .everything: return base
            case .device: return base.filter(\.isDevice)
            case .streaming: return base.filter { !$0.isDevice }
            }
        }()
        let letterOf: (Song) -> String = { model.songSort == .title ? indexLetter($0.title) : indexLetter($0.libraryArtist) }
        let showIndex = model.songSort != .recent && !editing && list.count > 30
        let firstOfLetter: [String: String] = showIndex ? Dictionary(list.map { (letterOf($0), $0.id) }, uniquingKeysWith: { a, _ in a }) : [:]
        ScrollViewReader { proxy in
            List(selection: $selection) {
                if !editing {
                    PlayShuffleButtons(songs: list).listRowSeparator(.hidden)
                }
                ForEach(Array(list.enumerated()), id: \.element.id) { i, song in
                    SongRow(song: song) { player.play(list, startAt: i) }
                        .tag(song.id)
                        .id(song.id)
                }
            }
            .listStyle(.plain)
            .overlay(alignment: .trailing) {
                if showIndex {
                    let letters = firstOfLetter.keys.sorted { ($0 == "#" ? "ZZ" : $0) < ($1 == "#" ? "ZZ" : $1) }
                    AlphabetBar(letters: letters) { l in
                        if let id = firstOfLetter[l] { proxy.scrollTo(id, anchor: .top) }
                    }
                    .padding(.trailing, 2)
                }
            }
        }
        .navigationTitle("Songs")
        .environment(\.editMode, .constant(editing ? .active : .inactive))
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Picker("Sort by", selection: $model.songSort) {
                        ForEach(SongSort.allCases) { Text($0.rawValue).tag($0) }
                    }
                    Toggle("Favorites Only", isOn: $favoritesOnly)
                    if !model.deviceSongs.isEmpty && model.server != nil {
                        Picker("Where", selection: $place) {
                            ForEach(SongWhere.allCases) { Text($0.rawValue).tag($0) }
                        }
                    }
                } label: { Image(systemName: "line.3.horizontal.decrease") }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(editing ? "Done" : "Select") { editing.toggle(); selection = [] }
            }
            if editing {
                ToolbarItemGroup(placement: .bottomBar) {
                    SelectionActions(ids: list.map(\.id).filter { selection.contains($0) }) { editing = false; selection = [] }
                }
            }
        }
    }
}

/// What you can do with selected songs: Link (in the order you picked them, top to bottom), queue, playlist, favorite.
struct SelectionActions: View {
    let ids: [String]
    var playlistId: String? = nil
    var done: () -> Void
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui

    var body: some View {
        let songs = model.songs(ids)
        Button { model.link(ids, playlistId: playlistId); done() } label: { Label("Link", systemImage: "link") }
            .disabled(ids.count < 2)
        Spacer()
        Menu {
            Button { player.playNext(songs); done() } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
            Button { player.addToQueue(songs); done() } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
            Button { ui.addToPlaylistExcept = playlistId; ui.addToPlaylist = songs; done() } label: { Label("Add to Playlist…", systemImage: "text.badge.plus") }
            Button { model.setFavorite(songs, true); done() } label: { Label("Favorite", systemImage: "star") }
            if let pid = playlistId {
                Button(role: .destructive) { model.removeFromPlaylist(pid, Set(ids)); done() } label: { Label("Remove from Playlist", systemImage: "minus.circle") }
            }
        } label: { Image(systemName: "ellipsis.circle") }
            .disabled(ids.isEmpty)
    }
}

// MARK: Albums

struct AlbumsView: View {
    @Environment(AppModel.self) private var model
    @State private var favoritesOnly = false
    private let columns = [GridItem(.adaptive(minimum: 160), spacing: 16)]

    var body: some View {
        @Bindable var model = model
        let list = model.sortAlbums(favoritesOnly ? model.albums.filter { model.isFavorite(album: $0) } : model.albums, model.albumSort)
        ScrollView {
            LazyVGrid(columns: columns, spacing: 18) {
                ForEach(list) { album in
                    NavigationLink(value: Route.album(album.id)) { AlbumTile(album: album, size: 165) }
                        .buttonStyle(.plain)
                        .contextMenu { AlbumMenu(album: album) }
                }
            }
            .padding(16)
        }
        .navigationTitle("Albums")
        .toolbar {
            Menu {
                Picker("Sort by", selection: $model.albumSort) {
                    ForEach(AlbumSort.allCases) { Text($0.rawValue).tag($0) }
                }
                Toggle("Favorites Only", isOn: $favoritesOnly)
            } label: { Image(systemName: "line.3.horizontal.decrease") }
        }
    }
}

struct AlbumMenu: View {
    let album: Album
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui

    var body: some View {
        Button { player.playNext(album.songs) } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
        Button { player.addToQueue(album.songs) } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
        Button { ui.addToPlaylist = album.songs } label: { Label("Add to Playlist…", systemImage: "text.badge.plus") }
        Button { model.toggleFavorite(album: album) } label: {
            Label(model.isFavorite(album: album) ? "Unfavorite" : "Favorite", systemImage: model.isFavorite(album: album) ? "star.slash" : "star")
        }
    }
}

struct AlbumDetailView: View {
    let albumId: String
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player

    var body: some View {
        if let album = model.albumsById[albumId] {
            List {
                VStack(spacing: 10) {
                    ArtworkView(song: album.songs.first, size: 250, corner: 10).shadow(radius: 12, y: 6)
                    Text(album.title).font(.title2.bold()).multilineTextAlignment(.center)
                    NavigationLink(value: Route.artist(album.artist)) {
                        Text(album.artist).font(.title3).foregroundStyle(model.accent.color)
                    }
                    .buttonStyle(.plain)
                    if album.year > 0 { Text(String(album.year)).font(.subheadline).foregroundStyle(.secondary) }
                    PlayShuffleButtons(songs: album.songs).padding(.top, 4)
                }
                .frame(maxWidth: .infinity)
                .listRowSeparator(.hidden)
                ForEach(Array(album.songs.enumerated()), id: \.element.id) { i, song in
                    SongRow(song: song, showArt: false, trackNumber: song.track, hideAlbumLink: true) { player.play(album.songs, startAt: i) }
                }
                Text(lengthText(album.songs)).font(.footnote).foregroundStyle(.secondary).listRowSeparator(.hidden)
            }
            .listStyle(.plain)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                Button { model.toggleFavorite(album: album) } label: {
                    Image(systemName: model.isFavorite(album: album) ? "star.fill" : "star")
                }
                Menu { AlbumMenu(album: album) } label: { Image(systemName: "ellipsis") }
            }
        } else {
            ContentUnavailableView("Album not found", systemImage: "square.stack")
        }
    }
}

// MARK: Artists

struct ArtistsView: View {
    @Environment(AppModel.self) private var model
    @State private var favoritesOnly = false

    var body: some View {
        let list = favoritesOnly ? model.artists.filter { model.isFavorite(artist: $0) } : model.artists
        let firstOfLetter = Dictionary(list.map { (indexLetter($0.name), $0.id) }, uniquingKeysWith: { a, _ in a })
        ScrollViewReader { proxy in
            List(list) { artist in
                NavigationLink(value: Route.artist(artist.name)) {
                    HStack(spacing: 12) {
                        ArtworkView(song: artist.songs.first, size: 48, corner: 24)
                        Text(artist.name).font(.body)
                        if model.isFavorite(artist: artist) { Image(systemName: "star.fill").font(.caption).foregroundStyle(model.accent.color) }
                    }
                }
                .id(artist.id)
            }
            .listStyle(.plain)
            .overlay(alignment: .trailing) {
                if list.count > 30 {
                    AlphabetBar(letters: firstOfLetter.keys.sorted { ($0 == "#" ? "ZZ" : $0) < ($1 == "#" ? "ZZ" : $1) }) { l in
                        if let id = firstOfLetter[l] { proxy.scrollTo(id, anchor: .top) }
                    }
                    .padding(.trailing, 2)
                }
            }
        }
        .navigationTitle("Artists")
        .toolbar { Toggle(isOn: $favoritesOnly) { Image(systemName: "star") }.toggleStyle(.button) }
    }
}

struct ArtistDetailView: View {
    let name: String
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player

    var body: some View {
        if let artist = model.artists.first(where: { nameKey($0.name) == nameKey(name) }) {
            List {
                PlayShuffleButtons(songs: artist.songs).listRowSeparator(.hidden)
                Section("Albums") {
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: 14) {
                            ForEach(artist.albums) { album in
                                NavigationLink(value: Route.album(album.id)) { AlbumTile(album: album, size: 140) }.buttonStyle(.plain)
                            }
                        }
                    }
                }
                Section("Songs") {
                    let sorted = model.sortSongs(artist.songs, .title)
                    ForEach(Array(sorted.enumerated()), id: \.element.id) { i, song in
                        SongRow(song: song) { player.play(sorted, startAt: i) }
                    }
                }
            }
            .listStyle(.plain)
            .navigationTitle(artist.name)
            .toolbar {
                Button { model.toggleFavorite(artist: artist) } label: { Image(systemName: model.isFavorite(artist: artist) ? "star.fill" : "star") }
            }
        } else {
            ContentUnavailableView("Artist not found", systemImage: "music.microphone")
        }
    }
}

// MARK: Genres

struct GenresView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        List(model.genres) { g in
            NavigationLink(value: Route.genre(g.name)) {
                HStack { Text(g.name); Spacer(); Text(songCount(g.songs.count)).foregroundStyle(.secondary).font(.subheadline) }
            }
        }
        .listStyle(.plain)
        .navigationTitle("Genres")
    }
}

struct GenreView: View {
    let name: String
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player

    var body: some View {
        let songs = model.sortSongs(model.genres.first { $0.name == name }?.songs ?? [], .artist)
        List {
            PlayShuffleButtons(songs: songs).listRowSeparator(.hidden)
            ForEach(Array(songs.enumerated()), id: \.element.id) { i, song in
                SongRow(song: song) { player.play(songs, startAt: i) }
            }
        }
        .listStyle(.plain)
        .navigationTitle(name)
    }
}

// MARK: Smart lists

struct SmartListView: View {
    enum Kind { case favorites, recentlyAdded, mostPlayed, recentlyPlayed, neverPlayed }
    let kind: Kind
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player

    private var title: String {
        switch kind {
        case .favorites: return "Favorite Songs"
        case .recentlyAdded: return "Recently Added"
        case .mostPlayed: return "Most Played"
        case .recentlyPlayed: return "Recently Played"
        case .neverPlayed: return "Never Played"
        }
    }

    var body: some View {
        let songs: [Song] = {
            switch kind {
            case .favorites: return model.favoriteSongs
            case .recentlyAdded: return model.recentlyAdded
            case .mostPlayed: return Array(model.mostPlayed.prefix(100))
            case .recentlyPlayed: return Array(model.recentlyPlayed.prefix(100))
            case .neverPlayed: return model.neverPlayed
            }
        }()
        List {
            PlayShuffleButtons(songs: songs).listRowSeparator(.hidden)
            ForEach(Array(songs.enumerated()), id: \.element.id) { i, song in
                SongRow(song: song, detail: kind == .mostPlayed ? playCount(model.playCount(song)) : nil) { player.play(songs, startAt: i) }
            }
            if songs.isEmpty {
                Text(kind == .favorites ? "Star songs to see them here." : "Nothing here yet.").foregroundStyle(.secondary)
            }
        }
        .listStyle(.plain)
        .navigationTitle(title)
    }
}

// MARK: Linked

struct LinkedView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player

    var body: some View {
        List {
            if model.state.groups.isEmpty {
                Text("Link songs that belong together (an intro and the next track, a suite): on Songs, tap Select, pick them in order, then Link. Shuffle keeps them together and in order.")
                    .foregroundStyle(.secondary)
            }
            ForEach(model.state.groups) { g in
                Section {
                    ForEach(model.songs(g.songIds)) { song in
                        SongRow(song: song, grouped: true) { player.play(model.songs(g.songIds), startAt: g.songIds.firstIndex(of: song.id) ?? 0) }
                    }
                    .onMove { from, to in model.moveInGroup(groupId: g.id, from: from, to: to) }
                } header: {
                    HStack {
                        Circle().fill(groupColor(g, model)).frame(width: 10, height: 10)
                        Text(songCount(g.songIds.count))
                        Spacer()
                        Menu {
                            Button("Automatic Color") { model.setGroupColor(groupId: g.id, color: nil) }
                            ForEach(AccentChoice.allCases) { c in
                                Button(c.rawValue) { model.setGroupColor(groupId: g.id, color: argb(c.color)) }
                            }
                            Button("Unlink", role: .destructive) { model.unlink(groupId: g.id) }
                        } label: { Image(systemName: "ellipsis.circle") }
                    }
                }
            }
        }
        .navigationTitle("Linked")
        .environment(\.editMode, .constant(.active))
    }
}

/// A linked group's bar color: its own, or the accent color.
@MainActor
func groupColor(_ g: LinkGroup, _ model: AppModel) -> Color {
    guard let c = g.color else {
        // Automatic: from the group's album art (Settings), else the accent color.
        if model.artColors, let art = GroupColors.shared.color(for: g, song: g.songIds.first.flatMap { model.song($0) }) { return art }
        return model.accent.color
    }
    return Color(red: Double((c >> 16) & 0xFF) / 255, green: Double((c >> 8) & 0xFF) / 255, blue: Double(c & 0xFF) / 255)
}

/// A color as ARGB (like Android), for group colors.
func argb(_ color: Color) -> Int {
    var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
    UIColor(color).getRed(&r, green: &g, blue: &b, alpha: &a)
    let v = (0xFF << 24) | (Int(r * 255) << 16) | (Int(g * 255) << 8) | Int(b * 255)
    return v >= 0x8000_0000 ? v - 0x1_0000_0000 : v // as a signed 32-bit number, like Android's Int
}
