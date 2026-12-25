import SwiftUI

/// A song in a list: linked-group bar, cover, title and artist, favorite star, playing bars.
/// Long-press for the song menu; swipe for Play Next / Add to Queue.
struct SongRow: View {
    let song: Song
    var showArt = true
    var trackNumber: Int? = nil
    var detail: String? = nil
    var playlistId: String? = nil
    var hideAlbumLink = false
    /// On an album's page: the artist is left out when it's the album's own.
    var hideArtist = false
    /// In an inset grouped list (cards), so the row background matches it.
    var grouped = false
    /// The songs above and below in the list ([neighbors]), so a linked group's bar stops short at
    /// the group's first and last song and two groups next to each other don't run together.
    var around: (String?, String?)? = nil
    var action: () -> Void

    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(\.pageColors) private var colors
    @Environment(\.pageSolidRows) private var solidRows

    var body: some View {
        let accent = colors.accent(model.settings.accent.color)
        let group = model.lists.group(of: song.id, playlistId: playlistId)
        let playing = player.current?.id == song.id
        Button(action: action) {
            HStack(spacing: 12) {
                if showArt {
                    ZStack {
                        ArtworkView(song: song, size: 46)
                        if playing {
                            Color.black.opacity(0.35).clipShape(RoundedRectangle(cornerRadius: 6))
                            Image(systemName: "waveform").foregroundStyle(.white)
                                .symbolEffect(.variableColor.iterative, isActive: player.isPlaying)
                        }
                    }
                    .frame(width: 46, height: 46)
                } else if let n = trackNumber {
                    Group {
                        if playing {
                            Image(systemName: "waveform").foregroundStyle(accent)
                                .symbolEffect(.variableColor.iterative, isActive: player.isPlaying)
                        } else {
                            Text(n > 0 ? "\(n)" : "").foregroundStyle(colors.soft)
                        }
                    }
                    .frame(width: 26)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(song.title).lineLimit(1).foregroundStyle(playing && !showArt ? accent : .primary)
                    if detail != nil || !hideArtist {
                        Text(detail ?? song.artist).font(.subheadline).foregroundStyle(colors.soft).lineLimit(1)
                    }
                }
                Spacer(minLength: 4)
                if model.lists.isFavorite(song) {
                    Image(systemName: "star.fill").font(.caption2).foregroundStyle(accent)
                }
                if !song.isDevice && model.settings.useDeviceLibrary && !model.library.deviceSongs.isEmpty {
                    Image(systemName: "icloud").font(.caption2).foregroundStyle(colors.soft)
                }
            }
            .contentShape(Rectangle())
        }
        .opacity(model.library.canPlay(song) ? 1 : 0.4)
        .buttonStyle(.plain)
        .listRowBackground(rowBackground(group))
        .listRowSeparatorTint(colors?.line)
        .contextMenu {
            SongMenu(song: song, playlistId: playlistId, hideAlbumLink: hideAlbumLink) {
                player.fromHereOnce = true
                action()
            }
        }
        .swipeActions(edge: .leading) {
            Button { player.playNext(model.lists.withGroup(song, playlistId: playlistId)) } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                .tint(.indigo)
            Button { player.addToQueue(model.lists.withGroup(song, playlistId: playlistId)) } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
                .tint(.orange)
        }
    }

    /// The linked group's bar, and on a page in its cover's colors no background of its own (nil: the list's usual one).
    private func rowBackground(_ group: LinkGroup?) -> AnyView? {
        let base = colors.map { solidRows ? $0.page : Color.clear }
        guard let g = group else { return base.map { AnyView($0) } }
        let same = { (id: String?) in id.map { model.lists.group(of: $0, playlistId: playlistId)?.id == g.id } ?? false }
        let color = groupColor(g, model)
        return AnyView(LinkBarBackground(color: colors?.bar(color) ?? color, grouped: grouped, base: base,
                                         first: around.map { !same($0.0) } ?? false,
                                         last: around.map { !same($0.1) } ?? false))
    }
}

/// A song's menu: the same everywhere (as on Android).
struct SongMenu: View {
    let song: Song
    var playlistId: String? = nil
    var hideAlbumLink = false
    /// Plays the row's list from this song (shown for a linked song that isn't its group's first).
    var playFromHere: (() -> Void)? = nil
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui

