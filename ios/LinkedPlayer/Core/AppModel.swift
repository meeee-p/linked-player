import Foundation
import SwiftUI
import Observation
import LinkedCore

enum SongSort: String, CaseIterable, Identifiable {
    case title = "Title", artist = "Artist", recent = "Recently Added"
    var id: String { rawValue }
}

enum AlbumSort: String, CaseIterable, Identifiable {
    case artist = "Artist", newest = "Year (Newest)", oldest = "Year (Oldest)", recent = "Recently Added"
    var id: String { rawValue }
}

enum ThemeMode: String, CaseIterable, Identifiable {
    case system = "Match iPhone", light = "Light", dark = "Dark"
    var id: String { rawValue }
    var scheme: ColorScheme? {
        switch self {
        case .system: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }
}

/// The accent colors (the same choices as the Android app).
enum AccentChoice: String, CaseIterable, Identifiable {
    case red = "Red", pink = "Pink", orange = "Orange", green = "Green", teal = "Teal", blue = "Blue", indigo = "Indigo", purple = "Purple"
    var id: String { rawValue }
    var color: Color {
        switch self {
        case .red: return Color(red: 1.0, green: 0.231, blue: 0.188)
        case .pink: return Color(red: 1.0, green: 0.176, blue: 0.333)
        case .orange: return Color(red: 1.0, green: 0.584, blue: 0.0)
        case .green: return Color(red: 0.204, green: 0.78, blue: 0.349)
        case .teal: return Color(red: 0.188, green: 0.69, blue: 0.78)
        case .blue: return Color(red: 0.0, green: 0.478, blue: 1.0)
        case .indigo: return Color(red: 0.345, green: 0.337, blue: 0.839)
        case .purple: return Color(red: 0.686, green: 0.322, blue: 0.871)
        }
    }
}

/// Where files live: Application Support/LinkedPlayer.
enum Files {
    static let dir: URL = {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("LinkedPlayer", isDirectory: true)
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        return base
    }()
    static func url(_ name: String) -> URL { dir.appendingPathComponent(name) }

    /// Returns whether it reached the disk.
    @discardableResult
    static func save<T: Encodable>(_ value: T, _ name: String) -> Bool {
        guard let data = try? JSONEncoder().encode(value) else { return false }
        return (try? data.write(to: url(name), options: .atomic)) != nil
    }

    static func load<T: Decodable>(_ type: T.Type, _ name: String) -> T? {
        try? loadChecked(type, name)
    }

    /// Like `load`, but a file that exists and can't be read throws, after a copy of it is kept as
    /// `<name>.unreadable-<time>` (so nothing in it is lost for good). A missing file gives nil.
    static func loadChecked<T: Decodable>(_ type: T.Type, _ name: String) throws -> T? {
        guard let data = try? Data(contentsOf: url(name)) else { return nil }
        do {
            return try JSONDecoder().decode(type, from: data)
        } catch {
            let kept = url("\(name).unreadable-\(Int(Date().timeIntervalSince1970))")
            try? data.write(to: kept, options: .atomic)
            DebugLog.error("app", "Couldn't read \(name) (\(error.localizedDescription)); a copy was kept")
            throw error
        }
    }
}

/// The app's state: the server, the library (server songs + the iPhone's own), favorites,
/// playlists, links, plays and History, and the settings. One instance, shared by every screen.
@Observable
@MainActor
final class AppModel {
    static let shared = AppModel()

    private let defaults = UserDefaults.standard

    // MARK: Settings (per device; not synced)

