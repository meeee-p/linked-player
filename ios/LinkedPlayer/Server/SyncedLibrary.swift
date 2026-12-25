import Foundation
import LinkedCore

/// This iPhone's data as the sync data has it, and back, for ONE sync, from reading the library to putting
/// the result in it. In the sync data songs are named by server ids; an iPhone song uses its server copy's
/// id, or stays out of it.
/// The names are looked up once: songs can get their server copy while a sync runs (the server's song list
/// comes in). Looked up anew then, a song that wasn't sent as "only on this iPhone" would look like one that
/// another device took out, and leave its playlist.
@MainActor
struct SyncedLibrary {
    private let before: LibraryState
    private let library: Library
    private let known: [String: String]

    init(_ state: LibraryState, _ library: Library) {
        before = state
        self.library = library
        var now = library.serverCopyOf
        // A favorite iPhone album: the server album of one of its songs' copies.
        for id in state.favoriteAlbums where id.hasPrefix("device-album:") {
            now[id] = library.albumsById[id]?.songs.lazy.compactMap { library.serverSong($0)?.albumId }.first
        }
        known = KnownKeys.remember(now)
    }

    /// A song's or album's server id, or nil if it's only on this iPhone.
    private func name(_ id: String) -> String? {
        id.hasPrefix("device:") || id.hasPrefix("device-album:") ? known[id] : id
    }

    private func names(_ ids: [String]) -> [String] { ids.compactMap(name).unique() }

    /// Linked groups that stay on this iPhone (`SyncNames.groupsOnlyHere` in :core).
    private func onlyHere(_ groups: [LinkGroup]) -> [LinkGroup] {
        SyncNames.shared.groupsOnlyHere(groups: groups.map(\.songIds)) { name($0 as! String) }.map(\.intValue).sorted().map { groups[$0] }
    }

    // MARK: To the sync data

    func data() -> SyncData {
        SyncData(
            favorites: names(before.favorites),
            favoriteAlbums: before.favoriteAlbums.compactMap(name).sorted(),
            favoriteArtists: before.favoriteArtists.sorted(),
            groups: synced(before.groups),
            playlists: before.playlists.map { p in
                SyncPlaylist(id: p.id, name: p.name, summary: p.description, favorite: p.favorite,
                             songs: names(p.songIds), groups: synced(p.groups), art: p.art?.base64EncodedString())
            },
            plays: before.plays.compactMap { p in name(p.song).map { SyncPlay(song: $0, start: p.start, length: p.length) } },
            history: before.history.filter { $0.at > before.historyClearedAt }.compactMap { h in name(h.song).map { SyncHistoryEntry(song: $0, at: h.at) } },
            historyClearedAt: before.historyClearedAt,
            paths: [:],
            removed: removedByHand()
        )
    }

    private func synced(_ groups: [LinkGroup]) -> [SyncGroup] {
        let here = Set(onlyHere(groups).map(\.id))
        return SyncMerge.shared.oneGroupPerSong(groups: groups.filter { !here.contains($0.id) }.map { g in
            SyncGroup(id: g.id, songs: g.songIds.compactMap(name), color: g.color.map { KotlinInt(int: Int32(truncatingIfNeeded: $0)) }, name: g.name)
        })
    }

    /// This iPhone's removals by hand (`HandRemovals`): only songs still out of their list (one added back
    /// no longer counts).
    private func removedByHand() -> [SyncRemoval] {
        var lists = before.playlists.keyed(by: \.id).mapValues { Set($0.songIds) }
        lists[HandRemovals.favorites] = Set(before.favorites)
        var seen = Set<String>()
        return HandRemovals.read().compactMap { r in
            guard let now = lists[r.list], !now.contains(r.song), let k = name(r.song), seen.insert(r.list + "|" + k).inserted else { return nil }
            return SyncRemoval(list: r.list, song: k, at: r.at)
        }
    }

    // MARK: Back from it

    /// What the library becomes with [d], the outcome of a sync.
    func state(from d: SyncData) -> LibraryState {
        var out = LibraryState()
        out.favorites = songs(d.favorites, before.favorites)
        // Favorite albums of the iPhone's own keep their place here the same way.
        let ownAlbums = Dictionary(before.favoriteAlbums.filter { library.albumsById[$0] != nil }.compactMap { a in name(a).map { ($0, a) } }, uniquingKeysWith: { a, _ in a })
        out.favoriteAlbums = Set(d.favoriteAlbums.map { k in
            let shown = album(k)
            return shown == k ? ownAlbums[k] ?? k : shown
        }).union(before.favoriteAlbums.filter { name($0) == nil })
        out.favoriteArtists = Set(d.favoriteArtists)
        out.groups = groups(d.groups, before.groups)
        let old = before.playlists.keyed(by: \.id)
        out.playlists = d.playlists.map { p in
            Playlist(id: p.id, name: p.name, description: p.summary, favorite: p.favorite, songIds: songs(p.songs, old[p.id]?.songIds ?? []),
                     groups: groups(p.groups, old[p.id]?.groups ?? []), art: p.art.flatMap { Data(base64Encoded: $0) })
        }
        // Plays and History: under the name the song was played by here.
        var playedAs: [String: String] = [:]
        for id in before.plays.map(\.song) + before.history.map(\.song) where id.hasPrefix("device:") && library.songsById[id] != nil {
            if let k = name(id), playedAs[k] == nil { playedAs[k] = id }
        }
        func played(_ name: String) -> String { library.deviceCopyOf[name] ?? playedAs[name] ?? name }
        out.plays = (d.plays.map { PlayRecord(song: played($0.song), start: $0.start, length: $0.length) } +
            before.plays.filter { name($0.song) == nil }).sorted { $0.start < $1.start }
        out.historyClearedAt = d.historyClearedAt
        out.history = (d.history.map { HistoryEntry(song: played($0.song), at: $0.at) } +
            before.history.filter { name($0.song) == nil && $0.at > d.historyClearedAt }).sorted { $0.at < $1.at }
        return out
    }