    // Same order everywhere (and as on Android): Remove from Playlist, Add to Playlist, Play Next,
    // Add to Queue, Favorite, Start Radio, Go to Album, Go to Artist.
    var body: some View {
        if let pid = playlistId {
            Button(role: .destructive) { model.lists.removeFromPlaylist(pid, [song.id]) } label: { Label("Remove from Playlist", systemImage: "minus.circle") }
            Divider()
        }
        if let playFromHere, let g = model.lists.group(of: song.id, playlistId: playlistId), g.songIds.first != song.id {
            // Tapping a linked song plays its group from the top; this starts right at this song.
            Button { playFromHere() } label: { Label("Play from Here", systemImage: "play") }
        }
        Button { ui.addToPlaylistExcept = playlistId; ui.addToPlaylist = [song] } label: {
            Label(playlistId == nil ? "Add to Playlist…" : "Add to Another Playlist…", systemImage: "text.badge.plus")
        }
        Button { player.playNext(model.lists.withGroup(song, playlistId: playlistId)) } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
        Button { player.addToQueue(model.lists.withGroup(song, playlistId: playlistId)) } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
        if model.lists.group(of: song.id, playlistId: playlistId) != nil {
            // A linked song can also be queued on its own.
            Button { player.addToQueue([song]) } label: { Label("Add Just This Song to Queue", systemImage: "music.note") }
        }
        Button { model.lists.toggleFavorite(song) } label: {
            Label(model.lists.isFavorite(song) ? "Unfavorite" : "Favorite", systemImage: model.lists.isFavorite(song) ? "star.slash" : "star")
        }
        Button { Task { await Radio.start(from: song) } } label: { Label("Start Radio", systemImage: "dot.radiowaves.left.and.right") }
        Divider()
        if !hideAlbumLink {
            Button { ui.showNowPlaying = false; ui.tab = .library; ui.libraryPath.append(.album(song.albumId)) } label: { Label("Go to Album", systemImage: "square.stack") }
        }
        Button { ui.showNowPlaying = false; ui.tab = .library; ui.libraryPath.append(.artist(song.libraryArtist)) } label: { Label("Go to Artist", systemImage: "music.microphone") }
    }
}

/// "Add to playlist…": pick a playlist, or make a new one with these songs.
struct AddToPlaylistSheet: View {
    let songs: [Song]
    var except: String?
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var newName = ""
    @State private var naming = false

    var body: some View {
        NavigationStack {
            List {
                Button { naming = true } label: { Label("New Playlist…", systemImage: "plus") }
                ForEach(model.lists.sortedPlaylists.filter { $0.id != except }) { p in
                    Button {
                        model.lists.addToPlaylist(p.id, songs.map(\.id))
                        dismiss()
                    } label: {
                        HStack(spacing: 12) {
                            PlaylistArtView(playlist: p, size: 44)
                            VStack(alignment: .leading) {
                                Text(p.name).foregroundStyle(.primary)
                                Text(songCount(p.songIds.count)).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
            .navigationTitle(songs.count == 1 ? "Add to Playlist" : "Add \(songs.count) Songs")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .alert("New Playlist", isPresented: $naming) {
                TextField("Name", text: $newName)
                Button("Create") { model.lists.createPlaylist(name: newName, songIds: songs.map(\.id)); dismiss() }
                Button("Cancel", role: .cancel) {}
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// The ids of the songs above and below [i] in [songs] (for a row's linked-group bar).
func neighbors(_ songs: [Song], _ i: Int) -> (String?, String?) {
    (songs.indices.contains(i - 1) ? songs[i - 1].id : nil, songs.indices.contains(i + 1) ? songs[i + 1].id : nil)
}

/// A linked group's bar down the left edge of a row. It fills the row's height (the row's
/// background, not its content), so the songs of one group show one unbroken bar; at the group's
/// first and last song it stops short with rounded ends, so two groups next to each other show a
/// gap between them (as on Windows).
struct LinkBarBackground: View {
    let color: Color
    var grouped = false
    /// Behind the bar, on a page with its own colors.
    var base: Color? = nil
    var first = false
    var last = false

    var body: some View {
        ZStack(alignment: .leading) {
            base ?? (grouped ? Color(.secondarySystemGroupedBackground) : Color(.systemBackground))
            LinkBar(color: color, width: 4, first: first, last: last).padding(.leading, 6)
        }
    }
}

/// The bar itself: inset and rounded at a group's ends.
struct LinkBar: View {
    let color: Color
    var width: CGFloat = 4
    var first = false
    var last = false

    var body: some View {
        UnevenRoundedRectangle(topLeadingRadius: first ? width / 2 : 0, bottomLeadingRadius: last ? width / 2 : 0,
                               bottomTrailingRadius: last ? width / 2 : 0, topTrailingRadius: first ? width / 2 : 0)
            .fill(color)
            .frame(width: width)
            .padding(.top, first ? 8 : 0)
            .padding(.bottom, last ? 8 : 0)
    }
}
