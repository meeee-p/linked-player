import SwiftUI

struct AlbumPage: View {
    let albumId: String
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player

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
            Button { ui.open(.artist(album.artist)) } label: {
                Text(album.artist).font(.title3).foregroundStyle(.primary).multilineTextAlignment(.center)
            }
            .buttonStyle(.plain)
            if album.year > 0 { Text(String(album.year)).font(.subheadline).foregroundStyle(colors.soft) }
            CoverPlayButtons(songs: album.songs).padding(.top, 4).padding(.bottom, 8)
        }
        .modifier(CoverHeaderRow())
    }
}
