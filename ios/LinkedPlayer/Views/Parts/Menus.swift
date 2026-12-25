import SwiftUI

/// Menu items for songs, worded the same everywhere: Add to Playlist, Play Next, Add to Queue.
struct QueueItems: View {
    let songs: [Song]
    /// What goes in the queue, when that's more than [songs] (their linked groups).
    var queued: [Song]? = nil
    /// The playlist they're shown in.
    var playlistId: String? = nil
    var done: () -> Void = {}
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui

    var body: some View {
        Button { ui.addToPlaylist(songs, except: playlistId); done() } label: {
            Label(playlistId == nil ? "Add to Playlist…" : "Add to Another Playlist…", systemImage: "text.badge.plus")
        }
        Button { player.playNext(queued ?? songs); done() } label: { Label("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
        Button { player.addToQueue(queued ?? songs); done() } label: { Label("Add to Queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
    }
}

struct FavoriteItem: View {
    let on: Bool
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) { Label(on ? "Unfavorite" : "Favorite", systemImage: on ? "star.slash" : "star") }
    }
}

/// Start Radio, from a song or from one of a list.
struct RadioItem: View {
    let songs: [Song]

    var body: some View {
        if let seed = songs.randomElement() {
            Button { Task { await Radio.start(from: seed) } } label: { Label("Start Radio", systemImage: "dot.radiowaves.left.and.right") }
        }
    }
}

/// A song's menu: the same everywhere, in the same order as on Android: Remove from Playlist, Add to Playlist,
/// Play Next, Add to Queue, Favorite, Start Radio, Go to Album, Go to Artist.
struct SongMenu: View {
    let song: Song
    var playlistId: String? = nil
    var hideAlbumLink = false
    /// Plays the row's list from this song (shown for a linked song that isn't its group's first).
    var playFromHere: (() -> Void)? = nil
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui

    var body: some View {
        let group = model.lists.group(of: song.id, playlistId: playlistId)
        if let playlistId {
            Button(role: .destructive) { model.lists.removeFromPlaylist(playlistId, [song.id]) } label: { Label("Remove from Playlist", systemImage: "minus.circle") }
            Divider()
        }
        if let playFromHere, let group, group.songIds.first != song.id {
            // Tapping a linked song plays its group from the top; this starts right at this song.
            Button(action: playFromHere) { Label("Play from Here", systemImage: "play") }
        }
        QueueItems(songs: [song], queued: model.lists.withGroup(song, playlistId: playlistId), playlistId: playlistId)
        if group != nil {
            // A linked song can also be queued on its own.
            Button { player.addToQueue([song]) } label: { Label("Add Just This Song to Queue", systemImage: "music.note") }
        }
        FavoriteItem(on: model.lists.isFavorite(song)) { model.lists.toggleFavorite(song) }
        RadioItem(songs: [song])
        Divider()
        if !hideAlbumLink {
            Button { ui.open(.album(song.albumId)) } label: { Label("Go to Album", systemImage: "square.stack") }
        }
        Button { ui.open(.artist(song.libraryArtist)) } label: { Label("Go to Artist", systemImage: "music.microphone") }
    }
}

struct AlbumMenu: View {
    let album: Album
    @Environment(AppModel.self) private var model

    var body: some View {
        QueueItems(songs: album.songs)
        FavoriteItem(on: model.lists.isFavorite(album: album)) { model.lists.toggleFavorite(album: album) }
    }
}
