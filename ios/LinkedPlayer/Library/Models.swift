import Foundation
import LinkedCore

/// A song: from the server (id = the server's song id) or from the iPhone's music library
/// (id = "device:<persistent id>"). Server ids are the same on every device, which is what server
/// sync uses (see SyncedLibrary).
struct Song: Codable, Identifiable, Hashable {
    var id: String
    var title: String
    var artist: String
    var album: String
    var albumArtist: String = ""
    /// The server's album id, or "device-album:<id>" for the iPhone's own songs.
    var albumId: String
    var duration: Double = 0
    var track: Int = 0
    var disc: Int = 0
    var year: Int = 0
    var genre: String = ""
    var created: Date = .distantPast
    var coverArt: String? = nil
    var suffix: String = ""
    var bitRate: Int = 0
    var sampleRate: Int = 0
    var bitDepth: Int = 0
    var size: Int64 = 0
    /// For the iPhone's own songs: the file to play (ipod-library://…).
    var assetURL: String? = nil
    /// Where a server song's file is on the server, to find it again if the server gives it a new id.
    var serverPath: String? = nil
    /// ReplayGain (dB) the server read from a server song's tags, for volume leveling.
    var trackGain: Double? = nil
    var albumGain: Double? = nil

    var isDevice: Bool { id.hasPrefix("device:") }
    /// The artist the library files it under (the album artist when there is one).
    var libraryArtist: String { albumArtist.isEmpty ? artist : albumArtist }
    /// (An .m4a file can be Apple Lossless too.)
    var isLossless: Bool { AudioFormat.shared.isLossless(suffix: suffix, bitDepth: Int32(bitDepth), bitRate: Int32(bitRate)) }
}

struct Album: Identifiable, Hashable {
    var id: String
    var title: String
    var artist: String
    var year: Int
    var songs: [Song]
    var created: Date
}

struct Artist: Identifiable, Hashable {
    var name: String
    var albums: [Album]
    var songs: [Song]
    var id: String { name }
}

/// Songs that belong together: shuffle plays them back to back, in this order.
struct LinkGroup: Codable, Identifiable, Hashable {
    var id: String
    var songIds: [String]
    /// Custom bar color (ARGB, like the Android app), or nil for automatic.
    var color: Int? = nil
    /// A name given by hand, or nil for the automatic one (made from its songs, `LinkedNames`).
    var name: String? = nil
}

struct Playlist: Codable, Identifiable, Hashable {
    var id: String
    var name: String
    var description: String = ""
    var favorite: Bool = false
    var songIds: [String] = []
    /// Links that only apply inside this playlist (they win over library-wide ones).
    var groups: [LinkGroup] = []
    /// A custom image (JPEG), or nil for the first song's cover.
    var art: Data? = nil
}

/// A counted play: half the song or 4 minutes (see the shared countsAsPlay rule).
struct PlayRecord: Codable, Hashable {
    var song: String
    /// When it started, in seconds.
    var start: Int64
    /// The song's length, in seconds.
    var length: Int64
}

struct HistoryEntry: Codable, Hashable, Identifiable {
    var song: String
    /// Milliseconds.
    var at: Int64
    var id: String { "\(song)@\(at)" }
}

/// Everything in the library that only exists in this app, kept the same on every device
/// through the server (SyncEngine). Saved as JSON in Application Support.
struct LibraryState: Codable, Equatable {
    /// Favorite songs, newest first.
    var favorites: [String] = []
    var favoriteAlbums: Set<String> = []
    /// By name key (see nameKey).
    var favoriteArtists: Set<String> = []
    var groups: [LinkGroup] = []
    var playlists: [Playlist] = []
    var plays: [PlayRecord] = []
    var history: [HistoryEntry] = []
    var historyClearedAt: Int64 = 0
}
