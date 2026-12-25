import SwiftUI
import LinkedCore

/// The Library tab's pages.
enum Route: Hashable {
    case playlists, artists, albums, songs, favorites, linked, duplicates
    case recentlyAdded, mostPlayed, recentlyPlayed, neverPlayed
    case album(String), artist(String), playlist(String)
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
                    case .favorites: FavoritesDetailView()
                    case .linked: LinkedView()
                    case .duplicates: DuplicatesView()
                    case .recentlyAdded: SmartListView(kind: .recentlyAdded)
                    case .mostPlayed: SmartListView(kind: .mostPlayed)
                    case .recentlyPlayed: SmartListView(kind: .recentlyPlayed)
                    case .neverPlayed: SmartListView(kind: .neverPlayed)
                    case .album(let id): AlbumDetailView(albumId: id)
                    case .artist(let name): ArtistDetailView(name: name)
                    case .playlist(let id): PlaylistDetailView(playlistId: id)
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
                Button { newPlaylist = true } label: { Image(systemName: "plus") }
            }
        }
        .alert("New Playlist", isPresented: $newPlaylist) {
            TextField("Name", text: $newName)
            Button("Create") { model.lists.createPlaylist(name: newName); newName = "" }
            Button("Cancel", role: .cancel) { newName = "" }
        }
        .refreshable { await model.server.syncAll(quiet: true) }
    }

    private var recentAlbums: [Album] { Array(model.library.albums.filter { a in !model.library.offline || a.songs.contains { model.library.canPlay($0) } }.sorted { $0.created > $1.created }.prefix(20)) }

    private func row(_ title: String, _ icon: String, _ route: Route) -> some View {
        NavigationLink(value: route) {
            Label { Text(title).font(.title3) } icon: { Image(systemName: icon).foregroundStyle(model.settings.accent.color) }
                .padding(.vertical, 4)
        }
    }
}

struct AlbumTile: View {
    let album: Album
    var size: CGFloat
    /// On an artist's page: the year instead of the artist.
    var showYear = false
    @Environment(\.pageColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            ArtworkView(song: album.songs.first, size: size, corner: showYear ? 16 : 14)
            Text(album.title).font(.subheadline.weight(.medium)).lineLimit(1)
            Text(showYear ? (album.year > 0 ? String(album.year) : " ") : album.artist).font(.caption).foregroundStyle(colors.soft).lineLimit(1)
        }
        .frame(width: size)
    }
}

/// Play (solid, in the accent color) and Shuffle (glass), side by side: artists, Songs, smart lists.
struct PlayShuffleButtons: View {
    let songs: [Song]
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model

