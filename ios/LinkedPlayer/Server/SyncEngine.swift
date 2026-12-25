import Foundation
import Observation
import LinkedCore

/// Keeps favorites, playlists, links, plays and History the same as on your other devices, through the
/// server. The same document ([SyncDocument]) and the same merge (shared Kotlin, LinkedCore) as Android's
/// ServerSync: merged three ways against the state after the last sync, so each device's own changes win.
@Observable
@MainActor
final class SyncEngine {
    static let shared = SyncEngine()

    /// A sync is running now.
    private(set) var syncing = false
    private(set) var lastSynced: Date? = UserDefaults.standard.object(forKey: "syncLast") as? Date {
        didSet { UserDefaults.standard.set(lastSynced, forKey: "syncLast") }
    }
    private(set) var lastError: String? = UserDefaults.standard.string(forKey: "syncError") {
        didSet { UserDefaults.standard.set(lastError, forKey: "syncError") }
    }
    var enabled: Bool = UserDefaults.standard.object(forKey: "syncEnabled") as? Bool ?? true {
        didSet { UserDefaults.standard.set(enabled, forKey: "syncEnabled") }
    }

    @ObservationIgnored private var pending: Task<Void, Never>?
    @ObservationIgnored private var pendingAt = Date.distantFuture
    /// A sync was asked for during a sync: once more after it.
    @ObservationIgnored private var again = false
    /// What to put back from the sync history in the next sync.
    @ObservationIgnored private var pendingRestore: ((SyncData) -> SyncData)?
    /// For the debug log: how much went over the connection in this sync.
    @ObservationIgnored private var transferred = 0

    private var model: AppModel { .shared }

    private static let deviceId: String = {
        if let id = UserDefaults.standard.string(forKey: "syncDevice") { return id }
        let id = UUID().uuidString
        UserDefaults.standard.set(id, forKey: "syncDevice")
        return id
    }()

    /// Forgets the last sync (another server or user, or disconnecting).
    func reset() {
        SyncBase.forget()
        KnownKeys.forget() // another server has its own names for the songs
        lastSynced = nil
        lastError = nil
        pendingRestore = nil
    }

    // MARK: When

