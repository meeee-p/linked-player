import Foundation

/// Song radio: songs like this one from the server (Navidrome asks Last.fm), or the same artist
/// and genre from the library when the server has fewer than 5. Linked groups come whole and in order.
@MainActor
enum Radio {
    static func start(from seed: Song) async {
        let model = AppModel.shared
        var picked: [Song] = []
        if let c = model.server, let server = model.serverSong(seed),
           let ids = try? await Subsonic.similarSongs(c, songId: server.id) {
            picked = ids.compactMap { model.song($0) }.filter { $0.id != seed.id }
        }
        if picked.count < 5 {
            let artist = nameKey(seed.libraryArtist)
            let sameArtist = model.songs.filter { nameKey($0.libraryArtist) == artist && $0.id != seed.id }
            let sameGenre = seed.genre.isEmpty ? [] : model.songs.filter { $0.genre == seed.genre && $0.id != seed.id }
            picked = Array((sameArtist.shuffled() + sameGenre.shuffled()).prefix(60))
        }
        var seen = Set<String>()
        var queue: [Song] = []
        for s in [seed] + picked {
            for member in model.withGroup(s) where seen.insert(member.id).inserted { queue.append(member) }
        }
        // The seed's own group starts at the seed.
        if let at = queue.firstIndex(where: { $0.id == seed.id }), at > 0 {
            let before = Array(queue[..<at])
            queue.removeFirst(at)
            queue.append(contentsOf: before)
        }
        Player.shared.play(queue)
        model.showSnack(picked.isEmpty ? "Nothing similar found" : "Radio from \(seed.title)")
    }
}
