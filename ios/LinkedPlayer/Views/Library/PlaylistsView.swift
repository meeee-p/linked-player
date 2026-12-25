import SwiftUI

struct PlaylistsView: View {
    @Environment(AppModel.self) private var model
    @State private var naming = false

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
            ForEach(SmartList.allCases) { list in
                NavigationLink(value: Route.smart(list)) {
                    HStack(spacing: 12) {
                        Image(systemName: list.icon).font(.title2).foregroundStyle(.white)
                            .frame(width: 56, height: 56)
                            .background(model.settings.accent.color.gradient, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                        Text(list.rawValue)
                    }
                }
            }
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
        .newPlaylist($naming)
    }
}
