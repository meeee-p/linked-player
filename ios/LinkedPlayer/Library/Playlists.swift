import Foundation

extension Playlist {
    /// Favorite Songs' id, where songs play from a playlist.
    static let favorites = "favorites"
}

extension UserLists {
    var sortedPlaylists: [Playlist] { state.playlists.filter(\.favorite) + state.playlists.filter { !$0.favorite } }

    func playlist(_ id: String) -> Playlist? { state.playlists.first { $0.id == id } }

    /// The name of the playlist songs play from.
    func playlistName(_ id: String?) -> String? {
        id == Playlist.favorites ? "Favorite Songs" : id.flatMap(playlist)?.name
    }

    func changePlaylist(_ id: String, _ f: (inout Playlist) -> Void) {
        change { s in
            if let i = s.playlists.firstIndex(where: { $0.id == id }) { f(&s.playlists[i]) }
        }
    }

    func createPlaylist(name: String, songIds: [String] = []) {
        let name = name.trimmingCharacters(in: .whitespaces)
        let p = Playlist(id: UUID().uuidString.lowercased(), name: name.isEmpty ? "New Playlist" : name, songIds: songIds.unique())
        change { $0.playlists.append(p) }
        DebugLog.info("library", "Created playlist \"\(p.name)\" with \(p.songIds.count) songs")
        Snack.show("Created \(p.name)")
    }

    func deletePlaylist(_ id: String) {
        let name = playlist(id)?.name ?? "playlist"
        change { $0.playlists.removeAll { $0.id == id } }
        DebugLog.info("library", "Deleted playlist \"\(name)\"")
        Snack.show("Deleted \"\(name)\"")
    }

    func addToPlaylist(_ id: String, _ ids: [String]) {
        guard let name = playlist(id)?.name else { return }
        changePlaylist(id) { $0.songIds = ($0.songIds + ids).unique() }
        Haptics.success()
        Snack.show(ids.count == 1 ? "Added to \(name)" : "Added \(ids.count) songs to \(name)")
    }

    func removeFromPlaylist(_ id: String, _ ids: Set<String>) {
        DebugLog.info("library", "Removed \(ids.count) songs from playlist \"\(playlist(id)?.name ?? "?")\"")
        HandRemovals.note(id, ids)
        changePlaylist(id) { $0.songIds.removeAll(where: ids.contains) }
    }

    /// Puts [newId] where [oldId] was in a playlist (a song that can't be found, swapped for the library's copy).
    func replaceInPlaylist(_ id: String, _ oldId: String, with newId: String) {
        DebugLog.info("library", "Replaced a missing song in playlist \"\(playlist(id)?.name ?? "?")\"")
        func replaced(_ ids: [String]) -> [String] { ids.map { $0 == oldId ? newId : $0 }.unique() }
        changePlaylist(id) { p in
            p.songIds = replaced(p.songIds)
            p.groups = p.groups.map { g in with(g) { $0.songIds = replaced(g.songIds) } }
        }
        Snack.show("Replaced")
    }

    /// Dragging a song of the playlist on its page.
    func moveInPlaylist(_ id: String, from: IndexSet, to: Int) {
        changePlaylist(id) { $0.songIds = moved($0.songIds, shown: library.songs($0.songIds), from: from, to: to, playlistId: id) }
    }

    func editPlaylist(_ id: String, name: String, description: String, art: Data?, removeArt: Bool) {
        changePlaylist(id) { p in
            let name = name.trimmingCharacters(in: .whitespaces)
            if !name.isEmpty { p.name = name }
            p.description = description.trimmingCharacters(in: .whitespaces)
            if let art { p.art = art } else if removeArt { p.art = nil }
        }
    }

    func toggleFavorite(playlist id: String) {
        changePlaylist(id) { $0.favorite.toggle() }
        Haptics.tap()
    }
}
