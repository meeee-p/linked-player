import Foundation
import Observation
import LinkedCore

/// An error answer from Last.fm, with its code (see `ScrobbleRules`).
struct LastFmError: LocalizedError {
    let code: Int
    let message: String
    var errorDescription: String? { message }
}

/// A Last.fm scrobble from the whole history (any app), for combined Listening Stats.
struct Scrobble: Codable, Hashable {
    var time: Int64
    var artist: String
    var title: String
    var album: String
}

/// Last.fm: sign-in (in the browser, no password typed into the app), scrobbling with a queue that
/// waits while offline, now playing, love, and importing the listening history. Same rules as the
/// Android app: a play counts at half the song or 4 minutes, scrobbled with its start time.
@Observable
@MainActor
final class LastFmClient {
    static let shared = LastFmClient()
    /// Stats brought the history in by itself this run (once is enough).
    static var autoImportTried = false
    private static let api = URL(string: "https://ws.audioscrobbler.com/2.0/")!

    private let apiKey = (Bundle.main.object(forInfoDictionaryKey: "LastFmApiKey") as? String) ?? ""
    private let apiSecret = (Bundle.main.object(forInfoDictionaryKey: "LastFmApiSecret") as? String) ?? ""
    private let defaults = UserDefaults.standard

    var isConfigured: Bool { !apiKey.isEmpty && !apiSecret.isEmpty && !apiKey.hasPrefix("$(") }
    private(set) var user: String? = UserDefaults.standard.string(forKey: "lastfmUser")
    private var sessionKey: String? = UserDefaults.standard.string(forKey: "lastfmSession")
    var isSignedIn: Bool { isConfigured && sessionKey != nil }

    var busy = false
    var status: String? = nil
    /// The sign-in page to show, while waiting for the person to allow access.
    var signInURL: URL? = nil
    var loveFavorites: Bool = UserDefaults.standard.object(forKey: "lastfmLove") as? Bool ?? true {
        didSet { defaults.set(loveFavorites, forKey: "lastfmLove") }
    }

    // When a song is scrobbled (Settings → Last.fm), as on Android and Windows: a share of the song
    // or a number of minutes (0 = no limit), whichever comes first, and the shortest song scrobbled.
    // Play counts and Stats keep the usual rule (countsAsPlay).
    var scrobblePercent: Int = UserDefaults.standard.object(forKey: "scrobblePercent") as? Int ?? 50 {
        didSet { defaults.set(scrobblePercent, forKey: "scrobblePercent") }
    }
    var scrobbleMinutes: Int = UserDefaults.standard.object(forKey: "scrobbleMinutes") as? Int ?? 4 {
        didSet { defaults.set(scrobbleMinutes, forKey: "scrobbleMinutes") }
    }
    var scrobbleShortest: Int = UserDefaults.standard.object(forKey: "scrobbleMinLength") as? Int ?? 30 {
        didSet { defaults.set(scrobbleShortest, forKey: "scrobbleMinLength") }
    }

    /** Whether a play has gone on long enough to scrobble, by the rule above. */
    func scrobbleDue(playedMs: Int64, lengthMs: Int64) -> Bool {
        LinkedShuffleCoreKt.countsAsScrobble(playedMs: playedMs, lengthMs: lengthMs, percent: Int32(scrobblePercent), minutes: Int32(scrobbleMinutes), minLengthSec: Int32(scrobbleShortest))
    }

    private struct Pending: Codable { var artist: String; var track: String; var album: String; var duration: Int; var timestamp: Int64 }
    private var queue: [Pending] = Files.load([Pending].self, "scrobble_queue.json") ?? []
    var pendingCount: Int { queue.count }

    // History
    private(set) var historyCount = UserDefaults.standard.integer(forKey: "lastfmHistoryCount")
    private(set) var historyUpdated: Date? = UserDefaults.standard.object(forKey: "lastfmHistoryUpdated") as? Date
    var historyBusy = false
    var historyStatus: String? = nil
    private(set) var historyVersion = 0

    private init() {}

    // MARK: Requests

    private func sign(_ params: [String: String]) -> String {
        Subsonic.md5(params.keys.sorted().map { $0 + params[$0]! }.joined() + apiSecret)
    }