    /// Syncs a while after a change, so several quick edits go in one sync: half a minute for
    /// library changes, 15 minutes when only plays and History changed (a sync after every song
    /// used the connection the music needs, which on a slow connection made songs wait).
    /// A sync already due sooner is kept.
    func syncSoon(after seconds: Double) {
        let due = Date().addingTimeInterval(seconds)
        guard due < pendingAt else { return }
        pending?.cancel()
        pendingAt = due
        pending = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            if Task.isCancelled { return }
            self?.pendingAt = .distantFuture
            await self?.sync()
        }
    }

    // MARK: A sync

    func sync() async {
        guard let c = model.server.config, enabled, model.library.ready else { return }
        if syncing { again = true; return }
        syncing = true
        again = false
        let restore = pendingRestore
        pendingRestore = nil
        defer {
            syncing = false
            if again { syncSoon(after: 2) }
        }
        let start = Date()
        transferred = 0
        do {
            let before = model.lists.state
            let here = SyncedLibrary(before, model.library)
            let mine = here.data()
            let base = SyncBase.read(c)
            let result = try await mergeOnServer(c, mine: mine, base: base, restore: restore)
            try checkServer(c)
            SyncBase.write(SyncMerge.shared.baseUntilApplied(base: base, local: mine, result: result), c)
            if restore != nil { DebugLog.info("sync", "Restored from sync history") }
            do { try await saveDailyCopy(c, result) } catch { DebugLog.warn("sync", "Couldn't save today's sync history copy: \(error.localizedDescription)") }
            try checkServer(c)
            // Changed here while syncing? Leave it; the next sync brings both together.
            if model.lists.state == before {
                // "Last synced" only once the library has it (and is saved): otherwise songs just
                // added on another device would look removed here (see baseUntilApplied).
                if model.lists.replaceFromSync(here.state(from: result)) { SyncBase.write(result, c) }
            } else {
                DebugLog.info("sync", "The library changed during the sync; the next one brings both together")
                syncSoon(after: 30)
            }
            lastSynced = Date()
            lastError = nil
            DebugLog.info("sync", "Synced with the server in \(Int(Date().timeIntervalSince(start) * 1000)) ms (\(transferred >> 10) KB)")
        } catch {
            guard model.server.config == c else { again = model.server.config != nil; return }
            if pendingRestore == nil { pendingRestore = restore } // for the next sync
            lastError = error.localizedDescription
            DebugLog.warn("sync", error.localizedDescription)
        }
    }

    /// Disconnected, or connected to another server, while a sync was running: nothing of it belongs there.
    private func checkServer(_ c: ServerConfig) throws {
        if model.server.config != c { throw SubsonicError(message: "The server was changed during the sync.") }
    }

    /// Brings this iPhone's data and the server's together, there. When another device writes at the same
    /// moment, once more with theirs.
    private func mergeOnServer(_ c: ServerConfig, mine: SyncData, base: SyncData, restore: ((SyncData) -> SyncData)?) async throws -> SyncData {
        for _ in 0..<3 {
            let remote = try await Subsonic.readSyncData(c)
            transferred += remote?.text.utf8.count ?? 0
            let there = try remote.map { try SyncDocument.decode($0.text) } ?? SyncDocument.empty
            // Songs the server now knows by a new id are found again by their file path.
            let paths = Dictionary(model.library.serverSongs.compactMap { s in s.serverPath.map { (s.id, $0) } }, uniquingKeysWith: { a, _ in a })
            let merged = SyncMerge.shared.mergeKeepingPaths(base: base, local: mine, remote: there.data, current: paths)
            let result = restore?(merged) ?? merged
            if remote != nil && result.isEqual(there.data) { return result }

            try checkServer(c)
            let text = try SyncDocument.encode(result, rev: there.rev + 1, writer: Self.deviceId)
            let id = try await Subsonic.writeSyncData(c, id: remote?.id, text: text)
            let check = try await Subsonic.readSyncData(c)
            transferred += text.utf8.count * 2
            if check?.id == id && check?.text == text { return result }
            let other = check.flatMap { try? SyncDocument.decode($0.text) }
            if other == nil || other?.writer == Self.deviceId {
                throw SubsonicError(message: "Your server didn't keep the sync data whole, so nothing was changed.")
            }
        }
        throw SubsonicError(message: "Another device kept syncing at the same time. Try again in a moment.")
    }

    // MARK: Sync history (a copy each day, a week kept; LinkedCore SyncHistory)

    /// The first sync of the day saves a copy of the sync data and deletes copies older than a week.
    private func saveDailyCopy(_ c: ServerConfig, _ data: SyncData) async throws {
        let day = dayText(Date())
        let key = "syncHistoryDay|" + c.url + "|" + c.user
        if UserDefaults.standard.string(forKey: key) == day { return }
        let history = SyncHistory.shared
        var copies = try await Subsonic.playlistsNamed(c, prefix: history.PREFIX)
        let name = history.nameFor(day: day)
        if copies[name] == nil {
            copies[name] = try await Subsonic.writePlaylistComment(c, id: nil, name: name, text: SyncDocument.encode(data, rev: 0, writer: Self.deviceId))
            DebugLog.info("sync", "Saved today's copy of the sync data (sync history)")
        }
        for id in history.outdated(byName: copies, keep: history.KEEP) { try? await Subsonic.deletePlaylist(c, id: id) }
        UserDefaults.standard.set(day, forKey: key)
    }

    /// A day in the sync history (playlist id, "yyyy-MM-dd").
    struct HistoryDay: Identifiable { let id: String; let day: String }

    /// Newest first.
    func historyDays() async throws -> [HistoryDay] {
        guard let c = model.server.config else { return [] }
        let byName = try await Subsonic.playlistsNamed(c, prefix: SyncHistory.shared.PREFIX)
        return SyncHistory.shared.days(byName: byName).compactMap { p in
            guard let id = p.first as? String, let day = p.second as? String else { return nil }
            return HistoryDay(id: id, day: day)
        }
    }

    func historyDay(id: String) async throws -> SyncData {
        guard let c = model.server.config else { throw SubsonicError(message: "Not connected.") }
        return try SyncDocument.decode(try await Subsonic.playlistComment(c, id: id)).data
    }

    /// The sync data as of this iPhone's last sync, to compare a day with.
    func lastSyncedData() -> SyncData { model.server.config.map(SyncBase.read) ?? SyncDocument.emptyData }

    /// Puts a playlist (or, with nil, the favorite songs) from [then] back, in a sync now.
    func restore(then: SyncData, playlistId: String?) {
        pendingRestore = { now in
            if let id = playlistId { return SyncHistory.shared.restorePlaylist(now: now, then: then, id: id) }
            return SyncHistory.shared.restoreFavorites(now: now, then: then)
        }
        Task { await sync() }
    }
}
