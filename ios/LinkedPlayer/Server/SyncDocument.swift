import Foundation
import LinkedCore

/// The sync data as text, as every app writes it: "IPS1:" + base64(raw DEFLATE(JSON)).
enum SyncDocument {
    private static let prefix = "IPS1:"

    static var empty: SyncEnvelope { SyncEnvelope(format: 1, rev: 0, writer: "", data: emptyData) }
    static var emptyData: SyncData {
        SyncData(favorites: [], favoriteAlbums: [], favoriteArtists: [], groups: [], playlists: [], plays: [], history: [], historyClearedAt: 0, paths: [:], removed: [])
    }

    static func encode(_ data: SyncData, rev: Int64, writer: String) throws -> String {
        guard let text = pack(prefix, SyncJson.shared.encode(envelope: SyncEnvelope(format: 1, rev: rev, writer: writer, data: data))) else {
            throw SubsonicError(message: "Couldn't pack the sync data.")
        }
        return text
    }

    static func decode(_ text: String) throws -> SyncEnvelope {
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return empty }
        guard text.hasPrefix(prefix) else {
            throw SubsonicError(message: "The sync data on the server is from a newer version of the app. Update the app.")
        }
        guard let json = unpack(prefix, text) else { throw SubsonicError(message: "The sync data on the server couldn't be read.") }
        return try SyncJson.shared.decode(text: json)
    }

    /// [prefix] + base64(raw DEFLATE([text])).
    static func pack(_ prefix: String, _ text: String) -> String? {
        guard let packed = try? (Data(text.utf8) as NSData).compressed(using: .zlib) else { return nil }
        return prefix + (packed as Data).base64EncodedString()
    }

    static func unpack(_ prefix: String, _ text: String) -> String? {
        guard text.hasPrefix(prefix), let packed = Data(base64Encoded: String(text.dropFirst(prefix.count))),
              let raw = try? (packed as NSData).decompressed(using: .zlib) else { return nil }
        return String(data: raw as Data, encoding: .utf8)
    }
}

/// The state after the last sync, for one server and user: what changed since is what this iPhone changed.
enum SyncBase {
    private static let file = "sync_base.json"
    private static func owner(_ c: ServerConfig) -> String { c.url + "|" + c.user }

    static func read(_ c: ServerConfig) -> SyncData {
        guard UserDefaults.standard.string(forKey: "syncBaseOwner") == owner(c),
              let text = try? String(contentsOf: Files.url(file), encoding: .utf8),
              let base = try? SyncJson.shared.decodeData(text: text) else { return SyncDocument.emptyData }
        return base
    }

    static func write(_ data: SyncData, _ c: ServerConfig) {
        try? Data(SyncJson.shared.encodeData(data: data).utf8).write(to: Files.url(file), options: .atomic)
        UserDefaults.standard.set(owner(c), forKey: "syncBaseOwner")
    }

    static func forget() { try? FileManager.default.removeItem(at: Files.url(file)) }
}