    var server: ServerConfig? { didSet { saveServer() } }
    var accent: AccentChoice = .red { didSet { defaults.set(accent.rawValue, forKey: "accent") } }
    var theme: ThemeMode = .system { didSet { defaults.set(theme.rawValue, forKey: "theme") } }
    var smartShuffle = true { didSet { defaults.set(smartShuffle, forKey: "smartShuffle") } }
    /// Volume leveling: "Off", "Track" (by song) or "Album" (as :core's `VolumeLeveling`).
    /// Changing it applies to the playing song at once, but not while the settings load at start:
    /// the player reads this model, which isn't made yet then (a loop that crashed iPhone 2.21 at launch).
    var leveling = "Off" { didSet { defaults.set(leveling, forKey: "leveling"); if loaded { Player.shared.applyLeveling() } } }
    @ObservationIgnored private var loaded = false
    var songSort: SongSort = .artist { didSet { defaults.set(songSort.rawValue, forKey: "songSort") } }
    var albumSort: AlbumSort = .artist { didSet { defaults.set(albumSort.rawValue, forKey: "albumSort") } }
    var wifiQuality: StreamQuality = .original { didSet { defaults.set(wifiQuality.rawValue, forKey: "wifiQuality") } }
    var mobileQuality: StreamQuality = .high { didSet { defaults.set(mobileQuality.rawValue, forKey: "mobileQuality") } }
    /// Show the iPhone's own music (synced from iTunes / Finder).
    var useDeviceLibrary = true { didSet { defaults.set(useDeviceLibrary, forKey: "useDeviceLibrary"); rebuildLibrary() } }
    /// Hide server songs that are also on the iPhone.
    var hideCopies = true { didSet { defaults.set(hideCopies, forKey: "hideCopies"); rebuildLibrary() } }
    var artColors = true { didSet { defaults.set(artColors, forKey: "artColors") } }
    /// Stream the server's lossless copy instead of the iPhone's compressed one (at Original quality).
    var preferBetterCopy = true { didSet { defaults.set(preferBetterCopy, forKey: "preferBetterCopy") } }
    /// Offline mode (as on Android): only songs that can play without a connection are shown and
    /// queued: the iPhone's own songs and server songs saved whole in the song cache.
    var offlineManual = false { didSet { defaults.set(offlineManual, forKey: "offline"); refreshOfflineSaved() } }
    /// Set by NetworkState: no connection at all.
    var noConnection = false { didSet { if noConnection != oldValue { refreshOfflineSaved() } } }
    var offline: Bool { offlineManual || noConnection }
    /// Server songs saved whole in the song cache at the quality that would play now.
    private(set) var offlineSaved = Set<String>()
    func refreshOfflineSaved() { offlineSaved = offline ? StreamCache.savedIds(for: currentQuality) : [] }
    /// Whether a song can play now (always, unless offline).
    func canPlay(_ s: Song) -> Bool { !offline || s.isDevice || offlineSaved.contains(s.id) }
    func playable(_ list: [Song]) -> [Song] { offline ? list.filter { canPlay($0) } : list }
    /// What the iPhone's own files really are (codec, bit rate…), found out as needed.
    private(set) var deviceAudio: [String: AudioDetails] = [:]
    @ObservationIgnored private var probing = Set<String>()

    // MARK: Library

    private(set) var serverSongs: [Song] = []
    private(set) var deviceSongs: [Song] = []
    private(set) var songs: [Song] = []
    private(set) var songsById: [String: Song] = [:]
    private(set) var albums: [Album] = []
    private(set) var albumsById: [String: Album] = [:]
    private(set) var artists: [Artist] = []
    private(set) var genres: [Genre] = []
    /// How many server songs are hidden because the iPhone has them.
    private(set) var hiddenCopies = 0
    /// iPhone song id → its server copy's id, and the other way round.
    private(set) var serverCopyOfDevice: [String: String] = [:]
    private(set) var deviceCopyOfServer: [String: String] = [:]
    private(set) var serverById: [String: Song] = [:]
    private(set) var lastLibrarySync: Date? = nil
    var librarySyncing = false
    var libraryStatus: String? = nil

    // MARK: Library data (synced)

    private(set) var state = LibraryState() { didSet { indexState() } }
    /// Favorite song ids as a set, and song id → linked groups (library-wide, then per playlist),
    /// so song rows don't search lists.
    private(set) var favoriteIds = Set<String>()
    private var libraryGroupOf: [String: LinkGroup] = [:]
    private var playlistGroupOf: [String: [String: LinkGroup]] = [:]
    /// Sorted song lists, kept until the library changes.
    @ObservationIgnored private var sortedCache: [SongSort: [Song]] = [:]

    private func indexState() {
        favoriteIds = Set(state.favorites)
        var lib: [String: LinkGroup] = [:]
        for g in state.groups { for id in g.songIds where lib[id] == nil { lib[id] = g } }
        libraryGroupOf = lib
        var pl: [String: [String: LinkGroup]] = [:]
        for p in state.playlists where !p.groups.isEmpty {
            var m: [String: LinkGroup] = [:]
            for g in p.groups { for id in g.songIds where m[id] == nil { m[id] = g } }
            pl[p.id] = m
        }
        playlistGroupOf = pl
    }

    /// All songs in [sort] order (cached).
    func sortedSongs(_ sort: SongSort) -> [Song] {
        if let hit = sortedCache[sort] { return hit }
        let list = sortSongs(songs, sort)
        sortedCache[sort] = list
        return list
    }
    /// Play counts and last-played times, from the plays.
    private(set) var playCounts: [String: Int] = [:]
    private(set) var lastPlayed: [String: Int64] = [:]

