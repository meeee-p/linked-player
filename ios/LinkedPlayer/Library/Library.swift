import Foundation
import Observation
import LinkedCore

/// The songs: the server's and the iPhone's own, joined ([Shelves]), what can play right now, and which
/// copy of a song is the better one.
@Observable
@MainActor
final class Library {
    private static let file = "server_library.json"

    @ObservationIgnored private let settings: Settings
    /// Told when the songs changed.
    @ObservationIgnored var changed: () -> Void = {}

    private(set) var serverSongs: [Song] = Files.load([Song].self, file) ?? []
    private(set) var deviceSongs: [Song] = []
    private var shelves = Shelves()
    /// Sorted song lists, kept until the library changes.
    @ObservationIgnored private var sortedSongs: [SongSort: [Song]] = [:]

    var songs: [Song] { shelves.songs }
    var songsById: [String: Song] { shelves.songsById }
    var albums: [Album] { shelves.albums }
    var albumsById: [String: Album] { shelves.albumsById }
    var artists: [Artist] { shelves.artists }
    /// iPhone song id → its server copy's id, and the other way round.
    var serverCopyOf: [String: String] { shelves.serverCopyOf }
    var deviceCopyOf: [String: String] { shelves.deviceCopyOf }
    /// How many server songs are hidden because the iPhone has them.
    var hiddenCopies: Int { shelves.deviceCopyOf.count }

    init(_ settings: Settings) { self.settings = settings }

    /// Joins the server's songs and the iPhone's anew.
    func rebuild() {
        shelves = Shelves(server: serverSongs, device: settings.useDeviceLibrary ? deviceSongs : [], hideCopies: settings.hideCopies)
        sortedSongs = [:]
        changed()
    }

    // MARK: Where the songs come from

    /// The iPhone's own library has been read (or isn't used). Server sync waits for it: before
    /// that, songs saved under iPhone ids can't be named and would look removed.
    private(set) var ready = false

    /// Reads the iPhone's music library (after the person allows it once).
    func loadDeviceSongs() async {
        defer { ready = true }
        guard settings.useDeviceLibrary else { return }
        let start = Date()
        deviceSongs = await DeviceLibrary.songs()
        DebugLog.info("library", "Loaded \(deviceSongs.count) iPhone songs in \(Int(Date().timeIntervalSince(start) * 1000)) ms")
        rebuild()
        Task { await probeCopies() }
    }

    /// The server's song list came in.
    func setServerSongs(_ songs: [Song]) {
        serverSongs = songs
        Files.saveLater(songs, Self.file)
        rebuild()
        Task { await probeCopies() }
    }

    /// Disconnected, or connected to another server.
    func forgetServerSongs() {
        serverSongs = []
        Files.delete(Self.file)
        rebuild()
    }

    // MARK: Finding songs

    /// The song shown for [id] (a hidden server copy's iPhone copy, or the song itself).
    func song(_ id: String) -> Song? { songsById[id] ?? deviceCopyOf[id].flatMap { songsById[$0] } }

    func songs(_ ids: [String]) -> [Song] {
        var seen = Set<String>()
        return ids.compactMap(song).filter { seen.insert($0.id).inserted }
    }

    func canonical(_ id: String) -> String { deviceCopyOf[id] ?? id }

    /// All songs in [sort] order.
    func sorted(_ sort: SongSort) -> [Song] {
        if let there = sortedSongs[sort] { return there }
        let list = sort.sorted(songs)
        sortedSongs[sort] = list
        return list
    }

    // MARK: Offline: only songs that can play without a connection are shown and queued

    /// Set by NetworkState: no connection at all.
    var noConnection = false { didSet { if noConnection != oldValue { refreshSaved() } } }
    /// Set by ServerLink: there's a connection, but the server doesn't answer (it's off, or Tailscale is).
    var serverAway = false { didSet { if serverAway != oldValue { refreshSaved() } } }
    var offline: Bool { settings.offline || offlineByItself }
    /// Turning it off by hand wouldn't change anything.
    var offlineByItself: Bool { noConnection || serverAway }
    /// Why it's on, in a few words.
    var offlineReason: String { noConnection ? "No connection" : serverAway ? "Server not reachable" : "Offline mode" }
    /// Server songs saved whole in the song cache.
    private var saved = Set<String>()

    func refreshSaved() { saved = offline ? StreamCache.savedIds() : [] }

    /// Whether a song can play now (always, unless offline).
    func canPlay(_ s: Song) -> Bool { !offline || s.isDevice || saved.contains(s.id) }
    func playable(_ list: [Song]) -> [Song] { offline ? list.filter(canPlay) : list }
    func playable(_ list: [Album]) -> [Album] { offline ? list.filter { $0.songs.contains(where: canPlay) } : list }
    func playable(_ list: [Artist]) -> [Artist] { offline ? list.filter { $0.songs.contains(where: canPlay) } : list }

    // MARK: The iPhone's copy and the server's

    /// What the iPhone's own files really are (codec, bit rate…), found out as needed.
    private(set) var deviceAudio: [String: AudioDetails] = [:]
    @ObservationIgnored private var probing = Set<String>()

    /// The server copy of a song (itself, for a server song), for streaming, radio and sync.
    func serverSong(_ song: Song) -> Song? {
        song.isDevice ? serverCopyOf[song.id].flatMap { shelves.serverById[$0] } : song
    }

    /// For an iPhone song: its server copy when that's lossless, the iPhone's file is compressed,
    /// "Play the better copy" is on and the streaming quality right now is Original.
    func betterServerCopy(_ song: Song) -> Song? {
        guard !offline, settings.preferBetterCopy, song.isDevice, settings.quality == .original,
              let details = deviceAudio[song.id], !details.lossless,
              let server = serverSong(song), server.isLossless else { return nil }
        return server
    }

    /// Finds out what an iPhone song's file really is (for the badge and "Play the better copy").
    func probe(_ song: Song) async {
        guard song.isDevice, deviceAudio[song.id] == nil, !probing.contains(song.id),
              let a = song.assetURL, let url = URL(string: a) else { return }
        probing.insert(song.id)
        if let details = await AudioProbe.probe(url) { deviceAudio[song.id] = details }
        probing.remove(song.id)
    }

    /// Checks the iPhone songs that have a lossless copy on the server, so the better copy can be
    /// chosen the moment one starts. In the background, one after another.
    private func probeCopies() async {
        for song in deviceSongs where deviceAudio[song.id] == nil && serverSong(song)?.isLossless == true { await probe(song) }
    }
}
