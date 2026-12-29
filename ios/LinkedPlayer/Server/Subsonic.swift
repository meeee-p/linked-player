import Foundation
import CryptoKit
import Security

/// Streaming quality: Original sends the file as is; the others ask the server to convert to MP3.
enum StreamQuality: String, CaseIterable, Codable, Identifiable {
    case original, high, medium, low
    var id: String { rawValue }
    var kbps: Int {
        switch self {
        case .original: return 0
        case .high: return 320
        case .medium: return 192
        case .low: return 128
        }
    }
    var label: String { self == .original ? "Original" : "\(kbps) kbps" }
}

struct ServerConfig: Codable, Equatable {
    var url: String
    var user: String
    var salt: String
    var token: String
}

struct SubsonicError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

/// The music server (Navidrome or another Subsonic server). The password is never stored:
/// Subsonic accepts md5(password + salt) with the salt.
enum Subsonic {
    static let apiVersion = "1.16.1"
    static let client = "LinkedPlayer"

    static func md5(_ s: String) -> String {
        Insecure.MD5.hash(data: Data(s.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func makeConfig(url: String, user: String, password: String) -> ServerConfig {
        var bytes = [UInt8](repeating: 0, count: 8)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        let salt = bytes.map { String(format: "%02x", $0) }.joined()
        var u = url.trimmingCharacters(in: .whitespaces)
        while u.hasSuffix("/") { u.removeLast() }
        if !u.hasPrefix("http://") && !u.hasPrefix("https://") { u = "https://" + u }
        return ServerConfig(url: u, user: user.trimmingCharacters(in: .whitespaces), salt: salt, token: md5(password + salt))
    }

    static func authItems(_ c: ServerConfig) -> [URLQueryItem] {
        [
            URLQueryItem(name: "u", value: c.user), URLQueryItem(name: "t", value: c.token),
            URLQueryItem(name: "s", value: c.salt), URLQueryItem(name: "v", value: apiVersion),
            URLQueryItem(name: "c", value: client),
        ]
    }

    static func url(_ c: ServerConfig, _ method: String, _ params: [String: String] = [:]) -> URL? {
        guard var comps = URLComponents(string: c.url + "/rest/" + method) else { return nil }
        comps.queryItems = authItems(c) + [URLQueryItem(name: "f", value: "json")] + params.map { URLQueryItem(name: $0.key, value: $0.value) }
        // "+" stays literal in queries; servers read it as a space.
        comps.percentEncodedQuery = comps.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        return comps.url
    }

    /// One API call. With [post], the parameters go in a form body (for long values, like the sync data).
    static func call(_ c: ServerConfig, _ method: String, _ params: [String: String] = [:], post: Bool = false) async throws -> [String: Any] {
        guard let url = url(c, method, post ? [:] : params) else { throw SubsonicError(message: "That server address doesn't look right.") }
        var req = URLRequest(url: url, timeoutInterval: 60)
        req.setValue("LinkedPlayer/1.0 (iOS)", forHTTPHeaderField: "User-Agent")
        if post { req.setForm(params) }
        guard let (data, response) = try? await URLSession.shared.data(for: req) else {
            throw SubsonicError(message: "Couldn't reach the server. Check the address and that it's running.")
        }
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw SubsonicError(message: "The server answered with error \(http.statusCode). Check the address.")
        }
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let root = json["subsonic-response"] as? [String: Any] else {
            throw SubsonicError(message: "That address isn't a Subsonic music server.")
        }
        if (root["status"] as? String) != "ok" {
            let err = root["error"] as? [String: Any]
            let code = err?["code"] as? Int
            if code == 40 || code == 41 { throw SubsonicError(message: "Wrong username or password.") }
            throw SubsonicError(message: (err?["message"] as? String) ?? "The server returned an error.")
        }
        return root
    }

    /// Whether the server answers at all (also when it turns the login down). Gives up sooner than other requests.
    static func answers(_ c: ServerConfig) async -> Bool {
        guard let url = url(c, "ping") else { return false }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8)
        req.setValue("LinkedPlayer/1.0 (iOS)", forHTTPHeaderField: "User-Agent")
        guard let (data, response) = try? await URLSession.shared.data(for: req),
              let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else { return false }
        return String(decoding: data, as: UTF8.self).contains("subsonic-response")
    }

    /// A list in an answer: the server wraps it in an object ([outer]).
    static func objects(_ root: [String: Any], _ outer: String, _ inner: String) -> [[String: Any]] {
        (root[outer] as? [String: Any])?[inner] as? [[String: Any]] ?? []
    }

    // MARK: Server status

    struct Status: Sendable {
        var software: String
        var version: String
        var songs: Int
        var folders: Int
        var lastScan: Date?
        var scanning: Bool
        var pingMs: Int
    }

    /// What the server says about itself (Server tab → Server Status).
    static func status(_ c: ServerConfig) async throws -> Status {
        let t0 = Date()
        let ping = try await call(c, "ping")
        let pingMs = Int(Date().timeIntervalSince(t0) * 1000)
        let scan = (try? await call(c, "getScanStatus"))?["scanStatus"] as? [String: Any]
        let type = (ping["type"] as? String) ?? ""
        return Status(
            software: type.isEmpty ? "Subsonic server" : type.capitalized,
            version: ping["serverVersion"] as? String ?? "",
            songs: scan?["count"] as? Int ?? 0,
            folders: scan?["folderCount"] as? Int ?? 0,
            lastScan: date(scan?["lastScan"] as? String),
            scanning: scan?["scanning"] as? Bool ?? false,
            pingMs: pingMs
        )
    }

    /// Asks the server to look for new and changed music (Navidrome: admin users only).
    static func startScan(_ c: ServerConfig) async throws {
        do { _ = try await call(c, "startScan") } catch let e as SubsonicError {
            throw SubsonicError(message: "The server didn't start a scan. On Navidrome only admin users can (\(e.message))")
        }
    }

    // MARK: Library

    /// Every song on the server (an empty search returns everything on Navidrome).
    static func allSongs(_ c: ServerConfig) async throws -> [Song] {
        var out: [Song] = []
        var offset = 0
        while true {
            let root = try await call(c, "search3", ["query": "", "songCount": "500", "songOffset": "\(offset)", "artistCount": "0", "albumCount": "0"])
            let page = objects(root, "searchResult3", "song")
            out += page.compactMap(song)
            if page.count < 500 { break }
            offset += 500
        }
        if out.isEmpty {
            // Fallback: walk every album.
            var albumOffset = 0
            while true {
                let root = try await call(c, "getAlbumList2", ["type": "alphabeticalByName", "size": "500", "offset": "\(albumOffset)"])
                let albums = objects(root, "albumList2", "album")
                for case let id as String in albums.map({ $0["id"] }) {
                    out += objects(try await call(c, "getAlbum", ["id": id]), "album", "song").compactMap(song)
                }
                if albums.count < 500 { break }
                albumOffset += 500
            }
        }
        return out
    }

    /// The server's dates, with or without parts of a second.
    static func date(_ text: String?) -> Date? { text.flatMap { withParts.date(from: $0) ?? whole.date(from: $0) } }
    private static let whole = ISO8601DateFormatter()
    private static let withParts: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()

    static func song(_ o: [String: Any]) -> Song? {
        guard let id = o["id"] as? String, (o["isVideo"] as? Bool) != true else { return nil }
        func str(_ k: String) -> String { (o[k] as? String) ?? "" }
        func int(_ k: String) -> Int { (o[k] as? Int) ?? Int((o[k] as? Double) ?? 0) }
        let artist = str("artist").isEmpty ? "Unknown artist" : str("artist")
        var albumArtist = ((o["albumArtists"] as? [[String: Any]])?.first?["name"] as? String) ?? str("displayAlbumArtist")
        if albumArtist == artist { albumArtist = "" }
        let replayGain = o["replayGain"] as? [String: Any]
        func gain(_ k: String) -> Double? { (replayGain?[k] as? NSNumber)?.doubleValue.nilIfNotFinite }
        return Song(
            id: id,
            title: str("title").isEmpty ? "Unknown title" : str("title"),
            artist: artist,
            album: str("album").isEmpty ? "Unknown album" : str("album"),
            albumArtist: albumArtist,
            albumId: str("albumId").isEmpty ? "album:" + str("album") : str("albumId"),
            duration: Double(int("duration")),
            track: int("track"),
            disc: int("discNumber"),
            year: int("year"),
            genre: str("genre"),
            created: date(str("created")) ?? .distantPast,
            coverArt: (o["coverArt"] as? String).flatMap { $0.isEmpty ? nil : $0 },
            suffix: str("suffix"),
            bitRate: int("bitRate"),
            sampleRate: int("samplingRate"),
            bitDepth: int("bitDepth"),
            size: Int64(int("size")),
            serverPath: str("path").isEmpty ? nil : str("path"),
            trackGain: gain("trackGain"),
            albumGain: gain("albumGain")
        )
    }

    /// A song's file, or an MP3 the server makes of it. Never with estimateContentLength: the size it makes
    /// up is too big, and Apple's player then waits forever for the rest at the end of the song.
    static func streamURL(_ c: ServerConfig, songId: String, quality: StreamQuality) -> URL? {
        var p = ["id": songId]
        if quality == .original {
            p["format"] = "raw"
        } else {
            p["maxBitRate"] = "\(quality.kbps)"
            p["format"] = "mp3"
        }
        return url(c, "stream", p)
    }

    static func coverURL(_ c: ServerConfig, coverArt: String, size: Int) -> URL? {
        url(c, "getCoverArt", ["id": coverArt, "size": "\(size)"])
    }

    /// Songs like this one (Navidrome asks Last.fm), as server song ids.
    static func similarSongs(_ c: ServerConfig, songId: String, count: Int = 60) async throws -> [String] {
        objects(try await call(c, "getSimilarSongs", ["id": songId, "count": "\(count)"]), "similarSongs", "song").compactMap { $0["id"] as? String }
    }

    /// A song's title, artist and album, if the server still knows the id.
    static func songName(_ c: ServerConfig, id: String) async -> (String, String, String)? {
        guard let root = try? await call(c, "getSong", ["id": id]), let song = root["song"] as? [String: Any],
              let title = song["title"] as? String, !title.isEmpty else { return nil }
        return (title, song["artist"] as? String ?? "", song["album"] as? String ?? "")
    }
}

private extension Double {
    var nilIfNotFinite: Double? { isFinite ? self : nil }
}