    var body: some View {
        HStack(spacing: 14) {
            Button { Haptics.tap(); player.play(songs) } label: {
                Label("Play", systemImage: "play.fill")
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .background(Capsule().fill(model.settings.accent.color.fill))
                    .contentShape(Capsule())
            }
            .buttonStyle(PressScale())
            Button { Haptics.tap(); player.shufflePlay(songs) } label: {
                Label("Shuffle", systemImage: "shuffle")
                    .foregroundStyle(.primary)
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .glassEffect(.regular.interactive(), in: .capsule)
                    .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .contextMenu { ShuffleChoices(songs: songs) }
        }
        .font(.headline)
        .opacity(songs.isEmpty ? 0.4 : 1)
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
    /// Only this artist's songs (as on Android), or nil for everyone.
    @State private var artistFilter: String? = nil
    @State private var pickingArtist = false

    var body: some View {
        @Bindable var settings = model.settings
        let base = model.library.playable(favoritesOnly ? model.settings.songSort.sorted(model.lists.favoriteSongs) : model.library.sorted(model.settings.songSort))
        let placed: [Song] = {
            switch place {
            case .everything: return base
            case .device: return base.filter(\.isDevice)
            case .streaming: return base.filter { !$0.isDevice }
            }
        }()
        let list: [Song] = artistFilter.map { name in
            let key = nameKey(name)
            return placed.filter { nameKey($0.libraryArtist) == key || nameKey($0.artist) == key }
        } ?? placed
        let byLetter = model.settings.songSort != .recent
        let sections = letterSections(list) { model.settings.songSort == .title ? indexLetter($0.title) : indexLetter($0.libraryArtist) }
        let showIndex = byLetter && !editing && list.count > 30
        ScrollViewReader { proxy in
            List(selection: $selection) {
                if let name = artistFilter {
                    HStack {
                        Label(name, systemImage: "music.microphone").font(.subheadline)
                        Spacer()
                        Button { artistFilter = nil } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                            .buttonStyle(.plain)
                    }
                    .listRowSeparator(.hidden).selectionDisabled()
                }
                if !editing {
                    PlayShuffleButtons(songs: list).listRowSeparator(.hidden)
                } else {
                    Text("Tap songs in the order you want them linked, then Link.").font(.footnote).foregroundStyle(.secondary)
                        .listRowSeparator(.hidden).selectionDisabled()
                }
                if byLetter {
                    ForEach(sections, id: \.letter) { sec in
                        Section {
                            ForEach(sec.items, id: \.element.id) { i, song in
                                SongRow(song: song, around: neighbors(list, i)) { player.play(list, startAt: i) }
                                    .tag(song.id)
                            }
                        } header: {
                            LetterHeader(letter: sec.letter)
                        }
                        .id("letter-" + sec.letter)
                    }
                } else {
                    ForEach(Array(list.enumerated()), id: \.element.id) { i, song in
                        SongRow(song: song, around: neighbors(list, i)) { player.play(list, startAt: i) }
                            .tag(song.id)
                    }
                }
            }
            .listStyle(.plain)
            .overlay(alignment: .trailing) {
                if showIndex {
                    AlphabetBar(letters: sections.map(\.letter)) { l in proxy.scrollTo("letter-" + l, anchor: .top) }
                        .padding(.trailing, 2)
                }
            }
        }
        .navigationTitle("Songs")
        .environment(\.editMode, .constant(editing ? .active : .inactive))
        .safeAreaInset(edge: .bottom) {
            if editing {
                SelectionBar(ids: list.map(\.id).filter { selection.contains($0) }) { editing = false; selection = [] }
            }
        }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Picker("Sort by", selection: $settings.songSort) {
                        ForEach(SongSort.allCases) { Text($0.rawValue).tag($0) }
                    }
                    Toggle("Favorites Only", isOn: $favoritesOnly)
                    Button { pickingArtist = true } label: {
                        Label(artistFilter.map { "Artist: \($0)" } ?? "One Artist…", systemImage: "music.microphone")
                    }
                    if artistFilter != nil { Button("All Artists") { artistFilter = nil } }
                    if !model.library.deviceSongs.isEmpty && model.server.config != nil {
                        Picker("Where", selection: $place) {
                            ForEach(SongWhere.allCases) { Text($0.rawValue).tag($0) }
                        }
                    }
                } label: { Image(systemName: "line.3.horizontal.decrease") }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(editing ? "Done" : "Select") { withAnimation { editing.toggle(); selection = [] } }
            }
        }
        .sheet(isPresented: $pickingArtist) {
            ArtistPickerSheet { name in artistFilter = name; pickingArtist = false }
        }
    }
}

