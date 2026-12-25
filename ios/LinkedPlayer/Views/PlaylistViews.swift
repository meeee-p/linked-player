import SwiftUI
import PhotosUI

struct PlaylistsView: View {
    @Environment(AppModel.self) private var model
    @State private var naming = false
    @State private var newName = ""

    var body: some View {
        List {
            Button { naming = true } label: { Label("New Playlist…", systemImage: "plus") }
            NavigationLink(value: Route.favorites) {
                HStack(spacing: 12) {
                    FavoritesArt(size: 56)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Favorite Songs")
                        Text(songCount(model.lists.state.favorites.count)).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
            NavigationLink(value: Route.recentlyAdded) { smartRow("Recently Added", "clock") }
            NavigationLink(value: Route.mostPlayed) { smartRow("Most Played", "flame") }
            NavigationLink(value: Route.recentlyPlayed) { smartRow("Recently Played", "play.circle") }
            NavigationLink(value: Route.neverPlayed) { smartRow("Never Played", "moon.zzz") }
            ForEach(model.lists.sortedPlaylists) { p in
                NavigationLink(value: Route.playlist(p.id)) {
                    HStack(spacing: 12) {
                        PlaylistArtView(playlist: p, size: 56)
                        VStack(alignment: .leading, spacing: 2) {
                            HStack(spacing: 4) {
                                Text(p.name)
                                if p.favorite { Image(systemName: "star.fill").font(.caption2).foregroundStyle(model.settings.accent.color) }
                            }
                            Text(songCount(p.songIds.count)).font(.subheadline).foregroundStyle(.secondary)
                        }
                    }
                }
                .swipeActions {
                    Button(role: .destructive) { model.lists.deletePlaylist(p.id) } label: { Label("Delete", systemImage: "trash") }
                }
            }
        }
        .listStyle(.plain)
        .navigationTitle("Playlists")
        .alert("New Playlist", isPresented: $naming) {
            TextField("Name", text: $newName)
            Button("Create") { model.lists.createPlaylist(name: newName); newName = "" }
            Button("Cancel", role: .cancel) { newName = "" }
        }
    }

    private func smartRow(_ title: String, _ icon: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: icon).font(.title2).foregroundStyle(.white)
                .frame(width: 56, height: 56)
                .background(model.settings.accent.color.gradient, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            Text(title)
        }
    }
}

struct PlaylistDetailView: View {
    let playlistId: String
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui
    @State private var editing = false
    @State private var selection = Set<String>()
    @State private var editingInfo = false
    @State private var addingMusic = false
    @State private var showMissing = false
    @State private var query = ""

