import Foundation
import Observation
import LinkedCore

/// Everything you made here: favorites, playlists, links, plays and History. It's kept the same on
/// every device through the server (SyncEngine). Links and playlists have files of their own.
@Observable
@MainActor
final class UserLists {
    private static let file = "library.json"

    @ObservationIgnored let library: Library
    @ObservationIgnored let settings: Settings

    private(set) var state: LibraryState { didSet { index() } }
    /// Favorite song ids as a set, and song id → linked group (library-wide, then per playlist), so
    /// song rows don't search lists.
    private(set) var favoriteIds = Set<String>()
    private(set) var groupOf: [String: LinkGroup] = [:]
    private(set) var playlistGroupOf: [String: [String: LinkGroup]] = [:]
    /// Play counts and last-played times (seconds), from the plays.
    private(set) var playCounts: [String: Int] = [:]
    private(set) var lastPlayed: [String: Int64] = [:]

    init(_ library: Library, _ settings: Settings) {
        self.library = library
        self.settings = settings
        var saved = LibraryState()
        do {
            saved = try Files.loadChecked(LibraryState.self, Self.file) ?? saved
        } catch {
            // A damaged library file (a copy is kept) must not look like "everything was removed by
            // hand" to the next sync: without the last synced state, the sync takes the server's copy.
            SyncBase.forget()
        }
        state = saved
        index()
    }

    private func index() {
        favoriteIds = Set(state.favorites)
        func bySong(_ groups: [LinkGroup]) -> [String: LinkGroup] {
            Dictionary(groups.flatMap { g in g.songIds.map { ($0, g) } }, uniquingKeysWith: { first, _ in first })
        }
        groupOf = bySong(state.groups)
        playlistGroupOf = state.playlists.filter { !$0.groups.isEmpty }.keyed(by: \.id).mapValues { bySong($0.groups) }
    }

    // MARK: Changes

    /// Every change to the synced data goes through here: saved at once, synced a little later.
    func change(_ f: (inout LibraryState) -> Void) {
        var new = state
        f(&new)
        guard new != state else { return }
        let playsChanged = new.plays.count != state.plays.count
        // Only plays / History changed (every song does that): no hurry to sync.
        var rest = new
        (rest.plays, rest.history) = (state.plays, state.history)
        let onlyListening = rest == state
        state = new
        if playsChanged { countPlays() }
        Files.saveLater(state, Self.file)
        SyncEngine.shared.syncSoon(after: onlyListening ? 15 * 60 : 30)
    }

    /// Replaces the data with what server sync merged (no new sync for that).
    /// Returns whether it was saved.
    func replaceFromSync(_ new: LibraryState) -> Bool {
        state = new
        countPlays()
        return Files.save(state, Self.file)
    }

    /// The songs changed: plays count for the copy that's shown, and favorites, links and playlists saved
    /// under a server id point at the iPhone's copy once it has one.
    func libraryChanged() {
        countPlays()
        guard !library.deviceCopyOf.isEmpty else { return }
        func here(_ ids: [String]) -> [String] { ids.map(library.canonical).unique() }
        func here(_ groups: [LinkGroup]) -> [LinkGroup] { groups.map { g in with(g) { $0.songIds = here(g.songIds) } } }
        change { s in
            s.favorites = here(s.favorites)
            s.groups = here(s.groups)
            s.playlists = s.playlists.map { p in with(p) { $0.songIds = here(p.songIds); $0.groups = here(p.groups) } }
        }
    }

    // MARK: Favorites

    func isFavorite(_ song: Song) -> Bool { favoriteIds.contains(song.id) }
    func isFavorite(album: Album) -> Bool { state.favoriteAlbums.contains(album.id) }
    func isFavorite(artist: Artist) -> Bool { state.favoriteArtists.contains(nameKey(artist.name)) }

    var favoriteSongs: [Song] { library.songs(state.favorites) }

