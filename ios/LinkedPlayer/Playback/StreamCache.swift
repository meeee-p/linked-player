import Foundation

/// Server songs on the iPhone. Every server song plays from a file here: a whole one, or one that's
/// still coming in ([SongDownload], which plays as it loads through [SongLoader]). So a song that has
/// played also plays offline, and the next songs are here before their turn.
/// Oldest-played files go first when the cache is full (size in Settings).
@MainActor
enum StreamCache {
    static let dir: URL = {
        let d = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("stream", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        // Songs that were coming in when the app was last closed.
        for f in (try? FileManager.default.contentsOfDirectory(at: d, includingPropertiesForKeys: nil)) ?? [] where f.pathExtension == "part" {
            try? FileManager.default.removeItem(at: f)
        }
        return d
    }()

    static var limitMB: Int {
        get { UserDefaults.standard.object(forKey: "cacheMB") as? Int ?? 1024 }
        set { UserDefaults.standard.set(newValue, forKey: "cacheMB"); trim() }
    }

    private static func file(_ song: Song, _ q: StreamQuality) -> URL {
        let ext = q == .original ? (song.suffix.isEmpty ? "audio" : song.suffix.lowercased()) : "mp3"
        let safe = song.id.replacingOccurrences(of: "/", with: "_")
        return dir.appendingPathComponent("\(safe)@\(q.rawValue).\(ext)")
    }

    /// The saved file for a song at this quality (or better: an original serves every quality).
    static func cached(_ song: Song, _ q: StreamQuality) -> URL? {
        for quality in [q, .original] {
            let f = file(song, quality)
            if FileManager.default.fileExists(atPath: f.path) {
                try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: f.path)
                return f
            }
        }
        return nil
    }

    // MARK: Songs coming in

    /// A server song at a quality, coming in.
    final class Incoming {
        let song: Song
        let quality: StreamQuality
        let loader: SongLoader
        /// How much is here (0 to 1), and whether that's all of it.
        fileprivate(set) var part = 0.0
        fileprivate(set) var done = false
        /// Converted as it goes: until it's all here, the player can't jump past what is.
        fileprivate(set) var converting = false
        /// Why it can't be had (nil: it can, even if it takes a while).
        fileprivate(set) var failure: String?
        fileprivate let started = Date()

        fileprivate init(_ song: Song, _ quality: StreamQuality, _ loader: SongLoader) {
            self.song = song
            self.quality = quality
            self.loader = loader
        }
    }

    /// What's coming in, in the order it's needed. ONE AT A TIME: on a slow connection several at once
    /// would hold up the playing song.
    private static var incoming: [Incoming] = []
    /// Told when a song's [Incoming.done] or [Incoming.failure] changes.
    static var onEnd: (Incoming) -> Void = { _ in }

    /// A song that isn't saved yet, to play while it comes in. It starts loading with [load].
    static func stream(_ song: Song, _ q: StreamQuality) -> Incoming? {
        if let there = incoming.first(where: { $0.song.id == song.id && $0.quality == q && $0.failure == nil }) { return there }
        guard let c = AppModel.shared.server.config, let url = Subsonic.streamURL(c, songId: song.id, quality: q) else { return nil }
        let target = file(song, q)
        let download = SongDownload(url: url, target: target)
        // A converted song's size isn't known at first: its length at a steady bit rate, and a bit.
        let guess = q == .original ? 0 : Int((song.duration + 2) * Double(q.kbps) * 125)
        let i = Incoming(song, q, SongLoader(download, suffix: target.pathExtension, guess: guess))
        let title = song.title
        download.log = { DebugLog.warn("stream", "\"\(title)\" (\(q.rawValue)) \($0)") }
        var told = -1
        SongDownload.queue.async {
            download.onChange.append { [weak i] in
                // To the screen in steps of a hundredth, not at every bit that comes in.
                let size = download.total ?? guess
                let part = download.done ? 1 : size > 0 ? min(0.99, Double(download.have.count) / Double(size)) : 0
                let ended = download.done || download.failure != nil
                guard ended || Int(part * 100) != told else { return }
                told = Int(part * 100)
                let (done, failure, converting) = (download.done, download.failure, download.partial == false)
                DispatchQueue.main.async { MainActor.assumeIsolated {
                    guard let i, !i.done, i.failure == nil else { return }
                    (i.part, i.done, i.failure, i.converting) = (part, done, failure, converting)
                    if ended { self.ended(i) }
                } }
            }
        }
        incoming.append(i)
        return i
    }