    var body: some View {
        if let p = model.lists.playlist(playlistId) {
            let songs = model.library.songs(p.songIds)
            // The search box: only matching songs show (title, artist or album); dragging is off meanwhile.
            let shown = query.isEmpty ? songs : songs.filter { $0.matches(query) }
            List(selection: $selection) {
                VStack(spacing: 10) {
                    PlaylistArtView(playlist: p, size: 230).shadow(radius: 12, y: 6)
                        .onTapGesture { editingInfo = true }
                    Text(p.name).font(.title2.bold()).multilineTextAlignment(.center)
                    if !p.description.isEmpty { SoftText(text: p.description).font(.subheadline).multilineTextAlignment(.center) }
                    if !editing {
                        CoverPlayButtons(songs: songs, playlistId: p.id).padding(.top, 4)
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.bottom, 8)
                .modifier(CoverHeaderRow())
                .selectionDisabled()
                ForEach(Array(shown.enumerated()), id: \.element.id) { i, song in
                    SongRow(song: song, playlistId: p.id, around: neighbors(shown, i)) { player.play(songs, startAt: songs.firstIndex(of: song) ?? i, playlistId: p.id) }
                        .tag(song.id)
                        // One drag handle per linked group, on its first song: the group moves as one.
                        .moveDisabled(!query.isEmpty || !model.lists.startsRun(songs, i, playlistId: p.id))
                }
                // Songs move only in Edit (with the handles), as in Apple Music: a long-press that
                // also starts a drag turned too many presses into taps that played a song.
                .onMove(perform: editing && query.isEmpty ? { from, to in model.lists.moveInPlaylist(p.id, from: from, to: to) } : nil)
                .onDelete { offsets in model.lists.removeFromPlaylist(p.id, Set(offsets.map { shown[$0].id })) }
                if !query.isEmpty && shown.isEmpty {
                    CoverFootnote(text: "No songs match \"\(query)\"").selectionDisabled()
                }
                if !editing && query.isEmpty {
                    AddMusicButton { addingMusic = true }
                    let missing = Set(p.songIds).count - songs.count
                    CoverFootnote(text: lengthText(songs)).selectionDisabled()
                    // Tap to see what they were, and remove or replace them.
                    if missing > 0 {
                        MissingSongsButton(count: missing) { showMissing = true }
                    }
                }
            }
            .listStyle(.plain)
            .environment(\.editMode, .constant(editing ? .active : .inactive))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button(editing ? "Done" : "Edit") { withAnimation { editing.toggle(); selection = [] } }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button { model.lists.toggleFavorite(playlist: p.id) } label: { Label(p.favorite ? "Unfavorite" : "Favorite", systemImage: p.favorite ? "star.slash" : "star") }
                        Button { editingInfo = true } label: { Label("Edit Name and Image", systemImage: "pencil") }
                        Button { ui.addToPlaylistExcept = p.id; ui.addToPlaylist = songs } label: { Label("Add to Another Playlist…", systemImage: "text.badge.plus") }
                        Button { player.playNext(songs) } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                        Button { player.addToQueue(songs) } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
                        if let seed = songs.randomElement() {
                            Button { Task { await Radio.start(from: seed) } } label: { Label("Start Radio", systemImage: "dot.radiowaves.left.and.right") }
                        }
                        Divider()
                        Button(role: .destructive) { ui.libraryPath.removeLast(); model.lists.deletePlaylist(p.id) } label: { Label("Delete Playlist", systemImage: "trash") }
                    } label: { Image(systemName: "ellipsis") }
                }
            }
            .coverPage(.playlist(p), solid: editing)
            .safeAreaInset(edge: .bottom) {
                if editing {
                    SelectionBar(ids: p.songIds.filter { selection.contains($0) }, playlistId: p.id) { editing = false; selection = [] }
                }
            }
            .sheet(isPresented: $editingInfo) { PlaylistEditSheet(playlist: p) }
            .sheet(isPresented: $addingMusic) { AddMusicSheet(playlistId: p.id) }
            .sheet(isPresented: $showMissing) { MissingSongsView(playlistId: p.id) }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "Search this playlist")
        } else {
            ContentUnavailableView("Playlist not found", systemImage: "music.note.list")
        }
    }
}

/// The top of a playlist's page, as a row on the page's own colors with a line under it.
private struct CoverHeaderRow: ViewModifier {
    @Environment(\.pageColors) private var colors
    @Environment(\.pageSolidRows) private var solid

    func body(content: Content) -> some View {
        content
            .listRowSeparator(.hidden, edges: .top)
            .alignmentGuide(.listRowSeparatorLeading) { _ in 0 }
            .coverRow(colors, solid: solid)
    }
}

/// "Add Music" at the end of a playlist.
private struct AddMusicButton: View {
    let action: () -> Void
    @Environment(AppModel.self) private var model
    @Environment(\.pageColors) private var colors

    var body: some View {
        Button(action: action) { Label("Add Music", systemImage: "plus.circle.fill").foregroundStyle(colors.accent(model.settings.accent.color)) }
            .selectionDisabled()
            .coverRow(colors)
    }
}

