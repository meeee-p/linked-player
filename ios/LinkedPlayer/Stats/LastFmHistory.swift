import Foundation
import Observation
import LinkedCore

/// A Last.fm scrobble from the whole history (any app), for combined Listening Stats.
struct Scrobble: Codable, Hashable {
    var time: Int64
    var artist: String
    var title: String
    var album: String
}

/// Your whole listening history from Last.fm, kept in lastfm_history.json for combined stats. One device
/// imports it; the others get it from the server (HistoryShare in LinkedCore, the same on Android).
@Observable
@MainActor
final class LastFmHistory {
    nonisolated private static let file = "lastfm_history.json"

    private(set) var count = UserDefaults.standard.integer(forKey: "lastfmHistoryCount") {
        didSet { UserDefaults.standard.set(count, forKey: "lastfmHistoryCount") }
    }
    private(set) var updated: Date? = UserDefaults.standard.object(forKey: "lastfmHistoryUpdated") as? Date {
        didSet { UserDefaults.standard.set(updated, forKey: "lastfmHistoryUpdated") }
    }
    private(set) var busy = false
    private(set) var status: String?
    /// Goes up when more came in.
    private(set) var version = 0
    /// Stats brought it in by itself this run (once is enough).
    @ObservationIgnored var importTried = false

    private var lastFm: LastFmClient { .shared }

    /// The saved history (any thread; it can be large).
    nonisolated static func read() -> [Scrobble] { Files.load([Scrobble].self, file) ?? [] }

    /// The daily check: once the history has been imported, newer scrobbles come in by themselves
    /// when the app opens and the last update is a day old.
    func refreshIfDue() async {
        guard lastFm.isSignedIn, count > 0, Date().timeIntervalSince(updated ?? .distantPast) > 24 * 3600 else { return }
        await update()
    }

    /// Brings in scrobbles newer than the last import (all of them the first time), up to the moment it
    /// started. Saving happens in the background.
    func update() async {
        guard lastFm.isSignedIn, let user = lastFm.user, !busy else { return }
        busy = true
        status = "Starting…"
        defer { busy = false }
        await lastFm.flush()
        if UserDefaults.standard.string(forKey: "lastfmHistoryUser") != user {
            Files.delete(Self.file)
            UserDefaults.standard.set(user, forKey: "lastfmHistoryUser")
        }
        var all = await Task.detached(priority: .userInitiated) { Self.read() }.value
        // Another device already imported it? Take it from the server instead of Last.fm.
        let server = AppModel.shared.server.config
        if all.isEmpty, let server { all = await fromServer(server, user: user) }
        do {
            let more = try await newer(than: all.last?.time ?? 0, user: user)
            let known = all
            all = await Task.detached(priority: .userInitiated) {
                var seen = Set(known.map(\.time))
                let merged = known + more.filter { seen.insert($0.time).inserted }.sorted { $0.time < $1.time }
                Files.save(merged, Self.file)
                return merged
            }.value
            count = all.count
            updated = Date()
            version += 1
            // Then put it on the server, so the other devices don't have to import it.
            if let server {
                status = "Saving it on your server for your other devices…"
                await toServer(server, user: user, all: all)
            }
            status = nil
        } catch {
            DebugLog.warn("lastfm", "History import failed: \(error.localizedDescription)")
            status = "Couldn't reach Last.fm. Check your connection."
        }
    }

    // MARK: From Last.fm

    /// Everything after [time]: 200 a request, 4 requests at a time.
    private func newer(than time: Int64, user: String) async throws -> [Scrobble] {
        var params = ["user": user, "limit": "200", "to": "\(Int64(Date().timeIntervalSince1970))"]
        if time > 0 { params["from"] = "\(time + 1)" }
        let first = try await page(1, params)
        let pages = max(1, first.pages)
        var byPage = [1: first.items]
        func tell() { status = pages > 1 ? "Importing… \(byPage.count * 100 / pages)%" : "Importing…" }
        tell()
        try await withThrowingTaskGroup(of: (Int, [Scrobble]).self) { group in
            var waiting = Array((1...pages).dropFirst().reversed())
            func start() {
                guard let n = waiting.popLast() else { return }
                group.addTask { [params] in (n, try await self.page(n, params).items) }
            }
            for _ in 0..<4 { start() }
            while let (n, items) = try await group.next() {
                byPage[n] = items
                tell()
                start()
            }
        }
        return (1...pages).flatMap { byPage[$0] ?? [] }.filter { $0.time > time }
    }

