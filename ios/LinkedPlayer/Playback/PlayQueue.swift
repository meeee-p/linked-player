import Foundation
import LinkedCore

enum RepeatMode: String, Codable { case off, all, one }

/// Up Next's shuffle: off, shuffle, or smart shuffle (artists spread out). Linked songs stay together either way.
enum QueueShuffle: String, Codable { case off, shuffle, smart }

/// The queue: the songs in the order they play (the ones already played too), which one is playing,
/// shuffle and repeat. Plain data; the [Player] plays it.
struct PlayQueue {
    private(set) var songs: [Song] = []
    var index = 0
    var repeatMode: RepeatMode = .off
    private(set) var shuffle: QueueShuffle = .off
    /// The songs in the order they were before shuffling, to go back to.
    private var unshuffled: [Song]?
    /// The playlist it came from, so that playlist's own links count when shuffling Up Next.
    private(set) var playlistId: String?

    init() {}

    /// [songs] to play from [index]; shuffled ones come with their order before ([unshuffled]).
    init(_ songs: [Song], from index: Int = 0, playlistId: String?, repeatMode: RepeatMode, shuffle: QueueShuffle = .off, unshuffled: [Song]? = nil) {
        (self.songs, self.index, self.playlistId, self.repeatMode, self.shuffle, self.unshuffled) = (songs, index, playlistId, repeatMode, shuffle, unshuffled)
    }

    var isEmpty: Bool { songs.isEmpty }
    var current: Song? { songs.indices.contains(index) ? songs[index] : nil }
    var upNext: [Song] { index + 1 < songs.count ? Array(songs[(index + 1)...]) : [] }

    /// The song that follows when you skip ahead.
    var following: Int? {
        if index + 1 < songs.count { return index + 1 }
        return repeatMode == .all && !songs.isEmpty ? 0 : nil
    }

    /// The song that plays after this one: the same one again with Repeat One.
    var nextIndex: Int? { repeatMode == .one && !songs.isEmpty ? index : following }

    // MARK: Changing it

    // Places are places in [songs]. One that isn't up next any more (that song just started) is left alone.
    private func isUpNext(_ place: Int) -> Bool { place > index && place < songs.count }

    mutating func insertNext(_ new: [Song]) {
        songs.insert(contentsOf: new, at: min(index + 1, songs.count))
        unshuffled?.append(contentsOf: new)
    }

    mutating func append(_ new: [Song]) {
        songs.append(contentsOf: new)
        unshuffled?.append(contentsOf: new)
    }

    mutating func remove(_ places: IndexSet) {
        let gone = places.filteredIndexSet(includeInteger: isUpNext)
        for i in gone { // (a song can be queued twice)
            if let at = unshuffled?.firstIndex(where: { $0.id == songs[i].id }) { unshuffled?.remove(at: at) }
        }
        songs.remove(atOffsets: gone)
    }

    mutating func move(from: IndexSet, to: Int) {
        songs.move(fromOffsets: from.filteredIndexSet(includeInteger: isUpNext), toOffset: min(max(to, index + 1), songs.count))
    }

    /// Gathers the songs at [picked] (in the order picked) after the first one picked.
    mutating func gather(_ picked: [Int]) {
        var rest = upNext
        let picked = picked.filter(isUpNext).map { $0 - index - 1 }
        guard picked.count >= 2 else { return }
        for move in QueueLink.shared.moves(size: Int32(rest.count), picked: picked.map { KotlinInt(int: Int32($0)) }) {
            guard let from = move.first?.intValue, let to = move.second?.intValue else { continue }
            rest.insert(rest.remove(at: from), at: to)
        }
        songs = songs[...index] + rest
    }

    /// Reshuffles what's after the playing song, or puts the queue back in its order from before. [group]:
    /// the playing song's linked group; the rest of it stays right after it.
    mutating func setShuffle(_ mode: QueueShuffle, group: [String], shuffled: ([Song]) -> [Song]) {
        shuffle = mode
        guard let playing = current else { return }
        if mode == .off {
            if let original = unshuffled, let at = original.firstIndex(where: { $0.id == playing.id }) {
                (songs, index) = (Array(original[at...]), 0)
            }
            unshuffled = nil
            return
        }
        if unshuffled == nil { unshuffled = songs }
        let rest = Array(group.drop { $0 != playing.id }.dropFirst())
        let linked = upNext.filter { rest.contains($0.id) }.sorted(byKey: { rest.firstIndex(of: $0.id) ?? 0 }, by: <)
        let others = upNext.filter { !rest.contains($0.id) }
        (songs, index) = ([playing] + linked + shuffled(others), 0)
    }

    // MARK: Kept for the next time the app opens

    struct Saved: Codable {
        var ids: [String]
        var index: Int
        var position: Double
        var repeatMode: RepeatMode
        var shuffle: QueueShuffle
        var playlistId: String?
        /// The queue before it was shuffled, for turning shuffle off.
        var original: [String]?
    }

    func saved(at position: Double) -> Saved {
        Saved(ids: songs.map(\.id), index: index, position: position, repeatMode: repeatMode, shuffle: shuffle, playlistId: playlistId, original: unshuffled?.map(\.id))
    }

    /// The saved queue, and where to go on in its song; nil when none of its songs are there any more.
    /// Songs that are gone shift the rest, and the saved position only counts for the saved song.
    static func restore(_ saved: Saved, find: (String) -> Song?) -> (queue: PlayQueue, position: Double)? {
        let found = saved.ids.map(find)
        let songs = found.compactMap { $0 }
        guard !songs.isEmpty else { return nil }
        let spot = SavedPlace.shared.resumeAt(kept: found.map { KotlinBoolean(bool: $0 != nil) }, index: Int32(max(0, saved.index)))
        let queue = PlayQueue(songs, from: Int(spot.index), playlistId: saved.playlistId, repeatMode: saved.repeatMode, shuffle: saved.shuffle,
                              unshuffled: saved.original?.compactMap(find))
        return (queue, spot.same ? saved.position : 0)
    }
}