/// "3 songs can't be found ›" at the end of a playlist.
private struct MissingSongsButton: View {
    let count: Int
    let action: () -> Void
    @Environment(AppModel.self) private var model
    @Environment(\.pageColors) private var colors

    var body: some View {
        Button("\(songCount(count)) can't be found ›", action: action)
            .font(.footnote).foregroundStyle(colors.accent(model.settings.accent.color)).buttonStyle(.borderless)
            .listRowSeparator(.hidden).selectionDisabled()
            .coverRow(colors)
    }
}

/// Favorite Songs as a playlist: the star on any song adds it here (and removes it), it can't be
/// deleted, and links made here are library-wide (so they also count everywhere else).
enum FavoritesPlaylist {
    static let id = "favorites"
}

/// Favorite Songs' cover: a star on the accent color.
struct FavoritesArt: View {
    var size: CGFloat
    @Environment(AppModel.self) private var model
    var body: some View {
        Image(systemName: "star.fill").font(.system(size: size * 0.42)).foregroundStyle(.white)
            .frame(width: size, height: size)
            .background(model.settings.accent.color.gradient, in: RoundedRectangle(cornerRadius: size > 200 ? 16 : 8, style: .continuous))
    }
}

struct FavoritesDetailView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui
    @State private var editing = false
    @State private var selection = Set<String>()
    @State private var addingMusic = false

    var body: some View {
        let songs = model.lists.favoriteSongs
        List(selection: $selection) {
            VStack(spacing: 10) {
                FavoritesArt(size: 230).shadow(radius: 12, y: 6)
                Text("Favorite Songs").font(.title2.bold())
                if !editing {
                    CoverPlayButtons(songs: songs, playlistId: FavoritesPlaylist.id).padding(.top, 4)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.bottom, 8)
            .modifier(CoverHeaderRow())
            .selectionDisabled()
            ForEach(Array(songs.enumerated()), id: \.element.id) { i, song in
                SongRow(song: song, around: neighbors(songs, i)) { player.play(songs, startAt: i, playlistId: FavoritesPlaylist.id) }
                    .tag(song.id)
                    .moveDisabled(!model.lists.startsRun(songs, i))
            }
            // Songs move only in Edit, with the handles (see the playlist page).
            .onMove(perform: editing ? { from, to in model.lists.moveFavorites(from: from, to: to) } : nil)
            .onDelete { offsets in model.lists.setFavorite(offsets.map { songs[$0] }, false) }
            if !editing {
                AddMusicButton { addingMusic = true }
                CoverFootnote(text: songs.isEmpty ? "Star songs anywhere (or tap Add Music) to keep them here." : lengthText(songs))
                    .selectionDisabled()
            }
        }
        .listStyle(.plain)
        .environment(\.editMode, .constant(editing ? .active : .inactive))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button(editing ? "Done" : "Edit") { withAnimation { editing.toggle(); selection = [] } }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button { ui.addToPlaylist = songs } label: { Label("Add to Playlist…", systemImage: "text.badge.plus") }
                    Button { player.playNext(songs) } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                    Button { player.addToQueue(songs) } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
                    if let seed = songs.randomElement() {
                        Button { Task { await Radio.start(from: seed) } } label: { Label("Start Radio", systemImage: "dot.radiowaves.left.and.right") }
                    }
                } label: { Image(systemName: "ellipsis") }
            }
        }
        .coverPage(.color(model.settings.accent.color), solid: editing)
        .safeAreaInset(edge: .bottom) {
            if editing {
                SelectionBar(ids: songs.map(\.id).filter { selection.contains($0) }) { editing = false; selection = [] }
            }
        }
        .sheet(isPresented: $addingMusic) { AddMusicSheet(playlistId: FavoritesPlaylist.id) }
    }
}

