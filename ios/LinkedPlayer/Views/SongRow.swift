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
    var action: () -> Void

    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player

    var body: some View {
        let group = model.group(of: song.id, playlistId: playlistId)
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
                            Image(systemName: "waveform").foregroundStyle(model.accent.color)
                                .symbolEffect(.variableColor.iterative, isActive: player.isPlaying)
                        } else {
                            Text(n > 0 ? "\(n)" : "").foregroundStyle(.secondary)
                        }
                    }
                    .frame(width: 26)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(song.title).lineLimit(1).foregroundStyle(playing && !showArt ? model.accent.color : .primary)
                    if detail != nil || !hideArtist {
                        Text(detail ?? song.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
                Spacer(minLength: 4)
                if model.isFavorite(song) {
                    Image(systemName: "star.fill").font(.caption2).foregroundStyle(model.accent.color)
                }
                if !song.isDevice && model.useDeviceLibrary && !model.deviceSongs.isEmpty {
                    Image(systemName: "icloud").font(.caption2).foregroundStyle(.secondary)
                }
            }
            .contentShape(Rectangle())
        }
        .opacity(model.canPlay(song) ? 1 : 0.4)
        .buttonStyle(.plain)
        .listRowBackground(group.map { LinkBarBackground(color: groupColor($0, model), grouped: grouped) })
        .contextMenu {
            SongMenu(song: song, playlistId: playlistId, hideAlbumLink: hideAlbumLink) {
                player.fromHereOnce = true
                action()
            }
        }
        .swipeActions(edge: .leading) {
            Button { player.playNext(model.withGroup(song, playlistId: playlistId)) } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                .tint(.indigo)
            Button { player.addToQueue(model.withGroup(song, playlistId: playlistId)) } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
                .tint(.orange)
        }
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
            Button(role: .destructive) { model.removeFromPlaylist(pid, [song.id]) } label: { Label("Remove from Playlist", systemImage: "minus.circle") }
            Divider()
        }
        if let playFromHere, let g = model.group(of: song.id, playlistId: playlistId), g.songIds.first != song.id {
            // Tapping a linked song plays its group from the top; this starts right at this song.
            Button { playFromHere() } label: { Label("Play from Here", systemImage: "play") }
        }
        Button { ui.addToPlaylistExcept = playlistId; ui.addToPlaylist = [song] } label: {
            Label(playlistId == nil ? "Add to Playlist…" : "Add to Another Playlist…", systemImage: "text.badge.plus")
        }
        Button { player.playNext(model.withGroup(song, playlistId: playlistId)) } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
        Button { player.addToQueue(model.withGroup(song, playlistId: playlistId)) } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
        if model.group(of: song.id, playlistId: playlistId) != nil {
            // A linked song can also be queued on its own.
            Button { player.addToQueue([song]) } label: { Label("Add Just This Song to Queue", systemImage: "music.note") }
        }
        Button { model.toggleFavorite(song) } label: {
            Label(model.isFavorite(song) ? "Unfavorite" : "Favorite", systemImage: model.isFavorite(song) ? "star.slash" : "star")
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
                ForEach(model.sortedPlaylists.filter { $0.id != except }) { p in
                    Button {
                        model.addToPlaylist(p.id, songs.map(\.id))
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
                Button("Create") { model.createPlaylist(name: newName, songIds: songs.map(\.id)); dismiss() }
                Button("Cancel", role: .cancel) {}
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// A linked group's bar down the left edge of a row. It fills the row's whole height (the row's
/// background, not its content), so linked songs next to each other show one unbroken bar.
struct LinkBarBackground: View {
    let color: Color
    var grouped = false

    var body: some View {
        ZStack(alignment: .leading) {
            grouped ? Color(.secondarySystemGroupedBackground) : Color(.systemBackground)
            Rectangle().fill(color).frame(width: 4).padding(.leading, 6)
        }
    }
}
