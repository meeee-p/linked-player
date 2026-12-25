import Foundation
import Observation
import LinkedCore

/// An error answer from Last.fm, with its code (see `ScrobbleRules`).
struct LastFmError: LocalizedError {
    let code: Int
    let message: String
    var errorDescription: String? { message }
}

/// Last.fm: sign-in (in the browser, no password typed into the app), scrobbling with a queue that
/// waits while offline, now playing and love. Same rules as the Android app: a play counts at half the
/// song or 4 minutes, scrobbled with its start time. The listening history is [LastFmHistory].
@Observable
@MainActor
final class LastFmClient {
    static let shared = LastFmClient()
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
    private func saveQueue() { Files.save(queue, "scrobble_queue.json") }
    var pendingCount: Int { queue.count }

    /// Everything you ever scrobbled, for combined stats.
    let history = LastFmHistory()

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
        req.setForm(p)
        return try await send(req)
    }

    /// A public GET for the signed-in user (history).
    func get(_ method: String, _ params: [String: String]) async throws -> [String: Any] {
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

    /// Last.fm sends a list with one thing in it as just that thing.
    static func list(_ json: Any?) -> [[String: Any]] {
        json as? [[String: Any]] ?? (json as? [String: Any]).map { [$0] } ?? []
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
        saveQueue()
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
                saveQueue()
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
                    saveQueue()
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
        for (i, item) in Self.list(scrobbles["scrobble"]).enumerated() where i < batch.count {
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
}