/// Name, description and image of a playlist.
struct PlaylistEditSheet: View {
    let playlist: Playlist
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var description = ""
    @State private var pick: PhotosPickerItem? = nil
    @State private var newArt: Data? = nil
    @State private var removeArt = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack {
                        Spacer()
                        VStack(spacing: 10) {
                            if let newArt, let ui = UIImage(data: newArt) {
                                Image(uiImage: ui).resizable().scaledToFill().frame(width: 160, height: 160).clipShape(RoundedRectangle(cornerRadius: 10))
                            } else {
                                PlaylistArtView(playlist: removeArt ? Playlist(id: playlist.id, name: playlist.name, songIds: playlist.songIds) : playlist, size: 160)
                            }
                            PhotosPicker("Choose Image", selection: $pick, matching: .images)
                            if playlist.art != nil || newArt != nil {
                                Button("Use First Song's Cover", role: .destructive) { newArt = nil; removeArt = true }
                            }
                        }
                        Spacer()
                    }
                }
                Section {
                    TextField("Name", text: $name)
                    TextField("Description", text: $description, axis: .vertical)
                }
            }
            .navigationTitle("Edit Playlist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        model.lists.editPlaylist(playlist.id, name: name, description: description, art: newArt, removeArt: removeArt)
                        dismiss()
                    }
                }
            }
            .onAppear { name = playlist.name; description = playlist.description }
            .onChange(of: pick) { _, item in
                Task {
                    if let data = try? await item?.loadTransferable(type: Data.self) {
                        newArt = smallJPEG(data)
                        removeArt = false
                    }
                }
            }
        }
    }
}

/// A playlist image made small (600 px JPEG), as server sync sends it.
func smallJPEG(_ data: Data, maxSide: CGFloat = 600) -> Data? {
    guard let image = UIImage(data: data) else { return nil }
    let scale = min(1, maxSide / max(image.size.width, image.size.height))
    let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
    let renderer = UIGraphicsImageRenderer(size: size)
    return renderer.jpegData(withCompressionQuality: 0.85) { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
}

/// Add Music: search the library and tap to add (✓ when added), like Apple Music's.
struct AddMusicSheet: View {
    let playlistId: String
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    var body: some View {
        NavigationStack {
            let isFavorites = playlistId == FavoritesPlaylist.id
            let inPlaylist = isFavorites ? model.lists.favoriteIds : Set(model.lists.playlist(playlistId)?.songIds ?? [])
            let q = query.trimmingCharacters(in: .whitespaces).lowercased()
            let results: [Song] = q.isEmpty ? model.lists.recentlyAdded : model.library.songs.filter {
                $0.title.lowercased().contains(q) || $0.artist.lowercased().contains(q) || $0.album.lowercased().contains(q)
            }.prefix(200).map { $0 }
            List(results) { song in
                HStack(spacing: 12) {
                    ArtworkView(song: song, size: 44)
                    VStack(alignment: .leading) {
                        Text(song.title).lineLimit(1)
                        Text(song.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Spacer()
                    Button {
                        if isFavorites { model.lists.toggleFavorite(song) }
                        else if inPlaylist.contains(song.id) { model.lists.removeFromPlaylist(playlistId, [song.id]) } else { model.lists.addToPlaylist(playlistId, [song.id]) }
                    } label: {
                        Image(systemName: inPlaylist.contains(song.id) ? "checkmark.circle.fill" : "plus.circle")
                            .font(.title2).foregroundStyle(model.settings.accent.color)
                    }
                    .buttonStyle(.plain)
                }
            }
            .listStyle(.plain)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Songs, artists, albums")
            .navigationTitle(q.isEmpty ? "Recently Added" : "Add Music")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}

extension Song {
    /// A playlist's search box: every typed word is in the title, artist or album (any case).
    func matches(_ query: String) -> Bool {
        let text = "\(title) \(artist) \(album)".lowercased()
        return query.lowercased().split(separator: " ").allSatisfy { text.contains($0) }
    }
}