    var snack: String? = nil
    /// Goes up when server sync starts or ends, so the screens showing its status redraw.
    private(set) var syncTick = 0
    func syncStatusChanged() { syncTick += 1 }

    private init() {
        accent = AccentChoice(rawValue: defaults.string(forKey: "accent") ?? "") ?? .red
        theme = ThemeMode(rawValue: defaults.string(forKey: "theme") ?? "") ?? .system
        smartShuffle = defaults.object(forKey: "smartShuffle") as? Bool ?? true
        leveling = defaults.string(forKey: "leveling") ?? "Off"
        songSort = SongSort(rawValue: defaults.string(forKey: "songSort") ?? "") ?? .artist
        albumSort = AlbumSort(rawValue: defaults.string(forKey: "albumSort") ?? "") ?? .artist
        wifiQuality = StreamQuality(rawValue: defaults.string(forKey: "wifiQuality") ?? "") ?? .original
        mobileQuality = StreamQuality(rawValue: defaults.string(forKey: "mobileQuality") ?? "") ?? .high
        useDeviceLibrary = defaults.object(forKey: "useDeviceLibrary") as? Bool ?? true
        hideCopies = defaults.object(forKey: "hideCopies") as? Bool ?? true
        artColors = defaults.object(forKey: "artColors") as? Bool ?? true
        preferBetterCopy = defaults.object(forKey: "preferBetterCopy") as? Bool ?? true
        offlineManual = defaults.bool(forKey: "offline")
        if let data = defaults.data(forKey: "server") { server = try? JSONDecoder().decode(ServerConfig.self, from: data) }
        lastLibrarySync = defaults.object(forKey: "lastLibrarySync") as? Date
        serverSongs = Files.load([Song].self, "server_library.json") ?? []
        do {
            state = try Files.loadChecked(LibraryState.self, "library.json") ?? LibraryState()
        } catch {
            // A damaged library file (a copy is kept) must not look like "everything was removed by
            // hand" to the next sync: without the last synced state, the sync takes the server's copy.
            state = LibraryState()
            try? FileManager.default.removeItem(at: Files.url("sync_base.json"))
        }
        recountPlays()
        rebuildLibrary()
        refreshOfflineSaved()
        loaded = true
    }

    private func saveServer() {
        if let s = server, let data = try? JSONEncoder().encode(s) { defaults.set(data, forKey: "server") } else { defaults.removeObject(forKey: "server") }
    }

    func showSnack(_ text: String) { snack = text }

    // MARK: Loading

    /// Reads the iPhone's music library (after the person allows it once).
    /// The iPhone's own library has been read (or isn't used). Server sync waits for it: before
    /// that, songs saved under iPhone ids can't be named and would look removed.
    private(set) var libraryReady = false

    func loadDeviceLibrary() async {
        defer { libraryReady = true }
        guard useDeviceLibrary else { return }
        let t0 = Date()
        let found = await DeviceLibrary.songs()
        deviceSongs = found
        DebugLog.info("library", "Loaded \(found.count) iPhone songs in \(Int(Date().timeIntervalSince(t0) * 1000)) ms")
        rebuildLibrary()
        Task { await probeDeviceCopies() }
    }

    /// Downloads the server's song list.
    func syncLibrary(quiet: Bool = false) async {
        guard let c = server, !librarySyncing else { return }
        librarySyncing = true
        if !quiet { libraryStatus = "Syncing…" }
        defer { librarySyncing = false }
        do {
            let t0 = Date()
            let found = try await Subsonic.allSongs(c)
            // Disconnected (or connected to another server) meanwhile: these aren't its songs.
            guard server == c else { return }
            serverSongs = found
            DebugLog.info("server", "Library synced: \(found.count) songs in \(Int(Date().timeIntervalSince(t0))) s")
            Files.save(found, "server_library.json")
            lastLibrarySync = Date()
            defaults.set(lastLibrarySync, forKey: "lastLibrarySync")
            rebuildLibrary()
            Task { await probeDeviceCopies() }
            if !quiet { libraryStatus = "Up to date: \(songCount(found.count))." }
        } catch {
            guard server == c else { return }
            libraryStatus = error.localizedDescription
            DebugLog.warn("server", "Library sync failed: \(error.localizedDescription)")
        }
    }

