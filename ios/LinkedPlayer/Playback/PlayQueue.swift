import Foundation
import LinkedCore

enum RepeatMode: String, Codable { case off, all, one }

/// Up Next's shuffle: off, shuffle, or smart shuffle (artists spread out). Linked songs stay together either way.
enum QueueShuffle: String, Codable { case off, shuffle, smart }

/// The queue: the songs in the order they play (the ones already played too), which one is playing,
/// shuffle and repeat. What's up next has two parts: the Queue (songs added by hand) and Continue Playing (what
/// you started); :core's `HandQueue` says where they go. Plain data; the [Player] plays it.
struct PlayQueue {
    private(set) var songs: [Song] = []
    /// For each song, whether it was added by hand (Play Next, Add to Queue).
    private var byHand: [Bool] = []
    private(set) var index = 0
    var repeatMode: RepeatMode = .off
    private(set) var shuffle: QueueShuffle = .off
    /// Continue Playing in the order it was before shuffling, to go back to.
    private var unshuffled: [Song]?
    /// The playlist it came from, so that playlist's own links count when shuffling Up Next.
    private(set) var playlistId: String?

    init() {}

    /// [songs] to play from [index]; shuffled ones come with their order before ([unshuffled]).
    init(_ songs: [Song], from index: Int = 0, playlistId: String?, repeatMode: RepeatMode, shuffle: QueueShuffle = .off, unshuffled: [Song]? = nil) {
        (self.songs, self.index, self.playlistId, self.repeatMode, self.shuffle, self.unshuffled) = (songs, index, playlistId, repeatMode, shuffle, unshuffled)
        byHand = songs.map { _ in false }
    }

    var isEmpty: Bool { songs.isEmpty }
    var current: Song? { songs.indices.contains(index) ? songs[index] : nil }
    var upNext: [Song] { index + 1 < songs.count ? Array(songs[(index + 1)...]) : [] }

    /// The Queue among [upNext]: [lead] songs of the playing linked group come before it, then its [queued] songs.
    var parts: (lead: Int, queued: Int) {
        let parts = HandQueue.shared.parts(byHand: marks, index: Int32(index))
        return (Int(parts.lead), Int(parts.queued))
    }

    private var marks: [KotlinBoolean] { byHand.map { KotlinBoolean(bool: $0) } }

    /// The song that follows when you skip ahead (around again: not one added by hand, those play once).
    var following: Int? {
        if index + 1 < songs.count { return index + 1 }
        return repeatMode == .all && !songs.isEmpty ? byHand.firstIndex(of: false) ?? 0 : nil
    }

    /// The song that plays after this one: the same one again with Repeat One.
    var nextIndex: Int? { repeatMode == .one && !songs.isEmpty ? index : following }

    // MARK: Changing it

    // Places are places in [songs]. One that isn't up next any more (that song just started) is left alone.
    private func isUpNext(_ place: Int) -> Bool { place > index && place < songs.count }

    /// Puts songs in the Queue, at its start ([next]) or its end. [group]: the playing song's linked group, which finishes first.
    mutating func add(_ new: [Song], next: Bool, group: [String]) {
        let at = HandQueue.shared.place(ids: songs.map(\.id), byHand: marks, index: Int32(index), group: group, next: next)
        songs.insert(contentsOf: new, at: Int(at))
        byHand.insert(contentsOf: new.map { _ in true }, at: Int(at))
    }

    /// Something else was started: what's still in the Queue of [old] stays in it.
    mutating func keepQueue(of old: PlayQueue, group: [String]) {
        let (lead, queued) = old.parts
        add(Array(old.upNext.dropFirst(lead).prefix(queued)), next: true, group: group)
    }

    /// A song from History, to play right now.
    mutating func insertAgain(_ song: Song) {
        let at = min(index + 1, songs.count)
        songs.insert(song, at: at)
        byHand.insert(false, at: at)
        addToOrder(at)
    }

    /// Goes to the song at [place]; the Queue comes after it (and the rest of its linked [group]).
    mutating func go(to place: Int, group: [String]) {
        guard songs.indices.contains(place) else { return }
        for m in HandQueue.shared.moves(ids: songs.map(\.id), byHand: marks, from: Int32(index), to: Int32(place), group: group) {
            let (from, until, to) = (Int(m.from), Int(m.until), Int(m.to))
            let block = (songs[from..<until], byHand[from..<until])
            songs.removeSubrange(from..<until)
            byHand.removeSubrange(from..<until)
            songs.insert(contentsOf: block.0, at: to)
            byHand.insert(contentsOf: block.1, at: to)
            // The Queue was before this song, and is after it now.
            if place > index { index = place - (until - from); return }
        }
        index = place
    }

    /// Goes on to [next] (one of [following], [nextIndex]). Around again, the songs added by hand are gone: they've been played.
    mutating func goOn(to next: Int) {
        if next < index {
            let stays = songs.indices.filter { !byHand[$0] || $0 == next }
            (songs, byHand, index) = (stays.map { songs[$0] }, stays.map { byHand[$0] }, 0)
        } else {
            index = next
        }
    }

    mutating func remove(_ places: IndexSet) {
        let gone = places.filteredIndexSet(includeInteger: isUpNext)
        for i in gone where !byHand[i] { // (a song can be queued twice)
            if let at = unshuffled?.firstIndex(where: { $0.id == songs[i].id }) { unshuffled?.remove(at: at) }
        }
        songs.remove(atOffsets: gone)
        byHand.remove(atOffsets: gone)
    }