    /// A signed POST (scrobbles, love, sign-in).
    private func post(_ method: String, _ params: [String: String], session: Bool = true) async throws -> [String: Any] {
        var p = params
        p["method"] = method
        p["api_key"] = apiKey
        if session {
            guard let sk = sessionKey else { throw SubsonicError(message: "Not signed in to Last.fm.") }
            p["sk"] = sk
        }
        p["api_sig"] = sign(p)
        p["format"] = "json"
        var req = URLRequest(url: Self.api, timeoutInterval: 30)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        req.httpBody = p.map { ($0.key.addingPercentEncoding(withAllowedCharacters: allowed) ?? "") + "=" + ($0.value.addingPercentEncoding(withAllowedCharacters: allowed) ?? "") }
            .joined(separator: "&").data(using: .utf8)
        return try await send(req)
    }

    /// A public GET for the signed-in user (history).
    private func get(_ method: String, _ params: [String: String]) async throws -> [String: Any] {
        var comps = URLComponents(url: Self.api, resolvingAgainstBaseURL: false)!
        comps.queryItems = [URLQueryItem(name: "method", value: method), URLQueryItem(name: "api_key", value: apiKey), URLQueryItem(name: "format", value: "json")] +
            params.map { URLQueryItem(name: $0.key, value: $0.value) }
        return try await send(URLRequest(url: comps.url!, timeoutInterval: 30))
    }