    func connect(url: String, user: String, password: String) async {
        let c = Subsonic.makeConfig(url: url, user: user, password: password)
        libraryStatus = "Connecting…"
        do {
            _ = try await Subsonic.call(c, "ping")
            // Another server or user: a sync before its songs are here must not name this iPhone's songs by the old ones.
            if let old = server, old.url != c.url || old.user != c.user { forgetServerSongs() }
            server = c
            SyncEngine.reset()
            // The song list of the server before this one may still be on its way.
            while librarySyncing { try await Task.sleep(nanoseconds: 200_000_000) }
            await syncLibrary()
            await SyncEngine.shared.sync(self)
        } catch {
            libraryStatus = error.localizedDescription
            DebugLog.warn("server", "Couldn't connect: \(error.localizedDescription)")
        }
    }

    func disconnect() {
        server = nil
        SyncEngine.reset()
        libraryStatus = nil
        forgetServerSongs()
    }

    private func forgetServerSongs() {
        serverSongs = []
        try? FileManager.default.removeItem(at: Files.url("server_library.json"))
        rebuildLibrary()
    }

    /// Joins the server's songs and the iPhone's, hides duplicates, builds albums, artists, genres.
    func rebuildLibrary() {
        let device = useDeviceLibrary ? deviceSongs : []
        var serverForDevice: [String: String] = [:]
        var deviceForServer: [String: String] = [:]
        var kept: [Song] = []
        if hideCopies && !device.isEmpty {
            var byTitleAlbum: [String: [Song]] = [:]
            for d in device { byTitleAlbum[matchKey(d.title) + "|" + matchKey(d.album), default: []].append(d) }
            for s in serverSongs {
                let artists = Set([matchKey(s.artist), matchKey(s.libraryArtist)])
                if let copy = byTitleAlbum[matchKey(s.title) + "|" + matchKey(s.album)]?.first(where: { d in
                    !artists.isDisjoint(with: [matchKey(d.artist), matchKey(d.libraryArtist)]) &&
                        (d.duration <= 0 || s.duration <= 0 || abs(d.duration - s.duration) <= 4)
                }) {
                    serverForDevice[copy.id] = s.id
                    deviceForServer[s.id] = copy.id
                } else {
                    kept.append(s)
                }
            }
        } else {
            kept = serverSongs
        }
        serverCopyOfDevice = serverForDevice
        deviceCopyOfServer = deviceForServer
        serverById = Dictionary(serverSongs.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        hiddenCopies = serverSongs.count - kept.count
        songs = device + kept
        sortedCache = [:]
        songsById = Dictionary(songs.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })

        var byAlbum: [String: [Song]] = [:]
        for s in songs { byAlbum[s.albumId, default: []].append(s) }
        albums = byAlbum.map { id, list in
            let sorted = list.sorted { ($0.disc, $0.track, $0.title) < ($1.disc, $1.track, $1.title) }
            let first = sorted[0]
            return Album(id: id, title: first.album, artist: first.libraryArtist, year: sorted.map(\.year).max() ?? 0, songs: sorted, created: sorted.map(\.created).max() ?? .distantPast)
        }.sorted { (nameKey($0.artist), $0.year, nameKey($0.title)) < (nameKey($1.artist), $1.year, nameKey($1.title)) }
        albumsById = Dictionary(albums.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })

        var byArtist: [String: [Album]] = [:]
        for a in albums { byArtist[nameKey(a.artist), default: []].append(a) }
        artists = byArtist.values.map { list in
            Artist(name: list[0].artist, albums: list.sorted { $0.year < $1.year }, songs: list.flatMap(\.songs))
        }.sorted { nameKey($0.name) < nameKey($1.name) }

        var byGenre: [String: [Song]] = [:]
        for s in songs where !s.genre.isEmpty { byGenre[s.genre, default: []].append(s) }
        genres = byGenre.map { Genre(name: $0.key, songs: $0.value) }.sorted { $0.name.lowercased() < $1.name.lowercased() }
        recountPlays()
        adoptDeviceCopies()
    }

    /// The song shown for [id] (a hidden server copy's iPhone copy, or the song itself).
    func song(_ id: String) -> Song? { songsById[id] ?? deviceCopyOfServer[id].flatMap { songsById[$0] } }
    func songs(_ ids: [String]) -> [Song] {
        var seen = Set<String>()
        return ids.compactMap { song($0) }.filter { seen.insert($0.id).inserted }
    }
    func canonical(_ id: String) -> String { deviceCopyOfServer[id] ?? id }

