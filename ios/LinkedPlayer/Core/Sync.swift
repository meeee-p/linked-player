import Foundation
import LinkedCore

/// Keeps favorites, playlists, links, plays and History the same as on the Android app, through the
/// server. The same document and the same merge (shared Kotlin, LinkedCore) as Android's
/// ServerSync: one hidden playlist whose description is "IPS1:" + base64(raw DEFLATE(JSON)), merged
/// three ways against the state after the last sync, so each device's own changes win.
/// Songs are named by server ids; an iPhone song uses its server copy's id (or stays out of sync).
@MainActor
final class SyncEngine {
    static let shared = SyncEngine()
    private static let prefix = "IPS1:"

    private var pending: Task<Void, Never>?
    private var pendingAt: Date?
    /// For the debug log: how much went over the connection in the last sync.
    private var transferred = 0
    private var running = false
    /// A sync was asked for during a sync: once more after it.
    private var again = false

    var syncing: Bool { running }

    static var lastSynced: Date? {
        get { UserDefaults.standard.object(forKey: "syncLast") as? Date }
        set { UserDefaults.standard.set(newValue, forKey: "syncLast") }
    }
    static var lastError: String? {
        get { UserDefaults.standard.string(forKey: "syncError") }
        set { UserDefaults.standard.set(newValue, forKey: "syncError") }
    }
    static var enabled: Bool {
        get { UserDefaults.standard.object(forKey: "syncEnabled") as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: "syncEnabled") }
    }

    private static var deviceId: String {
        if let id = UserDefaults.standard.string(forKey: "syncDevice") { return id }
        let id = UUID().uuidString
        UserDefaults.standard.set(id, forKey: "syncDevice")
        return id
    }

    /// Forgets the last sync (another server or user, or disconnecting).
    static func reset() {
        try? FileManager.default.removeItem(at: Files.url("sync_base.json"))
        UserDefaults.standard.removeObject(forKey: "syncLast")
        UserDefaults.standard.removeObject(forKey: "syncError")
        shared.pendingRestore = nil
        KnownKeys.forget() // another server has its own names for the songs
    }

    /// Syncs a while after a change, so several quick edits go in one sync: half a minute for
    /// library changes, 15 minutes when only plays and History changed (a sync after every song
    /// used the connection the music needs, which on a slow connection made songs wait).
    /// A sync already due sooner is kept.
    func syncSoon(_ model: AppModel, after seconds: Double = 30) {
        let due = Date().addingTimeInterval(seconds)
        if let at = pendingAt, pending != nil, at <= due { return }
        pending?.cancel()
        pendingAt = due
        pending = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            if Task.isCancelled { return }
            self?.pendingAt = nil
            await self?.sync(model)
        }
    }

    func sync(_ model: AppModel) async {
        guard let c = model.server, Self.enabled, model.libraryReady else { return }
        if running { again = true; return }
        running = true
        again = false
        model.syncStatusChanged()
        let restore = pendingRestore
        pendingRestore = nil
        defer {
            running = false
            model.syncStatusChanged()
            if again { syncSoon(model, after: 2) }
        }
        /// Disconnected, or connected to another server, while this was running: nothing of it belongs there.
        func checkServer() throws {
            if model.server != c { throw SubsonicError(message: "The server was changed during the sync.") }
        }
        let t0 = Date()
        transferred = 0
        do {
            let before = model.state
            let names = SyncKeys(before, model)
            let mine = toSync(before, names)
            let base = readBase(c)
            var merged: SyncData? = nil
            for _ in 0..<3 {
                let remote = try await Subsonic.readSyncData(c)
                transferred += remote?.text.utf8.count ?? 0
                let remoteEnv = try remote.map { try decode($0.text) } ?? Self.emptyEnvelope()
                // Songs the server now knows by a new id are found again by their file path.
                let current = Dictionary(model.serverSongs.compactMap { s in s.serverPath.map { (s.id, $0) } }, uniquingKeysWith: { a, _ in a })
                let merged0 = SyncMerge.shared.mergeKeepingPaths(base: base, local: mine, remote: remoteEnv.data, current: current)
                let result = restore?(merged0) ?? merged0
                if remote != nil && result.isEqual(remoteEnv.data) {
                    merged = result
                    break
                }
                try checkServer()
                let text = try encode(SyncEnvelope(format: 1, rev: remoteEnv.rev + 1, writer: Self.deviceId, data: result))
                let id = try await Subsonic.writeSyncData(c, id: remote?.id, text: text)
                let check = try await Subsonic.readSyncData(c)
                transferred += text.utf8.count * 2
                if check?.id == id && check?.text == text {
                    merged = result
                    break
                }
                let other = check.flatMap { try? decode($0.text) }
                if other == nil || other?.writer == Self.deviceId {
                    throw SubsonicError(message: "Your server didn't keep the sync data whole, so nothing was changed.")
                }
                // Another device wrote at the same moment: merge again with theirs.
            }
            guard let result = merged else { throw SubsonicError(message: "Another device kept syncing at the same time. Try again in a moment.") }
            try checkServer()
            writeBase(SyncMerge.shared.baseUntilApplied(base: base, local: mine, result: result), c)
            if restore != nil { DebugLog.info("sync", "Restored from sync history") }
            do { try await saveDailyCopy(c, result) } catch { DebugLog.warn("sync", "Couldn't save today's sync history copy: \(error.localizedDescription)") }
            try checkServer()
            // Changed here while syncing? Leave it; the next sync brings both together.
            if model.state == before {
                // "Last synced" only once the library has it (and is saved): otherwise songs just
                // added on another device would look removed here (see baseUntilApplied).
                if model.replaceFromSync(fromSync(result, before, model, names)) { writeBase(result, c) }
            } else {
                DebugLog.info("sync", "The library changed during the sync; the next one brings both together")
                syncSoon(model)
            }
            Self.lastSynced = Date()
            Self.lastError = nil
            DebugLog.info("sync", "Synced with the server in \(Int(Date().timeIntervalSince(t0) * 1000)) ms (\(transferred >> 10) KB)")
        } catch {
            guard model.server == c else { again = model.server != nil; return }
            if pendingRestore == nil { pendingRestore = restore } // for the next sync
            Self.lastError = error.localizedDescription
            DebugLog.warn("sync", error.localizedDescription)
        }
    }

    // MARK: Sync history (a copy each day, a week kept; LinkedCore SyncHistory)

    private var pendingRestore: ((SyncData) -> SyncData)?

    private static var today: String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        return f.string(from: Date())
    }

    /// The first sync of the day saves a copy of the sync data and deletes copies older than a week.
    private func saveDailyCopy(_ c: ServerConfig, _ data: SyncData) async throws {
        let day = Self.today
        let key = "syncHistoryDay|" + c.url + "|" + c.user
        if UserDefaults.standard.string(forKey: key) == day { return }
        var existing = try await Subsonic.playlistsNamed(c, prefix: SyncHistory.shared.PREFIX)
        let name = SyncHistory.shared.nameFor(day: day)
        if existing[name] == nil {
            try await Subsonic.writePlaylistComment(c, id: nil, name: name, text: encode(SyncEnvelope(format: 1, rev: 0, writer: Self.deviceId, data: data)))
            DebugLog.info("sync", "Saved today's copy of the sync data (sync history)")
            existing[name] = ""
        }
        for id in SyncHistory.shared.outdated(byName: existing, keep: SyncHistory.shared.KEEP) where !id.isEmpty {
            try? await Subsonic.deletePlaylist(c, id: id)
        }
        UserDefaults.standard.set(day, forKey: key)
    }

    /// The days in the sync history, newest first (playlist id, "yyyy-MM-dd").
    struct HistoryDay: Identifiable { let id: String; let day: String }

    func historyDays(_ model: AppModel) async throws -> [HistoryDay] {
        guard let c = model.server else { return [] }
        let byName = try await Subsonic.playlistsNamed(c, prefix: SyncHistory.shared.PREFIX)
        return SyncHistory.shared.days(byName: byName).compactMap { p in
            guard let id = p.first as? String, let day = p.second as? String else { return nil }
            return HistoryDay(id: id, day: day)
        }
    }

    func historyDay(_ model: AppModel, id: String) async throws -> SyncData {
        guard let c = model.server else { throw SubsonicError(message: "Not connected.") }
        return try decode(try await Subsonic.playlistComment(c, id: id)).data
    }

    /// The sync data as of this iPhone's last sync, to compare a day with.
    func lastSyncedData(_ model: AppModel) -> SyncData {
        guard let c = model.server else { return Self.emptyData() }
        return readBase(c)
    }

    /// Puts a playlist (or, with nil, the favorite songs) from [then] back, in a sync now.
    func restore(_ model: AppModel, then: SyncData, playlistId: String?) {
        pendingRestore = { now in
            if let id = playlistId { return SyncHistory.shared.restorePlaylist(now: now, then: then, id: id) }
            return SyncHistory.shared.restoreFavorites(now: now, then: then)
        }
        Task { await sync(model) }
    }

    // MARK: This iPhone's data ↔ the shared document

    /// Linked groups that stay on this iPhone (`SyncNames.groupsOnlyHere` in :core).
    private func groupsOnlyHere(_ groups: [LinkGroup], _ names: SyncKeys) -> [LinkGroup] {
        let here = SyncNames.shared.groupsOnlyHere(groups: groups.map(\.songIds)) { id in names.of(id as! String) }
        return here.map(\.intValue).sorted().map { groups[$0] }
    }

    private func syncGroups(_ groups: [LinkGroup], _ names: SyncKeys) -> [SyncGroup] {
        let here = Set(groupsOnlyHere(groups, names).map(\.id))
        return groups.filter { !here.contains($0.id) }.map { g in
            SyncGroup(id: g.id, songs: g.songIds.compactMap(names.of), color: g.color.map { KotlinInt(int: Int32(truncatingIfNeeded: $0)) }, name: g.name)
        }
    }

    private func toSync(_ s: LibraryState, _ names: SyncKeys) -> SyncData {
        SyncData(
            favorites: names.all(s.favorites),
            favoriteAlbums: s.favoriteAlbums.compactMap { names.of($0) }.sorted(),
            favoriteArtists: s.favoriteArtists.sorted(),
            groups: SyncMerge.shared.oneGroupPerSong(groups: syncGroups(s.groups, names)),
            playlists: s.playlists.map { p in
                SyncPlaylist(id: p.id, name: p.name, summary: p.description, favorite: p.favorite,
                             songs: names.all(p.songIds), groups: SyncMerge.shared.oneGroupPerSong(groups: syncGroups(p.groups, names)),
                             art: p.art?.base64EncodedString())
            },
            plays: s.plays.compactMap { p in names.of(p.song).map { SyncPlay(song: $0, start: p.start, length: p.length) } },
            history: s.history.filter { $0.at > s.historyClearedAt }.compactMap { h in names.of(h.song).map { SyncHistoryEntry(song: $0, at: h.at) } },
            historyClearedAt: s.historyClearedAt,
            paths: [:],
            removed: handRemovals(s, names)
        )
    }

    /// This iPhone's removals by hand (`HandRemovals`) for the sync data: only songs still out of
    /// their list (one added back no longer counts), named by server id.
    private func handRemovals(_ s: LibraryState, _ names: SyncKeys) -> [SyncRemoval] {
        let favorites = Set(s.favorites)
        let lists = Dictionary(s.playlists.map { ($0.id, Set($0.songIds)) }, uniquingKeysWith: { a, _ in a })
        var seen = Set<String>()
        return HandRemovals.read().compactMap { r in
            let now: Set<String>
            if r.list == HandRemovals.favorites { now = favorites } else if let l = lists[r.list] { now = l } else { return nil }
            guard !now.contains(r.song), let k = names.of(r.song), seen.insert(r.list + "|" + k).inserted else { return nil }
            return SyncRemoval(list: r.list, song: k, at: r.at)
        }
    }

    private func albumId(_ key: String, _ m: AppModel) -> String {
        if m.albumsById[key] != nil { return key }
        // The server album is shown as an iPhone album: find it through a song.
        if let song = m.serverSongs.first(where: { $0.albumId == key }), let device = m.deviceCopyOfServer[song.id], let s = m.songsById[device] {
            return s.albumId
        }
        return key
    }

    private func fromSync(_ d: SyncData, _ before: LibraryState, _ m: AppModel, _ names: SyncKeys) -> LibraryState {
        func ids(_ keys: [String], _ local: [String]) -> [String] {
            SyncNames.shared.songsHere(
                keys: keys, local: local.filter { m.songsById[$0] != nil },
                nameOf: { id in names.of(id as! String) },
                copyOf: { name in m.deviceCopyOfServer[name] },
                serverSong: { name in name }
            ) as? [String] ?? keys
        }
        /// Puts this iPhone's unsynced songs back where they were.
        func withUnsynced(_ synced: [String], _ local: [String]) -> [String] {
            var out = synced
            for (i, id) in local.enumerated() where names.of(id) == nil && !out.contains(id) {
                out.insert(id, at: min(i, out.count))
            }
            return out
        }
        func groups(_ synced: [SyncGroup], _ local: [LinkGroup]) -> [LinkGroup] {
            let kept = groupsOnlyHere(local, names)
            let taken = Set(kept.flatMap(\.songIds))
            let others = local.flatMap(\.songIds).filter { !taken.contains($0) }
            let fromServer = synced.map { g in
                LinkGroup(id: g.id, songIds: ids(g.songs, others).filter { !taken.contains($0) }, color: g.color.map { Int($0.int32Value) }, name: g.name)
            }.filter { $0.songIds.count >= 2 }
            // A second group of the same songs goes last, so the next sync sends the same one of the two.
            let unsynced = kept.filter { g in g.songIds.contains { names.of($0) == nil } }
            return unsynced + fromServer + kept.filter { g in !unsynced.contains { $0.id == g.id } }
        }
        let oldPlaylists = Dictionary(before.playlists.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        var out = LibraryState()
        out.favorites = withUnsynced(ids(d.favorites, before.favorites), before.favorites)
        // Favorite albums of the iPhone's own keep their place here the same way.
        let ownAlbums = Dictionary(before.favoriteAlbums.filter { m.albumsById[$0] != nil }.compactMap { a in names.of(a).map { ($0, a) } }, uniquingKeysWith: { a, _ in a })
        out.favoriteAlbums = Set(d.favoriteAlbums.map { k in
            let shown = albumId(k, m)
            return shown == k ? ownAlbums[k] ?? k : shown
        }).union(before.favoriteAlbums.filter { names.of($0) == nil })
        out.favoriteArtists = Set(d.favoriteArtists)
        out.groups = groups(d.groups, before.groups)
        out.playlists = d.playlists.map { sp in
            let old = oldPlaylists[sp.id]
            return Playlist(
                id: sp.id, name: sp.name, description: sp.summary, favorite: sp.favorite,
                songIds: withUnsynced(ids(sp.songs, old?.songIds ?? []), old?.songIds ?? []),
                groups: groups(sp.groups, old?.groups ?? []),
                art: sp.art.flatMap { Data(base64Encoded: $0) }
            )
        }
        // Plays and History: under the name the song was played by here.
        var played: [String: String] = [:]
        for id in before.plays.map(\.song) + before.history.map(\.song) where id.hasPrefix("device:") && m.songsById[id] != nil {
            if let k = names.of(id), played[k] == nil { played[k] = id }
        }
        func one(_ name: String) -> String { m.deviceCopyOfServer[name] ?? played[name] ?? name }
        out.plays = d.plays.map { PlayRecord(song: one($0.song), start: $0.start, length: $0.length) } +
            before.plays.filter { names.of($0.song) == nil }
        out.plays.sort { $0.start < $1.start }
        out.historyClearedAt = d.historyClearedAt
        out.history = (d.history.map { HistoryEntry(song: one($0.song), at: $0.at) } +
            before.history.filter { names.of($0.song) == nil && $0.at > d.historyClearedAt }).sorted { $0.at < $1.at }
        return out
    }

    // MARK: The document

    static func emptyEnvelope() -> SyncEnvelope {
        SyncEnvelope(format: 1, rev: 0, writer: "", data: emptyData())
    }

    static func emptyData() -> SyncData {
        SyncData(favorites: [], favoriteAlbums: [], favoriteArtists: [], groups: [], playlists: [], plays: [], history: [], historyClearedAt: 0, paths: [:], removed: [])
    }

    /// [prefix] + base64(raw DEFLATE([text])), as the Android app writes it.
    nonisolated static func pack(_ prefix: String, _ text: String) -> String? {
        guard let raw = text.data(using: .utf8), let packed = try? (raw as NSData).compressed(using: .zlib) else { return nil }
        return prefix + (packed as Data).base64EncodedString()
    }

    nonisolated static func unpack(_ prefix: String, _ text: String) -> String? {
        guard text.hasPrefix(prefix), let packed = Data(base64Encoded: String(text.dropFirst(prefix.count))),
              let raw = try? (packed as NSData).decompressed(using: .zlib) else { return nil }
        return String(data: raw as Data, encoding: .utf8)
    }

    func encode(_ env: SyncEnvelope) throws -> String {
        let json = SyncJson.shared.encode(envelope: env)
        guard let raw = json.data(using: .utf8),
              let packed = try? (raw as NSData).compressed(using: .zlib) else {
            throw SubsonicError(message: "Couldn't pack the sync data.")
        }
        return Self.prefix + (packed as Data).base64EncodedString()
    }

    func decode(_ text: String) throws -> SyncEnvelope {
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return Self.emptyEnvelope() }
        guard text.hasPrefix(Self.prefix) else {
            throw SubsonicError(message: "The sync data on the server is from a newer version of the app. Update the app.")
        }
        guard let packed = Data(base64Encoded: String(text.dropFirst(Self.prefix.count))),
              let raw = try? (packed as NSData).decompressed(using: .zlib),
              let json = String(data: raw as Data, encoding: .utf8) else {
            throw SubsonicError(message: "The sync data on the server couldn't be read.")
        }
        return try SyncJson.shared.decode(text: json)
    }

    // MARK: The state after the last sync, per server and user

    private func baseOwner(_ c: ServerConfig) -> String { c.url + "|" + c.user }

    private func readBase(_ c: ServerConfig) -> SyncData {
        guard UserDefaults.standard.string(forKey: "syncBaseOwner") == baseOwner(c),
              let data = try? Data(contentsOf: Files.url("sync_base.json")),
              let text = String(data: data, encoding: .utf8),
              let base = try? SyncJson.shared.decodeData(text: text) else { return Self.emptyData() }
        return base
    }

    private func writeBase(_ d: SyncData, _ c: ServerConfig) {
        try? SyncJson.shared.encodeData(data: d).data(using: .utf8)?.write(to: Files.url("sync_base.json"), options: .atomic)
        UserDefaults.standard.set(baseOwner(c), forKey: "syncBaseOwner")
    }
}

