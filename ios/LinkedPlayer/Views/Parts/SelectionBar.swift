import SwiftUI

/// The bar at the bottom while songs are selected: Link (in the order you picked them), how
/// many, and the rest in a menu: queue, playlist, favorite.
struct SelectionBar: View {
    let ids: [String]
    var playlistId: String? = nil
    var done: () -> Void
    /// [ids] in the order they were picked.
    @State private var picked: [String] = []
    @Environment(AppModel.self) private var model

    var body: some View {
        let songs = model.library.songs(ids)
        HStack(spacing: 16) {
            Button { model.lists.link(picked, playlistId: playlistId); done() } label: { Label("Link", systemImage: "link").frame(minHeight: 44).contentShape(.rect) }
                .disabled(ids.count < 2)
            Spacer()
            Text(ids.isEmpty ? "Select songs" : songCount(ids.count)).font(.subheadline).foregroundStyle(.secondary)
            Spacer()
            Menu {
                if let playlistId {
                    Button(role: .destructive) { model.lists.removeFromPlaylist(playlistId, Set(ids)); done() } label: { Label("Remove from Playlist", systemImage: "minus.circle") }
                }
                QueueItems(songs: songs, queued: model.lists.withGroups(ids, playlistId: playlistId), playlistId: playlistId, done: done)
                Button { model.lists.setFavorite(songs, true); done() } label: { Label("Favorite", systemImage: "star") }
            } label: { Image(systemName: "ellipsis.circle").frame(width: 44, height: 44).contentShape(.rect) }
                .disabled(ids.isEmpty)
        }
        .onChange(of: ids, initial: true) { picked = picked.filter(ids.contains) + ids.filter { !picked.contains($0) } }
        .font(.headline)
        .padding(.leading, 22).padding(.trailing, 10)
        .frame(height: 52)
        // The glass itself lets taps through: beside the buttons they'd pick the song under the bar.
        .contentShape(.capsule)
        .onTapGesture {}
        .glassEffect(.regular.interactive(), in: .capsule)
        .padding(.horizontal, 16)
        .padding(.bottom, 6)
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}