/// Picks one artist (Songs → filter), with a search field.
struct ArtistPickerSheet: View {
    var pick: (String) -> Void
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    var body: some View {
        let q = query.lowercased()
        let names = model.library.artists.map(\.name).filter { q.isEmpty || $0.lowercased().contains(q) }
        NavigationStack {
            List(names, id: \.self) { name in
                Button(name) { pick(name) }.foregroundStyle(.primary)
            }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always))
            .navigationTitle("Artist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
}

/// Items split into runs by their first letter (the list is already sorted by name), each item
/// keeping its place in the whole list.
func letterSections<T>(_ items: [T], _ letter: (T) -> String) -> [(letter: String, items: [(offset: Int, element: T)])] {
    var out: [(letter: String, items: [(offset: Int, element: T)])] = []
    var slot: [String: Int] = [:]
    for (i, item) in items.enumerated() {
        let l = letter(item)
        if let at = slot[l] { out[at].items.append((i, item)) } else {
            slot[l] = out.count
            out.append((l, [(i, item)]))
        }
    }
    return out
}

/// "A", "B"… above each run of a list, like Apple Music's.
struct LetterHeader: View {
    let letter: String
    var body: some View {
        Text(letter).font(.headline).foregroundStyle(.secondary)
    }
}

/// The bar at the bottom while songs are selected: how many, Link, and the rest in a menu.
struct SelectionBar: View {
    let ids: [String]
    var playlistId: String? = nil
    var done: () -> Void

    var body: some View {
        HStack(spacing: 16) {
            SelectionActions(ids: ids, playlistId: playlistId, done: done)
        }
        .font(.headline)
        .padding(.horizontal, 22)
        .frame(height: 52)
        .glassEffect(.regular.interactive(), in: .capsule)
        .padding(.horizontal, 16)
        .padding(.bottom, 6)
        .transition(.move(edge: .bottom).combined(with: .opacity))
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
        let songs = model.library.songs(ids)
        Button { model.lists.link(ids, playlistId: playlistId); done() } label: { Label("Link", systemImage: "link") }
            .disabled(ids.count < 2)
        Spacer()
        Text(ids.isEmpty ? "Select songs" : songCount(ids.count)).font(.subheadline).foregroundStyle(.secondary)
        Spacer()
        Menu {
            if let pid = playlistId {
                Button(role: .destructive) { model.lists.removeFromPlaylist(pid, Set(ids)); done() } label: { Label("Remove from Playlist", systemImage: "minus.circle") }
            }
            Button { ui.addToPlaylistExcept = playlistId; ui.addToPlaylist = songs; done() } label: { Label("Add to Playlist…", systemImage: "text.badge.plus") }
            Button { player.playNext(model.lists.withGroups(ids, playlistId: playlistId)); done() } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
            Button { player.addToQueue(model.lists.withGroups(ids, playlistId: playlistId)); done() } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
            Button { model.lists.setFavorite(songs, true); done() } label: { Label("Favorite", systemImage: "star") }
        } label: { Image(systemName: "ellipsis.circle") }
            .disabled(ids.isEmpty)
    }
}

// MARK: Albums

struct AlbumsView: View {
    @Environment(AppModel.self) private var model
    @State private var favoritesOnly = false
    private let columns = [GridItem(.flexible(), spacing: 16), GridItem(.flexible(), spacing: 16)]