    func toggleFavorite(_ song: Song) { setFavorite([song], !isFavorite(song)) }

    func setFavorite(_ list: [Song], _ on: Bool) {
        let changed = list.filter { isFavorite($0) != on }
        guard !changed.isEmpty else { return }
        let ids = Set(changed.map(\.id))
        change { s in s.favorites = (on ? changed.map(\.id) : []) + s.favorites.filter { !ids.contains($0) } }
        if !on { HandRemovals.note(HandRemovals.favorites, ids) }
        for song in changed { LastFmClient.shared.loveIfWanted(song, on) }
        Haptics.tap()
        let what = changed.count == 1 ? "" : songCount(changed.count) + " "
        Snack.show(on ? "Added \(what)to Favorite Songs" : "Removed \(what)from Favorite Songs")
    }

    func toggleFavorite(album: Album) {
        change { $0.favoriteAlbums.formSymmetricDifference([album.id]) }
        Haptics.tap()
    }

    func toggleFavorite(artist: Artist) {
        change { $0.favoriteArtists.formSymmetricDifference([nameKey(artist.name)]) }
        Haptics.tap()
    }

    /// Favorite Songs, shown as a playlist: reorder it like one.
    func moveFavorites(from: IndexSet, to: Int) {
        change { s in s.favorites = moved(s.favorites, shown: favoriteSongs, from: from, to: to, playlistId: nil) }
    }

    /// [ids] with a song of the list on screen ([shown]) dragged. Linked songs move as one block (the drag
    /// handle is on the group's first song); songs that can't be found stay where they are.
    func moved(_ ids: [String], shown: [Song], from: IndexSet, to: Int, playlistId: String?) -> [String] {
        guard let at = from.first, shown.indices.contains(at), to != at else { return ids }
        let past = to > at ? to - 1 : to // the song it was dropped beyond
        guard shown.indices.contains(past) else { return ids }
        return LinkedMove.shared.move(ids: ids, songId: shown[at].id, targetId: shown[past].id) { [self] id in
            group(of: id as! String, playlistId: playlistId)?.id
        } as! [String]
    }

    // MARK: Plays and History

    private func countPlays() {
        var counts: [String: Int] = [:]
        var last: [String: Int64] = [:]
        for p in state.plays {
            let id = library.canonical(p.song)
            counts[id, default: 0] += 1
            last[id] = max(last[id] ?? 0, p.start)
        }
        playCounts = counts
        lastPlayed = last
    }

    func playCount(_ song: Song) -> Int { playCounts[song.id] ?? 0 }

    /// A counted play (from the player).
    func addPlay(_ song: Song, startedAt: Date, length: Double) {
        change { $0.plays.append(PlayRecord(song: song.id, start: Int64(startedAt.timeIntervalSince1970), length: Int64(length))) }
    }

    func addHistory(_ song: Song) {
        change { s in s.history = (s.history + [HistoryEntry(song: song.id, at: nowMs())]).suffix(500) }
    }

    func clearHistory() {
        change { s in
            s.history = []
            s.historyClearedAt = nowMs()
        }
    }

    // MARK: Smart lists

    var recentlyAdded: [Song] { Array(SongSort.recent.sorted(library.songs).prefix(100)) }
    var mostPlayed: [Song] { library.songs.filter { playCount($0) > 0 }.sorted { playCount($0) > playCount($1) } }
    var recentlyPlayed: [Song] { library.songs.filter { lastPlayed[$0.id] != nil }.sorted { (lastPlayed[$0.id] ?? 0) > (lastPlayed[$1.id] ?? 0) } }
    var neverPlayed: [Song] { SongSort.artist.sorted(library.songs.filter { playCount($0) == 0 }) }
}

/// Now, in milliseconds since 1970.
func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

/// [value] with a change made to it.
func with<T>(_ value: T, _ change: (inout T) -> Void) -> T {
    var new = value
    change(&new)
    return new
}
