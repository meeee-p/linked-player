import SwiftUI

struct PlaylistPage: View {
    let playlistId: String
    @Environment(AppModel.self) private var model
    @Environment(UIState.self) private var ui
    @State private var editingInfo = false
    @State private var showMissing = false
    @State private var query = ""

    var body: some View {
        if let p = model.lists.playlist(playlistId) {
            let songs = model.library.songs(p.songIds)
            SongListPage(id: p.id, linksOf: p.id, songs: songs, query: query, cover: .playlist(p)) {
                PlaylistArtView(playlist: p, size: 230).shadow(radius: 12, y: 6)
                    .onTapGesture { editingInfo = true }
                Text(p.name).font(.title2.bold()).multilineTextAlignment(.center)
                if !p.description.isEmpty { SoftText(text: p.description).font(.subheadline).multilineTextAlignment(.center) }
            } end: {
                let missing = Set(p.songIds).count - songs.count
                if missing > 0 { MissingSongsButton(count: missing) { showMissing = true } }
            } menu: {
                FavoriteItem(on: p.favorite) { model.lists.toggleFavorite(playlist: p.id) }
                Button { editingInfo = true } label: { Label("Edit Name and Image", systemImage: "pencil") }
                QueueItems(songs: songs, playlistId: p.id)
                RadioItem(songs: songs)
                Divider()
                Button(role: .destructive) { ui.libraryPath.removeLast(); model.lists.deletePlaylist(p.id) } label: { Label("Delete Playlist", systemImage: "trash") }
            } move: { from, to in
                model.lists.moveInPlaylist(p.id, from: from, to: to)
            } remove: { gone in
                model.lists.removeFromPlaylist(p.id, Set(gone.map(\.id)))
            }
            .sheet(isPresented: $editingInfo) { PlaylistEditSheet(playlist: p) }
            .sheet(isPresented: $showMissing) { MissingSongsView(playlistId: p.id) }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "Search this playlist")
        } else {
            ContentUnavailableView("Playlist not found", systemImage: "music.note.list")
        }
    }
}

/// Favorite Songs, as a playlist: the star on any song adds it here (and removes it), it can't be deleted,
/// and links made here are library-wide (so they also count everywhere else).
struct FavoritesPage: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let songs = model.lists.favoriteSongs
        SongListPage(id: Playlist.favorites, linksOf: nil, songs: songs, cover: .color(model.settings.accent.color),
                     whenEmpty: "Star songs anywhere (or tap Add Music) to keep them here.") {
            FavoritesArt(size: 230).shadow(radius: 12, y: 6)
            Text("Favorite Songs").font(.title2.bold())
        } end: {
        } menu: {
            QueueItems(songs: songs)
            RadioItem(songs: songs)
        } move: { from, to in
            model.lists.moveFavorites(from: from, to: to)
        } remove: { gone in
            model.lists.setFavorite(gone, false)
        }
    }
}

/// A playlist's page: its cover and Play on top, its songs, then Add Music and how long it is, all in the
/// cover's colors. Edit selects songs and moves them.
private struct SongListPage<Top: View, End: View, MenuItems: View>: View {
    /// What it plays as.
    let id: String
    /// The playlist whose links count, or nil for the library-wide ones.
    let linksOf: String?
    let songs: [Song]
    /// The search box: only matching songs show (title, artist or album).
    var query = ""
    let cover: CoverSource
    var whenEmpty: String? = nil
    @ViewBuilder let top: Top
    @ViewBuilder let end: End
    @ViewBuilder let menu: MenuItems
    let move: (IndexSet, Int) -> Void
    let remove: ([Song]) -> Void
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @State private var editing = false
    @State private var selection = Set<String>()
    @State private var addingMusic = false

    var body: some View {
        let search = SearchText(query)
        let onlyPlayable = model.library.offline && model.settings.onlyPlayable && songs.contains(where: model.library.canPlay)
        let all = search.isEmpty && !onlyPlayable
        let shown = all ? songs : songs.filter { (search.isEmpty || search.finds($0.title, $0.artist, $0.album)) && (!onlyPlayable || model.library.canPlay($0)) }
        List(selection: $selection) {
            VStack(spacing: 10) {
                top
                if !editing { CoverPlayButtons(songs: songs, playlistId: id).padding(.top, 4) }
                OfflineSongs(songs: songs)
            }
            .padding(.bottom, 8)
            .modifier(CoverHeaderRow())
            .selectionDisabled()
            ForEach(Array(shown.enumerated()), id: \.element.id) { i, song in
                SongRow(song: song, playlistId: linksOf, around: neighbors(shown, i)) { player.play(songs, startAt: songs.firstIndex(of: song) ?? i, playlistId: id) }
                    .tag(song.id)
                    // One drag handle per linked group, on its first song: the group moves as one.
                    .moveDisabled(!all || !model.lists.startsRun(songs, i, playlistId: linksOf))
            }
            // Songs move only in Edit (with the handles), as in Apple Music: a long-press that
            // also starts a drag turned too many presses into taps that played a song.
            .onMove(perform: editing && all ? move : nil)
            .onDelete { offsets in remove(offsets.map { shown[$0] }) }
            if !search.isEmpty && shown.isEmpty {
                CoverFootnote(text: "No songs match \"\(query)\"").selectionDisabled()
            }
            if !editing && search.isEmpty {
                AddMusicButton { addingMusic = true }
                CoverFootnote(text: songs.isEmpty ? whenEmpty ?? lengthText(songs) : lengthText(songs)).selectionDisabled()
                end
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
                Menu { menu } label: { Image(systemName: "ellipsis") }
            }
        }
        .coverPage(cover, solid: editing)
        .safeAreaInset(edge: .bottom) {
            if editing {
                SelectionBar(ids: songs.map(\.id).filter { selection.contains($0) }, playlistId: linksOf) { editing = false; selection = [] }
            }
        }
        .sheet(isPresented: $addingMusic) { AddMusicSheet(playlistId: id) }
    }
}

/// Offline, when a playlist has songs that can't play now: how many can, and a button to show only those
/// (when none can, they all show, dimmed).
private struct OfflineSongs: View {
    let songs: [Song]
    @Environment(AppModel.self) private var model
    @Environment(\.pageColors) private var colors

    var body: some View {
        let playable = model.library.playable(songs).count
        if playable < songs.count {
            HStack(spacing: 12) {
                Image(systemName: "icloud.slash").foregroundStyle(colors.soft)
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.library.offlineReason).font(.subheadline)
                    Text(playable == 0 ? "None of these songs can play" : "\(playable) of \(songCount(songs.count)) can play")
                        .font(.footnote).foregroundStyle(colors.soft)
                }
                Spacer()
                if playable > 0 {
                    Button(model.settings.onlyPlayable ? "Show all" : "Show only these") {
                        Haptics.tap()
                        withAnimation { model.settings.onlyPlayable.toggle() }
                    }
                    .font(.subheadline.weight(.medium)).buttonStyle(.borderless)
                    .foregroundStyle(colors.accent(model.settings.accent.color))
                }
            }
            .padding(.top, 4)
        }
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

/// "3 songs can't be found ›" at the end of a playlist: tap to see what they were, and remove or replace them.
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