    var body: some View {
        @Bindable var settings = model.settings
        let list = model.settings.albumSort.sorted((favoritesOnly ? model.library.albums.filter { model.lists.isFavorite(album: $0) } : model.library.albums).filter { a in !model.library.offline || a.songs.contains { model.library.canPlay($0) } })
        // Headers: the artist's letter, or the year.
        let sections: [(letter: String, items: [(offset: Int, element: Album)])] = {
            switch model.settings.albumSort {
            case .artist: return letterSections(list) { indexLetter($0.artist) }
            case .newest, .oldest: return letterSections(list) { $0.year > 0 ? String($0.year) : "Unknown Year" }
            case .recent: return [(letter: "", items: list.enumerated().map { (offset: $0.offset, element: $0.element) })]
            }
        }()
        let tile = (UIScreen.main.bounds.width - 48) / 2
        ScrollViewReader { proxy in
            ScrollView {
                LazyVGrid(columns: columns, spacing: 18, pinnedViews: [.sectionHeaders]) {
                    ForEach(sections, id: \.letter) { sec in
                        Section {
                            ForEach(sec.items, id: \.element.id) { _, album in
                                NavigationLink(value: Route.album(album.id)) { AlbumTile(album: album, size: tile) }
                                    .buttonStyle(.plain)
                                    .contextMenu { AlbumMenu(album: album) }
                            }
                        } header: {
                            if !sec.letter.isEmpty {
                                LetterHeader(letter: sec.letter)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding(.vertical, 6)
                                    .background(Color(.systemBackground))
                                    .id("letter-" + sec.letter)
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 16)
            }
            .overlay(alignment: .trailing) {
                if model.settings.albumSort == .artist && list.count > 20 {
                    AlphabetBar(letters: sections.map(\.letter)) { l in proxy.scrollTo("letter-" + l, anchor: .top) }
                        .padding(.trailing, 2)
                }
            }
        }
        .navigationTitle("Albums")
        .toolbar {
            Menu {
                Picker("Sort by", selection: $settings.albumSort) {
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
        Button { ui.addToPlaylist = album.songs } label: { Label("Add to Playlist…", systemImage: "text.badge.plus") }
        Button { player.playNext(album.songs) } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
        Button { player.addToQueue(album.songs) } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
        Button { model.lists.toggleFavorite(album: album) } label: {
            Label(model.lists.isFavorite(album: album) ? "Unfavorite" : "Favorite", systemImage: model.lists.isFavorite(album: album) ? "star.slash" : "star")
        }
    }
}

struct AlbumDetailView: View {
    let albumId: String
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui

    var body: some View {
        if let album = model.library.albumsById[albumId] {
            List {
                AlbumHeader(album: album)
                ForEach(Array(album.songs.enumerated()), id: \.element.id) { i, song in
                    // The artist only shows when it isn't the album's (a guest, a compilation).
                    SongRow(song: song, showArt: false, trackNumber: song.track, hideAlbumLink: true,
                            hideArtist: nameKey(song.artist) == nameKey(album.artist), around: neighbors(album.songs, i)) { player.play(album.songs, startAt: i) }
                }
                CoverFootnote(text: lengthText(album.songs))
            }
            .listStyle(.plain)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                Button { model.lists.toggleFavorite(album: album) } label: {
                    Image(systemName: model.lists.isFavorite(album: album) ? "star.fill" : "star")
                }
                Menu { AlbumMenu(album: album) } label: { Image(systemName: "ellipsis") }
            }
            .coverPage(.song(album.songs.first))
        } else {
            ContentUnavailableView("Album not found", systemImage: "square.stack")
        }
    }
}

/// The top of an album's page. A view of its own, so it sees the page's colors.
private struct AlbumHeader: View {
    let album: Album
    @Environment(UIState.self) private var ui
    @Environment(\.pageColors) private var colors

    var body: some View {
        VStack(spacing: 10) {
            ArtworkView(song: album.songs.first, size: 250, corner: 16).shadow(color: .black.opacity(0.3), radius: 16, y: 8)
            Text(album.title).font(.title2.bold()).multilineTextAlignment(.center)
            // On the cover's colors, so not in the accent (a red artist on a red cover).
            Button { ui.libraryPath.append(.artist(album.artist)) } label: {
                Text(album.artist).font(.title3).foregroundStyle(.primary).multilineTextAlignment(.center)
            }
            .buttonStyle(.plain)
            if album.year > 0 { Text(String(album.year)).font(.subheadline).foregroundStyle(colors.soft) }
            CoverPlayButtons(songs: album.songs).padding(.top, 4).padding(.bottom, 8)
        }
        .frame(maxWidth: .infinity)
        // A line above the first song, as in Apple Music.
        .listRowSeparator(.hidden, edges: .top)
        .alignmentGuide(.listRowSeparatorLeading) { _ in 0 }
        .coverRow(colors)
    }
}

/// "12 songs, 47 minutes" under a list on a page in its cover's colors.
struct CoverFootnote: View {
    let text: String
    @Environment(\.pageColors) private var colors
    @Environment(\.pageSolidRows) private var solid

    var body: some View {
        Text(text).font(.footnote).foregroundStyle(colors.soft)
            .listRowSeparator(.hidden)
            .coverRow(colors, solid: solid)
    }
}

// MARK: Artists

struct ArtistsView: View {
    @Environment(AppModel.self) private var model
    @State private var favoritesOnly = false

    var body: some View {
        let list = (favoritesOnly ? model.library.artists.filter { model.lists.isFavorite(artist: $0) } : model.library.artists).filter { a in !model.library.offline || a.songs.contains { model.library.canPlay($0) } }
        let sections = letterSections(list) { indexLetter($0.name) }
        ScrollViewReader { proxy in
            List {
                ForEach(sections, id: \.letter) { sec in
                    Section {
                        ForEach(sec.items, id: \.element.id) { _, artist in
                            NavigationLink(value: Route.artist(artist.name)) {
                                HStack(spacing: 12) {
                                    ArtworkView(song: artist.songs.first, size: 48, corner: 24)
                                    Text(artist.name).font(.body)
                                    if model.lists.isFavorite(artist: artist) { Image(systemName: "star.fill").font(.caption).foregroundStyle(model.settings.accent.color) }
                                }
                            }
                        }
                    } header: {
                        LetterHeader(letter: sec.letter)
                    }
                    .id("letter-" + sec.letter)
                }
            }
            .listStyle(.plain)
            .overlay(alignment: .trailing) {
                if list.count > 30 {
                    AlphabetBar(letters: sections.map(\.letter)) { l in proxy.scrollTo("letter-" + l, anchor: .top) }
                        .padding(.trailing, 2)
                }
            }
        }
        .navigationTitle("Artists")
        .toolbar { Toggle(isOn: $favoritesOnly) { Image(systemName: "star") }.toggleStyle(.button) }
    }
}

/// Softer text in the page's own soft color.
struct SoftText: View {
    let text: String
    @Environment(\.pageColors) private var colors
    var body: some View { Text(text).foregroundStyle(colors.soft) }
}

/// An artist, over the colors of their picture: their name centered over a big round picture, Play / Shuffle, and their albums as
/// large covers (newest first). Tap an album to open it.
struct ArtistDetailView: View {
    let name: String
    @Environment(AppModel.self) private var model
    private let columns = [GridItem(.flexible(), spacing: 16), GridItem(.flexible(), spacing: 16)]

    var body: some View {
        if let artist = model.library.artists.first(where: { nameKey($0.name) == nameKey(name) }) {
            let albums = artist.albums.sorted { ($0.year, $0.created) > ($1.year, $1.created) }
            let songs = albums.reversed().flatMap(\.songs)
            let tile = (UIScreen.main.bounds.width - 48) / 2
            ScrollView {
                VStack(spacing: 14) {
                    ArtworkView(song: artist.songs.first, size: 150, corner: 75)
                        .shadow(color: .black.opacity(0.2), radius: 12, y: 6)
                    Text(artist.name).font(.largeTitle.bold()).multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                    SoftText(text: [albums.count == 1 ? "1 album" : "\(albums.count) albums", songCount(artist.songs.count)].joined(separator: " · "))
                        .font(.subheadline)
                    PlayShuffleButtons(songs: songs)
                    LazyVGrid(columns: columns, spacing: 18) {
                        ForEach(albums) { album in
                            NavigationLink(value: Route.album(album.id)) { AlbumTile(album: album, size: tile, showYear: true) }
                                .buttonStyle(.plain)
                                .contextMenu { AlbumMenu(album: album) }
                        }
                    }
                    .padding(.top, 8)
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 24)
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                Button { model.lists.toggleFavorite(artist: artist) } label: { Image(systemName: model.lists.isFavorite(artist: artist) ? "star.fill" : "star") }
            }
            .coverPage(.song(artist.songs.first), topOnly: true)
        } else {
            ContentUnavailableView("Artist not found", systemImage: "music.microphone")
        }
    }
}

// MARK: Smart lists

struct SmartListView: View {
    enum Kind { case recentlyAdded, mostPlayed, recentlyPlayed, neverPlayed }
    let kind: Kind
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player

    private var title: String {
        switch kind {
        case .recentlyAdded: return "Recently Added"
        case .mostPlayed: return "Most Played"
        case .recentlyPlayed: return "Recently Played"
        case .neverPlayed: return "Never Played"
        }
    }

    var body: some View {
        let songs: [Song] = {
            switch kind {
            case .recentlyAdded: return model.lists.recentlyAdded
            case .mostPlayed: return Array(model.lists.mostPlayed.prefix(100))
            case .recentlyPlayed: return Array(model.lists.recentlyPlayed.prefix(100))
            case .neverPlayed: return model.lists.neverPlayed
            }
        }()
        List {
            PlayShuffleButtons(songs: songs).listRowSeparator(.hidden)
            ForEach(Array(songs.enumerated()), id: \.element.id) { i, song in
                SongRow(song: song, detail: kind == .mostPlayed ? playCount(model.lists.playCount(song)) : nil, around: neighbors(songs, i)) { player.play(songs, startAt: i) }
            }
            if songs.isEmpty {
                Text("Nothing here yet.").foregroundStyle(.secondary)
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
    /// Sections folded away (Everywhere and playlists), remembered between launches.
    @AppStorage("linkedCollapsed") private var collapsedText = ""
    @State private var coloring: (LinkGroup, String?)? = nil
    @State private var renaming: (LinkGroup, String?)? = nil
    @State private var newName = ""
    /// The search box: group names, song titles and artists (every typed word must be there).
    @State private var query = ""

    private var searching: Bool { !query.trimmingCharacters(in: .whitespaces).isEmpty }
    private func matching(_ groups: [LinkGroup]) -> [LinkGroup] {
        guard searching else { return groups }
        return groups.filter { g in
            let songs = model.library.songs(g.songIds)
            return LinkedNames.shared.matches(query: query, name: g.name, titles: songs.map(\.title), artists: songs.map(\.artist))
        }
    }
    private func name(_ g: LinkGroup) -> String {
        LinkedNames.shared.shown(name: g.name, titles: model.library.songs(g.songIds).map(\.title))
    }
    private func isOpen(_ key: String) -> Bool { searching || !collapsed.contains(key) }

    private var collapsed: Set<String> { Set(collapsedText.split(separator: "\n").map(String.init)) }
    private func toggle(_ key: String) {
        var c = collapsed
        if c.contains(key) { c.remove(key) } else { c.insert(key) }
        withAnimation { collapsedText = c.sorted().joined(separator: "\n") }
        Haptics.tap()
    }

    var body: some View {
        let library = matching(model.lists.state.groups)
        let playlistsWithLinks = model.lists.sortedPlaylists.filter { !matching(model.lists.groups(for: $0.id)).isEmpty }
        List {
            if searching && library.isEmpty && playlistsWithLinks.isEmpty {
                Text("No linked groups match. The search looks at group names, song titles and artists.")
                    .foregroundStyle(.secondary)
            } else if model.lists.state.groups.isEmpty && playlistsWithLinks.isEmpty {
                Text("Link songs that belong together (an intro and the next track, a suite): on Songs or in a playlist, tap Select, pick them in order, then Link. Shuffle keeps them together and in order.")
                    .foregroundStyle(.secondary)
            }
            if !library.isEmpty {
                area("Everywhere", key: "everywhere", count: library.count)
                if isOpen("everywhere") {
                    ForEach(library) { g in groupSection(g, playlistId: nil) }
                }
            }
            ForEach(playlistsWithLinks) { p in
                let groups = matching(model.lists.groups(for: p.id))
                area("In \u{201C}\(p.name)\u{201D}", key: p.id, count: groups.count)
                if isOpen(p.id) {
                    ForEach(groups) { g in groupSection(g, playlistId: p.id) }
                }
            }
        }
        .navigationTitle("Linked")
        .searchable(text: $query, prompt: "Search groups and songs")
        .alert("Rename Linked Group", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField(renaming.map { LinkedNames.shared.auto(titles: model.library.songs($0.0.songIds).map(\.title)) } ?? "", text: $newName)
            Button("Rename") { if let r = renaming { model.lists.renameGroup(groupId: r.0.id, name: newName, playlistId: r.1) } }
            if renaming?.0.name != nil {
                Button("Use Automatic Name") { if let r = renaming { model.lists.renameGroup(groupId: r.0.id, name: nil, playlistId: r.1) } }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Leave it empty to name the group after its songs.")
        }
        .environment(\.editMode, .constant(.active))
        .sheet(isPresented: Binding(get: { coloring != nil }, set: { if !$0 { coloring = nil } })) {
            if let c = coloring { GroupColorSheet(group: c.0, playlistId: c.1) }
        }
    }

    private func startRename(_ g: LinkGroup, _ playlistId: String?) {
        newName = g.name ?? ""
        renaming = (g, playlistId)
    }

    /// A section title: tap to show or hide its groups.
    private func area(_ title: String, key: String, count: Int) -> some View {
        Section {
        } header: {
            Button { toggle(key) } label: {
                HStack {
                    Text(title).font(.title3.bold()).foregroundStyle(.primary).lineLimit(1)
                    Text(count == 1 ? "1 group" : "\(count) groups").font(.subheadline).foregroundStyle(.secondary)
                    Spacer()
                    Image(systemName: "chevron.right").foregroundStyle(.secondary)
                        .rotationEffect(.degrees(collapsed.contains(key) ? 0 : 90))
                }
                .textCase(nil)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }

    private func groupSection(_ g: LinkGroup, playlistId: String?) -> some View {
        Section {
            ForEach(model.library.songs(g.songIds)) { song in
                SongRow(song: song, playlistId: playlistId, grouped: true) {
                    player.play(model.library.songs(g.songIds), startAt: g.songIds.firstIndex(of: song.id) ?? 0, playlistId: playlistId)
                }
            }
            .onMove { from, to in model.lists.moveInGroup(groupId: g.id, from: from, to: to, playlistId: playlistId) }
        } header: {
            HStack {
                Button { coloring = (g, playlistId) } label: {
                    Circle().fill(groupColor(g, model)).frame(width: 14, height: 14)
                }
                .buttonStyle(.plain)
                Button { startRename(g, playlistId) } label: {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(name(g)).font(.subheadline.weight(.semibold)).foregroundStyle(.primary).lineLimit(1)
                        Text(songCount(g.songIds.count) + (g.color != nil ? " · custom color" : "")).font(.caption)
                    }
                    .textCase(nil)
                }
                .buttonStyle(.plain)
                Spacer()
                Menu {
                    Button { startRename(g, playlistId) } label: { Label("Rename…", systemImage: "pencil") }
                    Button { coloring = (g, playlistId) } label: { Label("Color…", systemImage: "paintpalette") }
                    Button(role: .destructive) { model.lists.unlink(groupId: g.id, playlistId: playlistId) } label: { Label("Unlink", systemImage: "scissors") }
                } label: { Image(systemName: "ellipsis.circle") }
            }
        }
    }
}

/// A linked group's bar color: its own, or the accent color.
@MainActor
func groupColor(_ g: LinkGroup, _ model: AppModel) -> Color {
    guard let c = g.color else {
        // Automatic: from the group's album art (Settings), else the accent color.
        if model.settings.artColors, let art = GroupColors.shared.color(for: g, song: g.songIds.first.flatMap { model.library.song($0) }) { return art }
        return model.settings.accent.color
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
