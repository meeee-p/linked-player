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
        guard let c = model.server, Self.enabled, !running, model.libraryReady else { return }
        running = true
        model.syncStatusChanged()
        defer {
            running = false
            model.syncStatusChanged()
        }
        let t0 = Date()
        transferred = 0
        do {
            let before = model.state
            let mine = toSync(before, model)
            let base = readBase(c)
            var merged: SyncData? = nil
            for _ in 0..<3 {
                let remote = try await Subsonic.readSyncData(c)
                transferred += remote?.text.utf8.count ?? 0
                let remoteEnv = try remote.map { try decode($0.text) } ?? Self.emptyEnvelope()
                // Songs the server now knows by a new id are found again by their file path.
                let current = Dictionary(model.serverSongs.compactMap { s in s.serverPath.map { (s.id, $0) } }, uniquingKeysWith: { a, _ in a })
                let merged0 = SyncMerge.shared.mergeKeepingPaths(base: base, local: mine, remote: remoteEnv.data, current: current)
                let result = pendingRestore?(merged0) ?? merged0
                if remote != nil && result.isEqual(remoteEnv.data) {
                    merged = result
                    break
                }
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
            writeBase(SyncMerge.shared.baseUntilApplied(base: base, local: mine, result: result), c)
            if pendingRestore != nil { pendingRestore = nil; DebugLog.info("sync", "Restored from sync history") }
            do { try await saveDailyCopy(c, result) } catch { DebugLog.warn("sync", "Couldn't save today's sync history copy: \(error.localizedDescription)") }
            // Changed here while syncing? Leave it; the next sync brings both together.
            if model.state == before {
                // "Last synced" only once the library has it (and is saved): otherwise songs just
                // added on another device would look removed here (see baseUntilApplied).
                if model.replaceFromSync(fromSync(result, before, model)) { writeBase(result, c) }
            } else {
                DebugLog.info("sync", "The library changed during the sync; the next one brings both together")
                syncSoon(model)
            }
            Self.lastSynced = Date()
            Self.lastError = nil
            DebugLog.info("sync", "Synced with the server in \(Int(Date().timeIntervalSince(t0) * 1000)) ms (\(transferred >> 10) KB)")
        } catch {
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

    private func key(_ id: String, _ m: AppModel) -> String? {
        id.hasPrefix("device:") ? m.serverCopyOfDevice[id] : id
    }

    private func keys(_ ids: [String], _ m: AppModel) -> [String] {
        var seen = Set<String>()
        return ids.compactMap { key($0, m) }.filter { seen.insert($0).inserted }
    }

    private func syncGroups(_ groups: [LinkGroup], _ m: AppModel) -> [SyncGroup] {
        groups.compactMap { g in
            let ks = g.songIds.compactMap { key($0, m) }
            guard ks.count == g.songIds.count else { return nil } // a song not on the server: this iPhone only
            return SyncGroup(id: g.id, songs: ks, color: g.color.map { KotlinInt(int: Int32(truncatingIfNeeded: $0)) }, name: g.name)
        }
    }

    func toSync(_ s: LibraryState, _ m: AppModel) -> SyncData {
        SyncData(
            favorites: keys(s.favorites, m),
            favoriteAlbums: s.favoriteAlbums.compactMap { albumKey($0, m) }.sorted(),
            favoriteArtists: s.favoriteArtists.sorted(),
            groups: SyncMerge.shared.oneGroupPerSong(groups: syncGroups(s.groups, m)),
            playlists: s.playlists.map { p in
                SyncPlaylist(id: p.id, name: p.name, summary: p.description, favorite: p.favorite,
                             songs: keys(p.songIds, m), groups: SyncMerge.shared.oneGroupPerSong(groups: syncGroups(p.groups, m)),
                             art: p.art?.base64EncodedString())
            },
            plays: s.plays.compactMap { p in key(p.song, m).map { SyncPlay(song: $0, start: p.start, length: p.length) } },
            history: s.history.filter { $0.at > s.historyClearedAt }.compactMap { h in key(h.song, m).map { SyncHistoryEntry(song: $0, at: h.at) } },
            historyClearedAt: s.historyClearedAt,
            paths: [:],
            removed: handRemovals(s, m)
        )
    }

    /// This iPhone's removals by hand (`HandRemovals`) for the sync data: only songs still out of
    /// their list (one added back no longer counts), named by server id.
    private func handRemovals(_ s: LibraryState, _ m: AppModel) -> [SyncRemoval] {
        let favorites = Set(s.favorites)
        let lists = Dictionary(s.playlists.map { ($0.id, Set($0.songIds)) }, uniquingKeysWith: { a, _ in a })
        var seen = Set<String>()
        return HandRemovals.read().compactMap { r in
            let now: Set<String>
            if r.list == HandRemovals.favorites { now = favorites } else if let l = lists[r.list] { now = l } else { return nil }
            guard !now.contains(r.song), let k = key(r.song, m), seen.insert(r.list + "|" + k).inserted else { return nil }
            return SyncRemoval(list: r.list, song: k, at: r.at)
        }
    }

    /// An album's server id: for an iPhone album, the server album of one of its songs' copies.
    private func albumKey(_ albumId: String, _ m: AppModel) -> String? {
        guard albumId.hasPrefix("device-album:") else { return albumId }
        guard let album = m.albumsById[albumId] else { return nil }
        for s in album.songs {
            if let server = m.serverSong(s) { return server.albumId }
        }
        return nil
    }

    private func albumId(_ key: String, _ m: AppModel) -> String {
        if m.albumsById[key] != nil { return key }
        // The server album is shown as an iPhone album: find it through a song.
        if let song = m.serverSongs.first(where: { $0.albumId == key }), let device = m.deviceCopyOfServer[song.id], let s = m.songsById[device] {
            return s.albumId
        }
        return key
    }

    func fromSync(_ d: SyncData, _ before: LibraryState, _ m: AppModel) -> LibraryState {
        func ids(_ keys: [String]) -> [String] {
            var seen = Set<String>()
            return keys.map { m.canonical($0) }.filter { seen.insert($0).inserted }
        }
        /// Puts this iPhone's unsynced songs back where they were.
        func withUnsynced(_ synced: [String], _ local: [String]) -> [String] {
            var out = synced
            for (i, id) in local.enumerated() where key(id, m) == nil && !out.contains(id) {
                out.insert(id, at: min(i, out.count))
            }
            return out
        }
        func groups(_ synced: [SyncGroup], _ local: [LinkGroup]) -> [LinkGroup] {
            let keptLocal = local.filter { g in g.songIds.contains { key($0, m) == nil } }
            let taken = Set(keptLocal.flatMap(\.songIds))
            let fromServer = synced.map { g in
                LinkGroup(id: g.id, songIds: ids(g.songs).filter { !taken.contains($0) }, color: g.color.map { Int($0.int32Value) }, name: g.name)
            }.filter { $0.songIds.count >= 2 }
            return keptLocal + fromServer
        }
        let oldPlaylists = Dictionary(before.playlists.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        var out = LibraryState()
        out.favorites = withUnsynced(ids(d.favorites), before.favorites)
        out.favoriteAlbums = Set(d.favoriteAlbums.map { albumId($0, m) }).union(before.favoriteAlbums.filter { albumKey($0, m) == nil })
        out.favoriteArtists = Set(d.favoriteArtists)
        out.groups = groups(d.groups, before.groups)
        out.playlists = d.playlists.map { sp in
            let old = oldPlaylists[sp.id]
            return Playlist(
                id: sp.id, name: sp.name, description: sp.summary, favorite: sp.favorite,
                songIds: withUnsynced(ids(sp.songs), old?.songIds ?? []),
                groups: groups(sp.groups, old?.groups ?? []),
                art: sp.art.flatMap { Data(base64Encoded: $0) }
            )
        }
        out.plays = d.plays.map { PlayRecord(song: m.canonical($0.song), start: $0.start, length: $0.length) } +
            before.plays.filter { key($0.song, m) == nil }
        out.plays.sort { $0.start < $1.start }
        out.historyClearedAt = d.historyClearedAt
        out.history = (d.history.map { HistoryEntry(song: m.canonical($0.song), at: $0.at) } +
            before.history.filter { key($0.song, m) == nil && $0.at > d.historyClearedAt }).sorted { $0.at < $1.at }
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