    /// One page of the history, retried when Last.fm asks to slow down.
    private func page(_ n: Int, _ params: [String: String]) async throws -> (pages: Int, items: [Scrobble]) {
        var lastError: Error = SubsonicError(message: "Last.fm didn't answer.")
        for attempt in 1...3 {
            do {
                let json = try await lastFm.get("user.getrecenttracks", params.merging(["page": "\(n)"]) { $1 })
                guard let recent = json["recenttracks"] as? [String: Any] else { return (0, []) }
                let pages = ((recent["@attr"] as? [String: Any])?["totalPages"] as? String).flatMap { Int($0) } ?? 1
                return (pages, LastFmClient.list(recent["track"]).compactMap(Self.scrobble))
            } catch {
                lastError = error
                try await Task.sleep(nanoseconds: UInt64(1_500_000_000 * attempt))
            }
        }
        throw lastError
    }

    /// (The song playing right now is in the list too, without a time.)
    private static func scrobble(_ track: [String: Any]) -> Scrobble? {
        func text(_ key: String, _ inner: String) -> String? { (track[key] as? [String: Any])?[inner] as? String }
        guard let time = text("date", "uts").flatMap({ Int64($0) }) else { return nil }
        return Scrobble(time: time, artist: text("artist", "#text") ?? text("artist", "name") ?? "", title: track["name"] as? String ?? "", album: text("album", "#text") ?? "")
    }

    // MARK: Shared through the server, in parts

    nonisolated private static let prefix = "IPH1:"
    nonisolated private static let partSize = 25_000

    /// How many scrobbles of each part this iPhone last saw or put on the server.
    private var shared: [String: Int] {
        get { UserDefaults.standard.dictionary(forKey: "lastfmShared") as? [String: Int] ?? [:] }
        set { UserDefaults.standard.set(newValue, forKey: "lastfmShared") }
    }

    private func parts(_ all: [Scrobble]) -> [(number: Int, items: ArraySlice<Scrobble>)] {
        stride(from: 0, to: all.count, by: Self.partSize).map { ($0 / Self.partSize + 1, all[$0..<min(all.count, $0 + Self.partSize)]) }
    }

    /// Takes the history from the server (for this Last.fm account) and saves it here.
    private func fromServer(_ c: ServerConfig, user: String) async -> [Scrobble] {
        status = "Getting your history from your server…"
        guard let named = try? await Subsonic.playlistsNamed(c, prefix: HistoryShare.shared.PREFIX) else { return [] }
        let ids = named.compactMap { name, id in HistoryShare.shared.partOf(name: name).map { ($0.intValue, id) } }.sorted { $0.0 < $1.0 }.map(\.1)
        var texts: [String] = []
        for (i, id) in ids.enumerated() {
            status = "Getting your history from your server… \(i * 100 / ids.count)%"
            if let text = try? await Subsonic.playlistComment(c, id: id) { texts.append(text) }
        }
        let all = await Task.detached(priority: .userInitiated) { [texts] in
            var byTime: [Int64: Scrobble] = [:]
            for text in texts {
                guard let json = SyncDocument.unpack(Self.prefix, text), let part = try? HistoryShare.shared.decode(text: json),
                      part.user.lowercased() == user.lowercased() else { continue }
                for i in part.items { byTime[i.time] = Scrobble(time: i.time, artist: i.artist, title: i.title, album: i.album) }
            }
            let all = byTime.values.sorted { $0.time < $1.time }
            if !all.isEmpty { Files.save(all, Self.file) }
            return all
        }.value
        if !all.isEmpty { shared = Dictionary(uniqueKeysWithValues: parts(all).map { ("\($0.number)", $0.items.count) }) }
        return all
    }

    /// Puts the parts this iPhone has more of than it last put there (normally just the newest) on the server.
    private func toServer(_ c: ServerConfig, user: String, all: [Scrobble]) async {
        let changed = parts(all).filter { $0.items.count > shared["\($0.number)"] ?? 0 }
        guard !changed.isEmpty, let there = try? await Subsonic.playlistsNamed(c, prefix: HistoryShare.shared.PREFIX) else { return }
        for (number, items) in changed {
            let text = await Task.detached(priority: .utility) {
                let items = items.map { HistoryItem(time: $0.time, artist: $0.artist, title: $0.title, album: $0.album) }
                return SyncDocument.pack(Self.prefix, HistoryShare.shared.encode(part: HistoryPart(user: user, part: Int32(number), items: items)))
            }.value
            guard let text else { continue }
            let name = HistoryShare.shared.nameFor(part: Int32(number))
            guard (try? await Subsonic.writePlaylistComment(c, id: there[name], name: name, text: text)) != nil else { return }
            shared["\(number)"] = items.count
        }
    }
}
