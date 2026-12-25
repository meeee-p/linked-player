import Foundation

/// The library as it's shown: the server's songs and the iPhone's own, with their albums and artists. A
/// server song that's also on the iPhone shows as the iPhone's. Plain data in, plain data out.
struct Shelves {
    var songs: [Song] = []
    var songsById: [String: Song] = [:]
    var albums: [Album] = []
    var albumsById: [String: Album] = [:]
    var artists: [Artist] = []
    var serverById: [String: Song] = [:]
    /// iPhone song id → its server copy's id, and the other way round.
    var serverCopyOf: [String: String] = [:]
    var deviceCopyOf: [String: String] = [:]

    init(server: [Song] = [], device: [Song] = [], hideCopies: Bool = true) {
        var kept = server
        if hideCopies && !device.isEmpty { kept = hideCopiesOf(device, in: server) }
        serverById = server.keyed(by: \.id)
        songs = device + kept
        songsById = songs.keyed(by: \.id)

        albums = Dictionary(grouping: songs, by: \.albumId).map { id, list in
            let sorted = list.sorted { ($0.disc, $0.track, $0.title) < ($1.disc, $1.track, $1.title) }
            return Album(id: id, title: sorted[0].album, artist: sorted[0].libraryArtist, year: sorted.map(\.year).max() ?? 0, songs: sorted,
                         created: sorted.map(\.created).max() ?? .distantPast)
        }.sorted(byKey: { (nameKey($0.artist), $0.year, nameKey($0.title)) }, by: <)
        albumsById = albums.keyed(by: \.id)

        artists = Dictionary(grouping: albums) { nameKey($0.artist) }.values.map { list in
            Artist(name: list[0].artist, albums: list.sorted { $0.year < $1.year }, songs: list.flatMap(\.songs))
        }.sorted(byKey: { nameKey($0.name) }, by: <)
    }

    /// The server's songs that aren't on the iPhone too: same title, album and artist, and within 4 seconds.
    private mutating func hideCopiesOf(_ device: [Song], in server: [Song]) -> [Song] {
        var keys: [String: String] = [:] // most names come many times
        func key(_ name: String) -> String {
            if let known = keys[name] { return known }
            let made = matchKey(name)
            keys[name] = made
            return made
        }
        func artists(_ s: Song) -> Set<String> { [key(s.artist), key(s.libraryArtist)] }
        let here = Dictionary(grouping: device) { key($0.title) + "|" + key($0.album) }
        return server.filter { s in
            let copy = here[key(s.title) + "|" + key(s.album)]?.first { d in
                !artists(s).isDisjoint(with: artists(d)) && (d.duration <= 0 || s.duration <= 0 || abs(d.duration - s.duration) <= 4)
            }
            guard let copy else { return true }
            serverCopyOf[copy.id] = s.id
            deviceCopyOf[s.id] = copy.id
            return false
        }
    }
}
