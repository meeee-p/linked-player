import SwiftUI

/// A song's (or album's) cover, with a soft placeholder while it loads.
struct ArtworkView: View {
    let song: Song?
    var size: CGFloat
    var corner: CGFloat = 6
    @State private var image: UIImage? = nil

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: corner, style: .continuous).fill(Color.secondary.opacity(0.15))
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Image(systemName: "music.note").font(.system(size: size * 0.35)).foregroundStyle(.secondary)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
        .task(id: song?.id) {
            guard let song else { image = nil; return }
            let px = Int(size * UIScreen.main.scale)
            image = ArtworkLoader.shared.cached(song, size: px)
            if image == nil {
                let loaded = await ArtworkLoader.shared.image(for: song, size: px)
                if !Task.isCancelled { image = loaded } // another song's cover may be up by now
            }
        }
    }
}

/// A playlist's cover: its custom image, or the first song's cover.
struct PlaylistArtView: View {
    let playlist: Playlist
    var size: CGFloat
    @Environment(AppModel.self) private var model
    /// Big covers are rounder, as on an album's page.
    private var corner: CGFloat { size > 200 ? 16 : 8 }

    var body: some View {
        if let own = ArtworkLoader.shared.own(playlist) {
            Image(uiImage: own).resizable().scaledToFill()
                .frame(width: size, height: size)
                .clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
        } else {
            ArtworkView(song: playlist.songIds.lazy.compactMap { model.library.song($0) }.first, size: size, corner: corner)
        }
    }
}