    /// Favorites, links and playlists saved under a server id point at the iPhone's copy once it has one.
    private func adoptDeviceCopies() {
        guard !deviceCopyOfServer.isEmpty else { return }
        var s = state
        func fix(_ ids: [String]) -> [String] {
            var seen = Set<String>()
            return ids.map(canonical).filter { seen.insert($0).inserted }
        }
        s.favorites = fix(s.favorites)
        s.groups = s.groups.map { var g = $0; g.songIds = fix(g.songIds); return g }
        s.playlists = s.playlists.map { p in
            var p = p
            p.songIds = fix(p.songIds)
            p.groups = p.groups.map { var g = $0; g.songIds = fix(g.songIds); return g }
            return p
        }
        if s != state { change { $0 = s } }
    }

    // MARK: Library data changes

    /// Every change to the synced data goes through here: saved at once, synced a little later.
    func change(_ f: (inout LibraryState) -> Void) {
        var s = state
        f(&s)
        guard s != state else { return }
        let playsChanged = s.plays.count != state.plays.count
        // Only plays / History changed (every song does that): no hurry to sync.
        var a = s, b = state
        a.plays = []; a.history = []; b.plays = []; b.history = []
        let onlyListening = a == b
        state = s
        if playsChanged { recountPlays() }
        Files.save(state, "library.json")
        SyncEngine.shared.syncSoon(self, after: onlyListening ? 15 * 60 : 30)
    }

    /// Replaces the data with what server sync merged (no new sync for that).
    /// Returns whether it was saved.
    func replaceFromSync(_ s: LibraryState) -> Bool {
        state = s
        recountPlays()
        return Files.save(state, "library.json")
    }

    private func recountPlays() {
        var counts: [String: Int] = [:]
        var last: [String: Int64] = [:]
        for p in state.plays {
            let id = canonical(p.song)
            counts[id, default: 0] += 1
            last[id] = max(last[id] ?? 0, p.start)
        }
        playCounts = counts
        lastPlayed = last
    }

    func playCount(_ song: Song) -> Int { playCounts[song.id] ?? 0 }

    // Favorites

    func isFavorite(_ song: Song) -> Bool { favoriteIds.contains(song.id) }
    func isFavorite(album: Album) -> Bool { state.favoriteAlbums.contains(album.id) }
    func isFavorite(artist: Artist) -> Bool { state.favoriteArtists.contains(nameKey(artist.name)) }

    func toggleFavorite(_ song: Song) { setFavorite([song], !isFavorite(song)) }

    func setFavorite(_ list: [Song], _ on: Bool) {
        let changed = list.filter { isFavorite($0) != on }
        guard !changed.isEmpty else { return }
        let ids = Set(changed.map(\.id))
        change { s in
            s.favorites = on ? changed.map(\.id) + s.favorites.filter { !ids.contains($0) } : s.favorites.filter { !ids.contains($0) }
        }
        if !on { HandRemovals.note(HandRemovals.favorites, ids) }
        for song in changed { LastFmClient.shared.loveIfWanted(song, on) }
        Haptics.tap()
        let what = changed.count == 1 ? "" : songCount(changed.count) + " "
        showSnack(on ? "Added \(what)to Favorite Songs" : "Removed \(what)from Favorite Songs")
    }

    func toggleFavorite(album: Album) {
        let on = !isFavorite(album: album)
        change { s in if on { s.favoriteAlbums.insert(album.id) } else { s.favoriteAlbums.remove(album.id) } }
        Haptics.tap()
    }

    func toggleFavorite(artist: Artist) {
        let key = nameKey(artist.name)
        let on = !isFavorite(artist: artist)
        change { s in if on { s.favoriteArtists.insert(key) } else { s.favoriteArtists.remove(key) } }
        Haptics.tap()
    }

    var favoriteSongs: [Song] { songs(state.favorites) }

    /// Favorite Songs, shown as a playlist: reorder it like one.
    func moveFavorites(from: IndexSet, to: Int) {
        // Linked songs move as one block (the drag handle is on the group's first song).
        let shown = LinkedMove.move(favoriteSongs.map(\.id), from: from, to: to) { [self] in group(of: $0)?.id }
        // Songs not in the library right now keep their place at the end.
        let rest = state.favorites.filter { id in !shown.contains(id) && !shown.contains(canonical(id)) }
        change { s in s.favorites = shown + rest }
    }

    // Links

    /// Links that apply when shuffling: a playlist's own first (they win), then library-wide ones.
    func shuffleGroups(playlistId: String?) -> [LinkGroup] {
        (playlistId.flatMap { id in state.playlists.first { $0.id == id }?.groups } ?? []) + state.groups
    }