/// The server ids of this iPhone's songs and albums for ONE sync, from reading the library to putting the
/// result in it. Songs can get their server copy while a sync runs (the server's song list comes in):
/// looked up anew then, a song that wasn't sent as "only on this iPhone" would look like one that another
/// device took out, and leave its playlist.
@MainActor
private struct SyncKeys {
    private let known: [String: String]

    init(_ s: LibraryState, _ m: AppModel) {
        var now = m.serverCopyOfDevice
        // A favorite iPhone album: the server album of one of its songs' copies.
        for id in s.favoriteAlbums where id.hasPrefix("device-album:") {
            now[id] = m.albumsById[id]?.songs.lazy.compactMap { m.serverSong($0)?.albumId }.first
        }
        known = KnownKeys.remember(now)
    }

    /// A song's or album's server id, or nil if it's only on this iPhone.
    func of(_ id: String) -> String? {
        id.hasPrefix("device:") || id.hasPrefix("device-album:") ? known[id] : id
    }

    func all(_ ids: [String]) -> [String] {
        var seen = Set<String>()
        return ids.compactMap(of).filter { seen.insert($0).inserted }
    }
}

/// Every iPhone song's and favorite iPhone album's server id seen so far (sync_keys.json), like the
/// Android and Windows apps. One whose server copy isn't known right now (taken off the iPhone, "Music on
/// this iPhone" or "Hide Copies" off) keeps the id it last had: otherwise the next sync would read it as
/// taken out of every playlist and pass that on to the other devices.
@MainActor
private enum KnownKeys {
    private static let file = "sync_keys.json"
    private static var known: [String: String] = Files.load([String: String].self, file) ?? [:]