    /// Empties the Queue; Continue Playing stays.
    mutating func clearQueue() {
        let (lead, queued) = parts
        remove(IndexSet(integersIn: index + 1 + lead ..< index + 1 + lead + queued))
    }

    /// Moves the song at [from] to [to] (counted without it), into the Queue ([hand]) or into Continue Playing.
    mutating func move(_ from: Int, to: Int, byHand hand: Bool) {
        guard isUpNext(from) else { return }
        let at = min(max(to, index + 1), songs.count - 1)
        songs.insert(songs.remove(at: from), at: at)
        byHand.insert(byHand.remove(at: from), at: at)
        mark(at, hand)
    }

    /// Puts a song in the Queue, or takes it out. Continue Playing's own order (shuffle off) follows.
    private mutating func mark(_ i: Int, _ hand: Bool) {
        guard byHand[i] != hand else { return }
        byHand[i] = hand
        if !hand { addToOrder(i) } else if let at = unshuffled?.firstIndex(where: { $0.id == songs[i].id }) { unshuffled?.remove(at: at) }
    }

    /// The song at [i] is new in Continue Playing: in its own order (shuffle off) it goes after the same song as here. (At the
    /// end, turning shuffle off while it plays would leave nothing after it.)
    private mutating func addToOrder(_ i: Int) {
        guard let original = unshuffled else { return }
        var before: Int?
        for k in songs.indices.prefix(i).reversed() where !byHand[k] && before == nil {
            before = original.firstIndex { $0.id == songs[k].id }
        }
        unshuffled?.insert(songs[i], at: before.map { $0 + 1 } ?? 0)
    }

    /// Gathers the songs at [picked] (in the order picked) after the first one picked: in the Queue, if that one is.
    mutating func gather(_ picked: [Int]) {
        let first = index + 1
        let picked = picked.filter(isUpNext)
        guard picked.count >= 2 else { return }
        let hand = byHand[picked[0]]
        for i in picked { mark(i, hand) }
        for move in QueueLink.shared.moves(size: Int32(songs.count - first), picked: picked.map { KotlinInt(int: Int32($0 - first)) }) {
            guard let from = move.first?.intValue, let to = move.second?.intValue else { continue }
            songs.insert(songs.remove(at: first + from), at: first + to)
            byHand.insert(byHand.remove(at: first + from), at: first + to)
        }
    }

    /// Reshuffles Continue Playing after the playing song, or puts it back in its order from before; the Queue stays as
    /// it is. [group]: the playing song's linked group; the rest of it stays right after it.
    mutating func setShuffle(_ mode: QueueShuffle, group: [String], shuffled: ([Song]) -> [Song]) {
        shuffle = mode
        guard let playing = current else { return }
        let old = self
        let rest = songs.indices.filter { isUpNext($0) && !byHand[$0] }.map { songs[$0] }
        var next: [Song]
        if mode == .off {
            guard let original = unshuffled else { return }
            unshuffled = nil
            next = backInOrder(original, rest)
        } else {
            if unshuffled == nil { unshuffled = songs.indices.filter { !byHand[$0] }.map { songs[$0] } }
            let after = Array(group.drop { $0 != playing.id }.dropFirst())
            next = rest.filter { after.contains($0.id) }.sorted(byKey: { after.firstIndex(of: $0.id) ?? 0 }, by: <)
            next += shuffled(rest.filter { !after.contains($0.id) })
        }
        (songs, byHand, index) = ([playing] + next, [byHand[index]] + next.map { _ in false }, 0)
        keepQueue(of: old, group: group)
    }

    /// What follows in the [original] order, from the last song of it that played (the playing one can be from the Queue).
    /// If none of it did, the [rest] in that order.
    private func backInOrder(_ original: [Song], _ rest: [Song]) -> [Song] {
        let place = { (song: Song) in original.firstIndex { $0.id == song.id } }
        for i in songs.indices.prefix(index + 1).reversed() where !byHand[i] {
            if let at = place(songs[i]) { return Array(original[(at + 1)...]) }
        }
        return rest.sorted(byKey: { place($0) ?? Int.max }, by: <)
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
        /// The places of the songs added by hand (nil: saved before there was a Queue).
        var byHand: [Int]?
    }

    func saved(at position: Double) -> Saved {
        Saved(ids: songs.map(\.id), index: index, position: position, repeatMode: repeatMode, shuffle: shuffle, playlistId: playlistId, original: unshuffled?.map(\.id),
              byHand: byHand.indices.filter { byHand[$0] })
    }

    /// The saved queue, and where to go on in its song; nil when none of its songs are there any more.
    /// Songs that are gone shift the rest, and the saved position only counts for the saved song.
    static func restore(_ saved: Saved, find: (String) -> Song?) -> (queue: PlayQueue, position: Double)? {
        let found = saved.ids.map(find)
        let songs = found.compactMap { $0 }
        guard !songs.isEmpty else { return nil }
        let spot = SavedPlace.shared.resumeAt(kept: found.map { KotlinBoolean(bool: $0 != nil) }, index: Int32(max(0, saved.index)))
        var queue = PlayQueue(songs, from: Int(spot.index), playlistId: saved.playlistId, repeatMode: saved.repeatMode, shuffle: saved.shuffle,
                              unshuffled: saved.original?.compactMap(find))
        queue.byHand = found.indices.filter { found[$0] != nil }.map { saved.byHand?.contains($0) ?? false }
        return (queue, spot.same ? saved.position : 0)
    }
}