    /// The songs needed now, the playing one first: they come in in this order, and what isn't in the
    /// list any more stops.
    static func load(_ order: [Incoming]) {
        let gone = incoming.filter { i in !order.contains { $0 === i } }
        var seen = Set<ObjectIdentifier>() // with Repeat One the same song is the next one too
        incoming = order.filter { !$0.done && $0.failure == nil && seen.insert(ObjectIdentifier($0)).inserted }
        let (first, wait) = (incoming.first?.loader.download, (incoming.dropFirst() + gone).map(\.loader.download))
        SongDownload.queue.async {
            wait.forEach { $0.pause() }
            first?.start()
        }
    }

    /// The network changed or came back: no waiting for a connection that may be gone.
    static func hurry() {
        guard let first = incoming.first?.loader.download else { return }
        SongDownload.queue.async { first.hurry() }
    }

    private static func ended(_ i: Incoming) {
        if let why = i.failure {
            DebugLog.warn("cache", "Couldn't get \"\(i.song.title)\" (\(i.quality.rawValue)): \(why)")
        } else {
            DebugLog.info("cache", "Saved \"\(i.song.title)\" (\(i.quality.rawValue)) in \(Int(Date().timeIntervalSince(i.started))) s")
            trim()
        }
        load(incoming)
        onEnd(i)
    }

    // MARK: The files

    private static func files() -> [(url: URL, size: Int, date: Date)] {
        let keys: [URLResourceKey] = [.fileSizeKey, .contentModificationDateKey]
        let urls = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: keys)) ?? []
        return urls.compactMap { u in
            guard u.pathExtension != "part", let v = try? u.resourceValues(forKeys: Set(keys)) else { return nil }
            return (u, v.fileSize ?? 0, v.contentModificationDate ?? .distantPast)
        }
    }

    /// Songs saved whole that can play at quality [q] (an original serves every quality), for offline mode.
    static func savedIds(for q: StreamQuality) -> Set<String> {
        var ids = Set<String>()
        for f in files() {
            let name = f.url.deletingPathExtension().lastPathComponent
            guard let at = name.lastIndex(of: "@") else { continue }
            let quality = String(name[name.index(after: at)...])
            if quality == q.rawValue || quality == StreamQuality.original.rawValue { ids.insert(String(name[..<at])) }
        }
        return ids
    }

    static var usedMB: Int { files().reduce(0) { $0 + $1.size } >> 20 }
    static var count: Int { files().count }

    /// Removes the least recently played files until the cache fits. With no limit (0), until the
    /// iPhone has at least 2 GB free.
    static func trim() {
        var all = files().sorted { $0.date < $1.date }
        var total = all.reduce(0) { $0 + $1.size }
        var limit = limitMB << 20
        if limitMB == 0 {
            let values = try? dir.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
            let free = Int(values?.volumeAvailableCapacityForImportantUsage ?? Int64(1) << 40)
            limit = max(256 << 20, total + free - (2 << 30))
        }
        while total > limit, let oldest = all.first {
            try? FileManager.default.removeItem(at: oldest.url)
            total -= oldest.size
            all.removeFirst()
        }
    }

    static func clear() {
        for f in files() { try? FileManager.default.removeItem(at: f.url) }
    }
}
