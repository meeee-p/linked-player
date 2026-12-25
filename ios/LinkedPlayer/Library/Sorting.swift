import Foundation

enum SongSort: String, CaseIterable, Identifiable {
    case title = "Title", artist = "Artist", recent = "Recently Added"
    var id: String { rawValue }

    func sorted(_ list: [Song]) -> [Song] {
        switch self {
        case .title: return list.sorted(byKey: { nameKey($0.title) }, by: <)
        case .recent: return list.sorted { $0.created > $1.created }
        case .artist:
            // The album's year, not the song's: one without a year would leave its album.
            var years: [String: Int] = [:]
            for s in list { years[s.albumId] = max(years[s.albumId] ?? 0, s.year) }
            return list.sorted(byKey: { (nameKey($0.libraryArtist), years[$0.albumId] ?? 0, nameKey($0.album), $0.disc, $0.track) }, by: <)
        }
    }
}

enum AlbumSort: String, CaseIterable, Identifiable {
    case artist = "Artist", newest = "Year (Newest)", oldest = "Year (Oldest)", recent = "Recently Added"
    var id: String { rawValue }

    /// [list] as the library has it: by artist, then year.
    func sorted(_ list: [Album]) -> [Album] {
        switch self {
        case .artist: return list
        case .newest: return list.sorted { $0.year > $1.year }
        case .oldest: return list.sorted { $0.year < $1.year }
        case .recent: return list.sorted { $0.created > $1.created }
        }
    }
}

extension Array {
    /// Sorted by [key], which is worked out once for each element (making a name comparable takes a while).
    func sorted<Key>(byKey key: (Element) -> Key, by less: (Key, Key) -> Bool) -> [Element] {
        map { (key: key($0), element: $0) }.sorted { less($0.key, $1.key) }.map(\.element)
    }
}

extension Sequence where Element: Hashable {
    /// The first of each, in order.
    func unique() -> [Element] {
        var seen = Set<Element>()
        return filter { seen.insert($0).inserted }
    }
}

extension Sequence {
    /// By [key]; the first of each key.
    func keyed<Key: Hashable>(by key: (Element) -> Key) -> [Key: Element] {
        Dictionary(map { (key($0), $0) }, uniquingKeysWith: { first, _ in first })
    }
}