    func groups(for playlistId: String?) -> [LinkGroup] {
        guard let id = playlistId else { return state.groups }
        return state.playlists.first { $0.id == id }?.groups ?? []
    }

    private func setGroups(_ groups: [LinkGroup], for playlistId: String?) {
        change { s in
            if let id = playlistId, let i = s.playlists.firstIndex(where: { $0.id == id }) {
                s.playlists[i].groups = groups
            } else if playlistId == nil {
                s.groups = groups
            }
        }
    }

    /// Links songs in the given order; a song is in one group at most (per playlist).
    func link(_ ids: [String], playlistId: String? = nil) {
        var seen = Set<String>()
        let unique = ids.filter { seen.insert($0).inserted }
        guard unique.count >= 2 else { return }
        let cleaned = groups(for: playlistId)
            .map { g -> LinkGroup in var g = g; g.songIds = g.songIds.filter { !seen.contains($0) }; return g }
            .filter { $0.songIds.count >= 2 }
        setGroups(cleaned + [LinkGroup(id: UUID().uuidString.lowercased(), songIds: unique)], for: playlistId)
        Haptics.success()
        DebugLog.info("library", "Linked \(unique.count) songs" + (playlistId == nil ? " (everywhere)" : " in playlist \"\(playlist(playlistId!)?.name ?? "?")\""))
        showSnack("Linked \(unique.count) songs" + (playlistId == nil ? "" : " in this playlist"))
    }

    func unlink(groupId: String, playlistId: String? = nil) {
        DebugLog.info("library", "Unlinked a group" + (playlistId == nil ? "" : " (in a playlist)"))
        setGroups(groups(for: playlistId).filter { $0.id != groupId }, for: playlistId)
        showSnack("Songs unlinked")
    }

    func setGroupColor(groupId: String, color: Int?, playlistId: String? = nil) {
        setGroups(groups(for: playlistId).map { g in var g = g; if g.id == groupId { g.color = color }; return g }, for: playlistId)
    }

