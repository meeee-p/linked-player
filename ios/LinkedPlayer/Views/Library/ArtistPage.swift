import SwiftUI

/// An artist, over the colors of their picture: the round picture, their name, Play / Shuffle, and their
/// albums as large covers (newest first).
struct ArtistPage: View {
    let name: String
    @Environment(AppModel.self) private var model

    var body: some View {
        if let artist = model.library.artists.first(where: { nameKey($0.name) == nameKey(name) }) {
            let albums = artist.albums.sorted { ($0.year, $0.created) > ($1.year, $1.created) }
            let songs = albums.reversed().flatMap(\.songs)
            ScrollView {
                VStack(spacing: 14) {
                    ArtworkView(song: artist.songs.first, size: 150, corner: 75)
                        .shadow(color: .black.opacity(0.2), radius: 12, y: 6)
                    Text(artist.name).font(.largeTitle.bold()).multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                    SoftText(text: (albums.count == 1 ? "1 album" : "\(albums.count) albums") + " · " + songCount(artist.songs.count))
                        .font(.subheadline)
                    PlayShuffleButtons(songs: songs)
                    LazyVGrid(columns: AlbumCell.columns, spacing: 18) {
                        ForEach(albums) { AlbumCell(album: $0, showYear: true) }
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
