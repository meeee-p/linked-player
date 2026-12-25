import Foundation

/// What the devices share is kept on the server in hidden playlists of your own: the sync data, a week of
/// its history, and your Last.fm history. The data is the playlist's description.
extension Subsonic {
    /// The one with the sync data (the same name as on Android).
    static let syncPlaylist = "Linked Player sync data (don't edit or delete)"

    private static func ownPlaylists(_ c: ServerConfig) async throws -> [(id: String, name: String)] {
        objects(try await call(c, "getPlaylists"), "playlists", "playlist").compactMap { p in
            guard let id = p["id"] as? String, let name = p["name"] as? String, (p["owner"] as? String ?? c.user) == c.user else { return nil }
            return (id, name)
        }
    }

    /// This user's playlists whose names start with [prefix]: name → id.
    static func playlistsNamed(_ c: ServerConfig, prefix: String) async throws -> [String: String] {
        await renameOldPlaylists(c)
        return try await ownPlaylists(c).filter { $0.name.hasPrefix(prefix) }.keyed(by: \.name).mapValues(\.id)
    }

    static func playlistComment(_ c: ServerConfig, id: String) async throws -> String {
        let p = try await call(c, "getPlaylist", ["id": id])["playlist"] as? [String: Any]
        return p?["comment"] as? String ?? ""
    }

    /// Saves [text] as a hidden playlist's description, making it (named [name]) if [id] is nil. Returns its id.
    @discardableResult
    static func writePlaylistComment(_ c: ServerConfig, id: String?, name: String, text: String) async throws -> String {
        var id = id
        if id == nil {
            let made = try await call(c, "createPlaylist", ["name": name])["playlist"] as? [String: Any]
            id = made?["id"] as? String
        }
        if id == nil { id = try await playlistsNamed(c, prefix: name)[name] }
        guard let id else { throw SubsonicError(message: "The server didn't make the playlist.") }
        _ = try await call(c, "updatePlaylist", ["playlistId": id, "comment": text, "public": "false"], post: true)
        return id
    }

    static func deletePlaylist(_ c: ServerConfig, id: String) async throws {
        _ = try await call(c, "deletePlaylist", ["id": id])
    }

    /// The sync data and its playlist's id, or nil if there isn't any yet.
    static func readSyncData(_ c: ServerConfig) async throws -> (id: String, text: String)? {
        guard let id = try await playlistsNamed(c, prefix: syncPlaylist)[syncPlaylist] else { return nil }
        return (id, try await playlistComment(c, id: id))
    }

    /// Saves the sync data, making its playlist if [id] is nil. Returns its id.
    static func writeSyncData(_ c: ServerConfig, id: String?, text: String) async throws -> String {
        try await writePlaylistComment(c, id: id, name: syncPlaylist, text: text)
    }

    /// Hidden playlists from before the app was renamed ("Inorder Player …") get the new name once.
    @MainActor private static var renamedOld = false

    @MainActor private static func renameOldPlaylists(_ c: ServerConfig) async {
        guard !renamedOld, let all = try? await ownPlaylists(c) else { return }
        let names = Set(all.map(\.name))
        for p in all where p.name.hasPrefix("Inorder Player ") {
            let renamed = "Linked Player " + p.name.dropFirst("Inorder Player ".count)
            if !names.contains(renamed) { _ = try? await call(c, "updatePlaylist", ["playlistId": p.id, "name": renamed]) }
        }
        renamedOld = true
    }
}