    /// The songs here for the server names in [keys] ([local]: the list as it was here).
    private func here(_ keys: [String], _ local: [String]) -> [String] {
        SyncNames.shared.songsHere(
            keys: keys, local: local.filter { library.songsById[$0] != nil },
            nameOf: { name($0 as! String) }, copyOf: { library.deviceCopyOf[$0] }, serverSong: { $0 }
        ) as? [String] ?? keys
    }

    /// The same, with this iPhone's unsynced songs back where they were.
    private func songs(_ keys: [String], _ local: [String]) -> [String] {
        var out = here(keys, local)
        for (i, id) in local.enumerated() where name(id) == nil && !out.contains(id) { out.insert(id, at: min(i, out.count)) }
        return out
    }

    private func groups(_ synced: [SyncGroup], _ local: [LinkGroup]) -> [LinkGroup] {
        let kept = onlyHere(local)
        let taken = Set(kept.flatMap(\.songIds))
        let others = local.flatMap(\.songIds).filter { !taken.contains($0) }
        let fromServer = synced.map { g in
            LinkGroup(id: g.id, songIds: here(g.songs, others).filter { !taken.contains($0) }, color: g.color.map { Int($0.int32Value) }, name: g.name)
        }.filter { $0.songIds.count >= 2 }
        // A second group of the same songs goes last, so the next sync sends the same one of the two.
        let unsynced = kept.filter { g in g.songIds.contains { name($0) == nil } }
        return unsynced + fromServer + kept.filter { g in !unsynced.contains { $0.id == g.id } }
    }

    private func album(_ key: String) -> String {
        if library.albumsById[key] != nil { return key }
        // The server album is shown as an iPhone album: find it through a song.
        let song = library.serverSongs.first { $0.albumId == key }
        return song.flatMap { library.deviceCopyOf[$0.id] }.flatMap { library.songsById[$0] }?.albumId ?? key
    }
}

/// Every iPhone song's and favorite iPhone album's server id seen so far (sync_keys.json), like the
/// Android and Windows apps. One whose server copy isn't known right now (taken off the iPhone, "Music on
/// this iPhone" or "Hide Copies" off) keeps the id it last had: otherwise the next sync would read it as
/// taken out of every playlist and pass that on to the other devices.
@MainActor
enum KnownKeys {
    private static let file = "sync_keys.json"
    private static var known: [String: String] = Files.load([String: String].self, file) ?? [:]

    /// Adds the ids known [now], and returns them all.
    fileprivate static func remember(_ now: [String: String]) -> [String: String] {
        let all = known.merging(now) { _, new in new }
        if all != known {
            known = all
            Files.save(all, file)
        }
        return all
    }

    static func forget() {
        known = [:]
        Files.delete(file)
    }
}

/// Songs this iPhone took out of Favorite Songs or a playlist by hand (`SyncData.removed`), so a
/// sync lets the removal through even when it's many songs at once: the merge's safety net
/// otherwise takes that for a device that can't see the songs and puts them back. Kept
/// `SyncData.REMOVAL_DAYS` days in sync_removed.json, like the Android app.
enum HandRemovals {
    struct Entry: Codable { var list: String; var song: String; var at: Int64 }

    private static let file = "sync_removed.json"
    static var favorites: String { SyncData.companion.FAVORITES_LIST }

    /// [songs] were taken out of [list] (a playlist id or [favorites]) just now.
    static func note(_ list: String, _ songs: Set<String>) {
        guard !songs.isEmpty else { return }
        let now = nowMs()
        let keepFrom = now - Int64(SyncData.companion.REMOVAL_DAYS) * 24 * 3600 * 1000
        let kept = read().filter { $0.at >= keepFrom && !($0.list == list && songs.contains($0.song)) }
        Files.save(kept + songs.map { Entry(list: list, song: $0, at: now) }, file)
    }

    static func read() -> [Entry] { Files.load([Entry].self, file) ?? [] }
}