    /// Names a linked group by hand; nil or blank goes back to the automatic name (from its songs).
    func renameGroup(groupId: String, name: String?, playlistId: String? = nil) {
        let clean = name?.trimmingCharacters(in: .whitespacesAndNewlines)
        let named = (clean?.isEmpty ?? true) ? nil : clean
        DebugLog.info("library", "Renamed a linked group to \(named.map { "\"\($0)\"" } ?? "its automatic name")")
        setGroups(groups(for: playlistId).map { g in var g = g; if g.id == groupId { g.name = named }; return g }, for: playlistId)
    }

    func moveInGroup(groupId: String, from: IndexSet, to: Int, playlistId: String? = nil) {
        setGroups(groups(for: playlistId).map { g in
            var g = g
            if g.id == groupId { g.songIds.move(fromOffsets: from, toOffset: to) }
            return g
        }, for: playlistId)
    }

    /// The group a song is in (a playlist's own links win).
    func group(of songId: String, playlistId: String? = nil) -> LinkGroup? {
        if let pid = playlistId, let g = playlistGroupOf[pid]?[songId] { return g }
        return libraryGroupOf[songId]
    }

    /// A song with the rest of its linked group, in order.
    func withGroup(_ song: Song, playlistId: String? = nil) -> [Song] {
        guard let g = group(of: song.id, playlistId: playlistId) else { return [song] }
        return songs(g.songIds)
    }

    /// Several songs to queue, each with its whole linked group, where it was (as :core's
    /// `LinkedStart.withGroups`); a song brought in by an earlier one isn't added twice.
    func withGroups(_ list: [String], playlistId: String? = nil) -> [Song] {
        var seen = Set<String>()
        var out: [String] = []
        for id in list {
            let ids = group(of: id, playlistId: playlistId)?.songIds ?? [id]
            for i in ids where seen.insert(i).inserted { out.append(i) }
        }
        return songs(out)
    }

    /// Shuffles keeping linked songs together; smart also spreads artists out (shared Kotlin code).
    func linkedShuffle(_ list: [Song], smart: Bool? = nil, playlistId: String? = nil) -> [Song] {
        let useSmart = smart ?? smartShuffle
        if smart != nil { smartShuffle = useSmart }
        let ids = list.map(\.id)
        // When each last played, so Smart Shuffle can lean towards what you haven't heard in a while.
        let last = list.map { KotlinLong(value: lastPlayed[canonical($0.id)] ?? lastPlayed[$0.id] ?? 0) }
        let order = LinkedShuffleCoreKt.linkedShuffleIds(
            ids: ids, artists: list.map(\.libraryArtist),
            groups: shuffleGroups(playlistId: playlistId).map(\.songIds), smart: useSmart,
            lastPlayedSec: last
        )
        let byId = Dictionary(list.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        return order.compactMap { byId[$0] }
    }

    // Playlists

    var sortedPlaylists: [Playlist] { state.playlists.filter(\.favorite) + state.playlists.filter { !$0.favorite } }

    func playlist(_ id: String) -> Playlist? { state.playlists.first { $0.id == id } }

    @discardableResult
    func createPlaylist(name: String, songIds: [String] = []) -> String {
        var seen = Set<String>()
        let p = Playlist(id: UUID().uuidString.lowercased(), name: name.trimmingCharacters(in: .whitespaces).isEmpty ? "New Playlist" : name,
                         songIds: songIds.filter { seen.insert($0).inserted })
        change { $0.playlists.append(p) }
        DebugLog.info("library", "Created playlist \"\(p.name)\" with \(p.songIds.count) songs")
        showSnack("Created \(p.name)")
        return p.id
    }

    func deletePlaylist(_ id: String) {
        let name = playlist(id)?.name ?? "playlist"
        change { $0.playlists.removeAll { $0.id == id } }
        DebugLog.info("library", "Deleted playlist \"\(name)\"")
        showSnack("Deleted \"\(name)\"")
    }

    func addToPlaylist(_ id: String, _ ids: [String]) {
        guard let name = playlist(id)?.name else { return }
        change { s in
            guard let i = s.playlists.firstIndex(where: { $0.id == id }) else { return }
            var seen = Set(s.playlists[i].songIds)
            s.playlists[i].songIds += ids.filter { seen.insert($0).inserted }
        }
        Haptics.success()
        showSnack(ids.count == 1 ? "Added to \(name)" : "Added \(ids.count) songs to \(name)")
    }

    func removeFromPlaylist(_ id: String, _ ids: Set<String>) {
        DebugLog.info("library", "Removed \(ids.count) songs from playlist \"\(playlist(id)?.name ?? "?")\"")
        HandRemovals.note(id, ids)
        change { s in
            guard let i = s.playlists.firstIndex(where: { $0.id == id }) else { return }
            s.playlists[i].songIds.removeAll { ids.contains($0) }
        }
    }

    /// Puts [newId] where [oldId] was in a playlist (a song that can't be found, swapped for the library's copy).
    func replaceInPlaylist(_ id: String, _ oldId: String, with newId: String) {
        DebugLog.info("library", "Replaced a missing song in playlist \"\(playlist(id)?.name ?? "?")\"")
        change { s in
            guard let i = s.playlists.firstIndex(where: { $0.id == id }) else { return }
            var seen = Set<String>()
            s.playlists[i].songIds = s.playlists[i].songIds.map { $0 == oldId ? newId : $0 }.filter { seen.insert($0).inserted }
            for g in s.playlists[i].groups.indices {
                var linked = Set<String>()
                s.playlists[i].groups[g].songIds = s.playlists[i].groups[g].songIds.map { $0 == oldId ? newId : $0 }.filter { linked.insert($0).inserted }
            }
        }
        showSnack("Replaced")
    }

    /// Linked songs move as one block (the drag handle is on the group's first song).
    func movePlaylistSongs(_ id: String, from: IndexSet, to: Int) {
        guard let p = playlist(id) else { return }
        let moved = LinkedMove.move(p.songIds, from: from, to: to) { [self] in group(of: $0, playlistId: id)?.id }
        change { s in
            guard let i = s.playlists.firstIndex(where: { $0.id == id }) else { return }
            s.playlists[i].songIds = moved
        }
    }

    func editPlaylist(_ id: String, name: String, description: String, art: Data?, removeArt: Bool) {
        change { s in
            guard let i = s.playlists.firstIndex(where: { $0.id == id }) else { return }
            let trimmed = name.trimmingCharacters(in: .whitespaces)
            if !trimmed.isEmpty { s.playlists[i].name = trimmed }
            s.playlists[i].description = description.trimmingCharacters(in: .whitespaces)
            if let art { s.playlists[i].art = art } else if removeArt { s.playlists[i].art = nil }
        }
    }

    func toggleFavorite(playlist id: String) {
        change { s in
            guard let i = s.playlists.firstIndex(where: { $0.id == id }) else { return }
            s.playlists[i].favorite.toggle()
        }
        Haptics.tap()
    }

    // Plays and History

    /// A counted play (from the player).
    func recordPlay(_ song: Song, startedAt: Date, length: Double) {
        change { $0.plays.append(PlayRecord(song: song.id, start: Int64(startedAt.timeIntervalSince1970), length: Int64(length))) }
    }

    func addHistory(_ song: Song) {
        change { s in
            s.history.append(HistoryEntry(song: song.id, at: Int64(Date().timeIntervalSince1970 * 1000)))
            if s.history.count > 500 { s.history.removeFirst(s.history.count - 500) }
        }
    }

    func clearHistory() {
        change { s in
            s.history = []
            s.historyClearedAt = Int64(Date().timeIntervalSince1970 * 1000)
        }
    }

    // Smart lists

    var recentlyAdded: [Song] { Array(songs.sorted { $0.created > $1.created }.prefix(100)) }
    var mostPlayed: [Song] { songs.filter { (playCounts[$0.id] ?? 0) > 0 }.sorted { (playCounts[$0.id] ?? 0) > (playCounts[$1.id] ?? 0) } }
    var recentlyPlayed: [Song] { songs.filter { lastPlayed[$0.id] != nil }.sorted { (lastPlayed[$0.id] ?? 0) > (lastPlayed[$1.id] ?? 0) } }
    var neverPlayed: [Song] { sortSongs(songs.filter { playCounts[$0.id] == nil }, .artist) }

    func sortSongs(_ list: [Song], _ sort: SongSort) -> [Song] {
        switch sort {
        case .title: return list.sorted { nameKey($0.title) < nameKey($1.title) }
        case .recent: return list.sorted { $0.created > $1.created }
        case .artist:
            // The album's year, not the song's: one without a year would leave its album.
            var years: [String: Int] = [:]
            for s in list { years[s.albumId] = max(years[s.albumId] ?? 0, s.year) }
            return list.map { (key: (nameKey($0.libraryArtist), years[$0.albumId] ?? 0, nameKey($0.album), $0.disc, $0.track), song: $0) }
                .sorted { $0.key < $1.key }
                .map(\.song)
        }
    }

    func sortAlbums(_ list: [Album], _ sort: AlbumSort) -> [Album] {
        switch sort {
        case .artist: return list
        case .newest: return list.sorted { $0.year > $1.year }
        case .oldest: return list.sorted { $0.year < $1.year }
        case .recent: return list.sorted { $0.created > $1.created }
        }
    }

    /// The streaming quality for the current network.
    var currentQuality: StreamQuality { NetworkState.shared.isExpensive ? mobileQuality : wifiQuality }

    /// The cover from the server (for an iPhone song, its server copy's), if there is one.
    func coverURL(_ song: Song, size: Int = 600) -> URL? {
        guard let c = server else { return nil }
        var art = song.coverArt
        if art == nil, let serverId = serverCopyOfDevice[song.id] { art = serverById[serverId]?.coverArt }
        guard let art else { return nil }
        return Subsonic.coverURL(c, coverArt: art, size: size)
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
    func probeDeviceCopies() async {
        let candidates = deviceSongs.filter { d in
            guard deviceAudio[d.id] == nil, let sid = serverCopyOfDevice[d.id], let s = serverById[sid] else { return false }
            return Self.isLossless(s)
        }
        for song in candidates { await probe(song) }
    }

    /// (An .m4a file can be Apple Lossless too.)
    private static func isLossless(_ s: Song) -> Bool {
        AudioFormat.shared.isLossless(suffix: s.suffix, bitDepth: Int32(s.bitDepth), bitRate: Int32(s.bitRate))
    }

    /// For an iPhone song: its server copy when that's lossless, the iPhone's file is compressed,
    /// "Play the better copy" is on and the streaming quality right now is Original.
    func betterServerCopy(_ song: Song) -> Song? {
        guard preferBetterCopy, song.isDevice, currentQuality == .original,
              let details = deviceAudio[song.id], !details.lossless,
              let server = serverSong(song), AudioFormat.shared.isLossless(suffix: server.suffix, bitDepth: Int32(server.bitDepth), bitRate: Int32(server.bitRate)) else { return nil }
        return server
    }

    /// The server copy of a song (itself, for a server song), for streaming, radio and sync.
    func serverSong(_ song: Song) -> Song? {
        song.isDevice ? serverCopyOfDevice[song.id].flatMap { serverById[$0] } : song
    }
}