    /// Adds the ids known [now], and returns them all.
    static func remember(_ now: [String: String]) -> [String: String] {
        let all = known.merging(now) { _, new in new }
        if all != known {
            known = all
            Files.save(all, file)
        }
        return all
    }

    static func forget() {
        known = [:]
        try? FileManager.default.removeItem(at: Files.url(file))
    }
}

/// Songs this iPhone took out of Favorite Songs or a playlist by hand (`SyncData.removed`), so a
/// sync lets the removal through even when it's many songs at once: the merge's safety net
/// otherwise takes that for a device that can't see the songs and puts them back. Kept
/// `SyncData.REMOVAL_DAYS` days in sync_removed.json, like the Android app.
enum HandRemovals {
    struct Entry: Codable { var list: String; var song: String; var at: Int64 }

    private static let file = "sync_removed.json"
    /// `SyncData.FAVORITES_LIST` and `SyncData.REMOVAL_DAYS` (:core).
    static let favorites = "favorites"
    static let days = 30

    /// [songs] were taken out of [list] (a playlist id or `SyncData.FAVORITES_LIST`) just now.
    static func note(_ list: String, _ songs: some Collection<String>) {
        guard !songs.isEmpty else { return }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let keepFrom = now - Int64(HandRemovals.days) * 24 * 3600 * 1000
        let ids = Set(songs)
        let kept = read().filter { $0.at >= keepFrom && !($0.list == list && ids.contains($0.song)) }
        Files.save(kept + ids.map { Entry(list: list, song: $0, at: now) }, file)
    }

    static func read() -> [Entry] { Files.load([Entry].self, file) ?? [] }
}