    private func send(_ req: URLRequest) async throws -> [String: Any] {
        let (data, _) = try await URLSession.shared.data(for: req)
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw SubsonicError(message: "Last.fm sent something unexpected.") }
        if let code = json["error"] as? Int {
            if code == 9 { signOut() }
            throw LastFmError(code: code, message: (json["message"] as? String) ?? "Last.fm error \(code)")
        }
        return json
    }

    // MARK: Signing in

    /// Opens Last.fm's page to allow access, then waits until it's allowed.
    func signIn() async {
        guard isConfigured else { status = "This build has no Last.fm key."; return }
        busy = true
        status = "Waiting for Last.fm…"
        defer { busy = false }
        do {
            let token = (try await get("auth.getToken", [:]))["token"] as? String ?? ""
            guard !token.isEmpty else { throw SubsonicError(message: "Last.fm didn't answer.") }
            signInURL = URL(string: "https://www.last.fm/api/auth/?api_key=\(apiKey)&token=\(token)")
            for _ in 0..<90 {
                try await Task.sleep(nanoseconds: 2_000_000_000)
                if signInURL == nil && sessionKey != nil { return }
                if let session = try? await post("auth.getSession", ["token": token], session: false)["session"] as? [String: Any],
                   let key = session["key"] as? String {
                    finish(key: key, name: session["name"] as? String)
                    return
                }
                if signInURL == nil { status = nil; return } // closed without allowing
            }
            status = "Sign-in timed out. Try again."
        } catch {
            status = error.localizedDescription
        }
        signInURL = nil
    }

    /// The fallback: username and password (Last.fm's mobile sign-in).
    func signIn(user: String, password: String) async {
        busy = true
        defer { busy = false }
        do {
            let json = try await post("auth.getMobileSession", ["username": user, "password": password], session: false)
            guard let session = json["session"] as? [String: Any], let key = session["key"] as? String else { throw SubsonicError(message: "Wrong username or password.") }
            finish(key: key, name: session["name"] as? String ?? user)
        } catch {
            status = error.localizedDescription
        }
    }

    private func finish(key: String, name: String?) {
        sessionKey = key
        user = name
        defaults.set(key, forKey: "lastfmSession")
        defaults.set(name, forKey: "lastfmUser")
        signInURL = nil
        status = "Signed in as \(name ?? "you")."
        Task { await flush() }
    }

    func signOut() {
        sessionKey = nil
        user = nil
        defaults.removeObject(forKey: "lastfmSession")
        defaults.removeObject(forKey: "lastfmUser")
    }

    // MARK: Scrobbling

    func nowPlaying(_ song: Song) {
        guard isSignedIn, song.artist != "Unknown artist" else { return }
        Task { _ = try? await post("track.updateNowPlaying", ["artist": song.artist, "track": song.title, "album": song.album, "duration": "\(Int(song.duration))"]) }
    }

    func scrobble(_ song: Song, startedAt: Date, length: Double) {
        guard isSignedIn, song.artist != "Unknown artist" else { return }
        queue.append(Pending(artist: song.artist, track: song.title, album: song.album, duration: Int(length), timestamp: Int64(startedAt.timeIntervalSince1970)))
        Files.save(queue, "scrobble_queue.json")
        Task { await flush() }
    }

    private var flushing = false

    /// Sends the waiting scrobbles, 50 at a time (one run at a time: two would send the same ones
    /// twice and drop others). What happens on a Last.fm error is the shared rule
    /// (`ScrobbleRules` in :core, the same on Android and Windows).
    func flush() async {
        guard isSignedIn, !flushing else { return }
        flushing = true
        defer { flushing = false }
        var singles = 0 // after a batch with a bad scrobble in it: sent one at a time, to find it
        while !queue.isEmpty {
            let batch = Array(queue.prefix(singles > 0 ? 1 : 50))
            var p: [String: String] = [:]
            for (i, s) in batch.enumerated() {
                p["artist[\(i)]"] = s.artist
                p["track[\(i)]"] = s.track
                p["timestamp[\(i)]"] = "\(s.timestamp)"
                if !s.album.isEmpty { p["album[\(i)]"] = s.album }
                if s.duration > 0 { p["duration[\(i)]"] = "\(s.duration)" }
            }
            do {
                let answer = try await post("track.scrobble", p)
                logIgnored(answer, batch)
                DebugLog.info("lastfm", "Sent \(batch.count) scrobbles")
                queue.removeFirst(min(batch.count, queue.count))
                Files.save(queue, "scrobble_queue.json")
            } catch let e as LastFmError {
                DebugLog.warn("lastfm", "Scrobbling failed (Last.fm error \(e.code): \(e.message))")
                let rules = ScrobbleRules.shared
                let step = rules.step(code: Int32(e.code), batchSize: Int32(batch.count)).name
                if step == "ONE_BY_ONE" {
                    singles = batch.count
                    continue
                } else if step == "DROP" {
                    DebugLog.warn("lastfm", "Dropped the scrobble of \"\(batch[0].track)\" by \(batch[0].artist) (Last.fm error \(e.code))")
                    queue.removeFirst()
                    Files.save(queue, "scrobble_queue.json")
                    status = rules.message(code: Int32(e.code))
                } else { // WAIT or SIGN_OUT (signed out already by send)
                    status = rules.message(code: Int32(e.code))
                    return
                }
            } catch {
                DebugLog.info("lastfm", "Scrobbles wait: \(error.localizedDescription)")
                return // offline: try again later
            }
            if singles > 0 { singles -= 1 }
        }
    }

    /// Logs the scrobbles Last.fm accepted but ignored (`scrobbles.scrobble[].ignoredMessage`).
    private func logIgnored(_ answer: [String: Any], _ batch: [Pending]) {
        guard let scrobbles = answer["scrobbles"] as? [String: Any] else { return }
        let items = (scrobbles["scrobble"] as? [[String: Any]]) ?? ((scrobbles["scrobble"] as? [String: Any]).map { [$0] } ?? [])
        for (i, item) in items.enumerated() where i < batch.count {
            let raw = (item["ignoredMessage"] as? [String: Any])?["code"]
            let code = (raw as? Int) ?? Int((raw as? String) ?? "") ?? 0
            if code != 0 {
                DebugLog.warn("lastfm", "Last.fm ignored \"\(batch[i].track)\" by \(batch[i].artist): \(ScrobbleRules.shared.ignoredReason(code: Int32(code)))")
            }
        }
    }

    func loveIfWanted(_ song: Song, _ loved: Bool) {
        guard isSignedIn, loveFavorites else { return }
        Task { _ = try? await post(loved ? "track.love" : "track.unlove", ["artist": song.artist, "track": song.title]) }
    }

    // MARK: Listening history (for combined stats)

    func readHistory() -> [Scrobble] { Self.readHistoryFile() }

    /// The saved history (any thread; it can be large).
    nonisolated static func readHistoryFile() -> [Scrobble] { Files.load([Scrobble].self, "lastfm_history.json") ?? [] }

    /// One page of the history (200 scrobbles), retried when Last.fm asks to slow down.
    private func historyPage(_ params: [String: String], page: Int) async throws -> (pages: Int, items: [Scrobble]) {
        var p = params
        p["page"] = "\(page)"
        var lastError: Error = SubsonicError(message: "Last.fm didn't answer.")
        for attempt in 0..<3 {
            do {
                let json = try await get("user.getrecenttracks", p)
                guard let recent = json["recenttracks"] as? [String: Any] else { return (0, []) }
                let pages = Int(((recent["@attr"] as? [String: Any])?["totalPages"] as? String) ?? "1") ?? 1
                let tracks = (recent["track"] as? [[String: Any]]) ?? ((recent["track"] as? [String: Any]).map { [$0] } ?? [])
                var items: [Scrobble] = []
                items.reserveCapacity(tracks.count)
                for t in tracks {
                    guard let uts = ((t["date"] as? [String: Any])?["uts"] as? String).flatMap({ Int64($0) }) else { continue }
                    let artist = ((t["artist"] as? [String: Any])?["#text"] as? String) ?? ((t["artist"] as? [String: Any])?["name"] as? String) ?? ""
                    let album = ((t["album"] as? [String: Any])?["#text"] as? String) ?? ""
                    items.append(Scrobble(time: uts, artist: artist, title: (t["name"] as? String) ?? "", album: album))
                }
                return (pages, items)
            } catch {
                lastError = error
                try await Task.sleep(nanoseconds: UInt64(1_500_000_000 * (attempt + 1)))
            }
        }
        throw lastError
    }

    /// The daily check: once the history has been imported, newer scrobbles come in by themselves
    /// when the app opens and the last update is a day old.
    func refreshIfDue() async {
        guard isSignedIn, historyCount > 0, Date().timeIntervalSince(historyUpdated ?? .distantPast) > 24 * 3600 else { return }
        await updateHistory()
    }

    /// Brings in scrobbles newer than the last import (all of them the first time): 200 a request,
    /// 4 requests at a time, up to the moment it started. Saving happens in the background.
    func updateHistory() async {
        guard isSignedIn, let user, !historyBusy else { return }
        historyBusy = true
        historyStatus = "Starting…"
        defer { historyBusy = false }
        await flush()
        if defaults.string(forKey: "lastfmHistoryUser") != user {
            try? FileManager.default.removeItem(at: Files.url("lastfm_history.json"))
            defaults.set(user, forKey: "lastfmHistoryUser")
        }
        var all = await Task.detached(priority: .userInitiated) { Self.readHistoryFile() }.value
        // Another device already imported it? Take it from the server instead of Last.fm.
        if all.isEmpty, let c = AppModel.shared.server {
            historyStatus = "Getting your history from your server…"
            all = await fetchSharedHistory(c, user: user)
        }
        let newest = all.last?.time ?? 0
        var params = ["user": user, "limit": "200", "to": "\(Int64(Date().timeIntervalSince1970))"]
        if newest > 0 { params["from"] = "\(newest + 1)" }
        do {
            let first = try await historyPage(params, page: 1)
            let pages = max(1, first.pages)
            var byPage: [Int: [Scrobble]] = [1: first.items]
            var next = 2
            var done = 1
            historyStatus = pages > 1 ? "Importing… \(done * 100 / pages)%" : "Importing…"
            try await withThrowingTaskGroup(of: (Int, [Scrobble]).self) { group in
                func start() {
                    guard next <= pages else { return }
                    let n = next
                    next += 1
                    group.addTask { (n, try await self.historyPage(params, page: n).items) }
                }
                for _ in 0..<4 { start() }
                while let (n, items) = try await group.next() {
                    byPage[n] = items
                    done += 1
                    historyStatus = "Importing… \(done * 100 / pages)%"
                    start()
                }
            }
            let fresh = (1...pages).flatMap { byPage[$0] ?? [] }
            let existing = all
            all = await Task.detached(priority: .userInitiated) { () -> [Scrobble] in
                var seen = Set(existing.map(\.time))
                let merged = existing + fresh.filter { $0.time > newest && seen.insert($0.time).inserted }.sorted { $0.time < $1.time }
                Files.save(merged, "lastfm_history.json")
                return merged
            }.value
            historyCount = all.count
            historyUpdated = Date()
            defaults.set(historyCount, forKey: "lastfmHistoryCount")
            defaults.set(historyUpdated, forKey: "lastfmHistoryUpdated")
            historyVersion += 1
            // Then put it on the server, so the other devices don't have to import it.
            if let c = AppModel.shared.server {
                historyStatus = "Saving it on your server for your other devices…"
                await shareHistory(c, user: user, all: all)
            }
            historyStatus = nil
        } catch {
            DebugLog.warn("lastfm", "History import failed: \(error.localizedDescription)")
            historyStatus = "Couldn't reach Last.fm. Check your connection."
        }
    }

    // MARK: The history shared through the server (HistoryShare in LinkedCore, same as Android)

    nonisolated private static let pack = "IPH1:"

    /// Takes the history parts from the server (for this Last.fm account) and saves them here.
    private func fetchSharedHistory(_ c: ServerConfig, user: String) async -> [Scrobble] {
        guard let named = try? await Subsonic.playlistsNamed(c, prefix: HistoryShare.shared.PREFIX) else { return [] }
        let parts = named.compactMap { name, id in HistoryShare.shared.partOf(name: name).map { (Int($0.int32Value), id) } }.sorted { $0.0 < $1.0 }
        guard !parts.isEmpty else { return [] }
        var texts: [String] = []
        for (i, (_, id)) in parts.enumerated() {
            historyStatus = "Getting your history from your server… \(i * 100 / parts.count)%"
            if let t = try? await Subsonic.playlistComment(c, id: id) { texts.append(t) }
        }
        let result = await Task.detached(priority: .userInitiated) { () -> [Scrobble] in
            var byTime: [Int64: Scrobble] = [:]
            for t in texts {
                guard let json = SyncEngine.unpack(Self.pack, t), let part = try? HistoryShare.shared.decode(text: json),
                      part.user.lowercased() == user.lowercased() else { continue }
                for item in part.items {
                    byTime[item.time] = Scrobble(time: item.time, artist: item.artist, title: item.title, album: item.album)
                }
            }
            let all = byTime.values.sorted { $0.time < $1.time }
            if !all.isEmpty { Files.save(all, "lastfm_history.json") }
            return all
        }.value
        if !result.isEmpty {
            var shared: [String: Int] = [:]
            for p in stride(from: 0, to: result.count, by: 25_000) { shared["\(p / 25_000 + 1)"] = min(25_000, result.count - p) }
            defaults.set(shared, forKey: "lastfmShared")
        }
        return result
    }

    /// Puts the parts this iPhone has more of than it last put there (normally just the newest) on the server.
    private func shareHistory(_ c: ServerConfig, user: String, all: [Scrobble]) async {
        var shared = (defaults.dictionary(forKey: "lastfmShared") as? [String: Int]) ?? [:]
        let size = 25_000
        let changed = stride(from: 0, to: all.count, by: size).map { $0 / size + 1 }.filter { part in
            (shared["\(part)"] ?? 0) < min(size, all.count - (part - 1) * size)
        }
        guard !changed.isEmpty, let existing = try? await Subsonic.playlistsNamed(c, prefix: HistoryShare.shared.PREFIX) else { return }
        for part in changed {
            let start = (part - 1) * size
            let slice = Array(all[start..<min(all.count, start + size)])
            let text = await Task.detached(priority: .utility) { () -> String? in
                let items = slice.map { HistoryItem(time: $0.time, artist: $0.artist, title: $0.title, album: $0.album) }
                return SyncEngine.pack(Self.pack, HistoryShare.shared.encode(part: HistoryPart(user: user, part: Int32(part), items: items)))
            }.value
            guard let text else { continue }
            let name = HistoryShare.shared.nameFor(part: Int32(part))
            guard (try? await Subsonic.writePlaylistComment(c, id: existing[name], name: name, text: text)) != nil else { return }
            shared["\(part)"] = slice.count
            defaults.set(shared, forKey: "lastfmShared")
        }
    }
}
