import Foundation

/// Song radio: songs like this one from the server (Navidrome asks Last.fm), or the same artist
/// and genre from the library when the server has fewer than 5. Linked groups come whole and in order.
@MainActor
enum Radio {
    static func start(from seed: Song) async {
        let (library, lists) = (AppModel.shared.library, AppModel.shared.lists)
        var picked: [Song] = []
        if let c = AppModel.shared.server.config, let server = library.serverSong(seed),
           let ids = try? await Subsonic.similarSongs(c, songId: server.id) {
            picked = library.songs(ids).filter { $0.id != seed.id }
        }
        if picked.count < 5 {
            let artist = nameKey(seed.libraryArtist)
            let others = library.songs.filter { $0.id != seed.id }
            let sameArtist = others.filter { nameKey($0.libraryArtist) == artist }
            let sameGenre = seed.genre.isEmpty ? [] : others.filter { $0.genre == seed.genre }
            picked = Array((sameArtist.shuffled() + sameGenre.shuffled()).prefix(60))
        }
        Player.shared.play(lists.withGroups([seed.id] + picked.map(\.id)))
        Snack.show(picked.isEmpty ? "Nothing similar found" : "Radio from \(seed.title)")
    }
}
