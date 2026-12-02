import Foundation

/// Server songs kept on the iPhone. The next songs in Up Next are downloaded in the background,
/// then play from the file: no data used, no waiting, and they play again offline. A song started
/// cold streams as usual. Oldest-played files go first when the cache is full (size in Settings).
@MainActor
enum StreamCache {
    static let dir: URL = {
        let d = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("stream", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }()

    static var limitMB: Int {
        get { UserDefaults.standard.object(forKey: "cacheMB") as? Int ?? 1024 }
        set { UserDefaults.standard.set(newValue, forKey: "cacheMB"); trim() }
    }

    private static var downloading = Set<String>()

    /// Long timeouts: a converted song arrives as fast as the server makes it, and on mobile data
    /// a long song can take minutes.
    nonisolated private static let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 120
        config.timeoutIntervalForResource = 3600
        config.waitsForConnectivity = true
        return URLSession(configuration: config)
    }()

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

    /// Downloads these songs (server songs not saved yet), one after another, in the background.
    static func preload(_ songs: [Song], quality: StreamQuality, saved: (@MainActor (Song) -> Void)? = nil, failed: (@MainActor (Song, String) -> Void)? = nil) {
        guard let c = AppModel.shared.server else { return }
        for song in songs where !song.isDevice && cached(song, quality) == nil {
            let key = song.id + "@" + quality.rawValue
            guard !downloading.contains(key), let url = Subsonic.streamURL(c, songId: song.id, quality: quality, forSaving: true) else { continue }
            downloading.insert(key)
            let target = file(song, quality)
            let started = Date()
            Task.detached(priority: .utility) {
                var problem: String? = nil
                var bytes: Int64 = 0
                do {
                    let (tmp, response) = try await session.download(from: url)
                    let status = (response as? HTTPURLResponse)?.statusCode ?? 0
                    if (200...299).contains(status) {
                        bytes = (try? FileManager.default.attributesOfItem(atPath: tmp.path)[.size] as? Int64) ?? 0
                        try? FileManager.default.removeItem(at: target)
                        if bytes < 1024 { problem = "the server sent an empty file" }
                        else if (try? FileManager.default.moveItem(at: tmp, to: target)) == nil { problem = "couldn't store it" }
                    } else {
                        problem = "the server answered \(status)"
                    }
                } catch {
                    problem = error.localizedDescription
                }
                let seconds = Int(Date().timeIntervalSince(started))
                let failure = problem
                let size = bytes
                await MainActor.run {
                    downloading.remove(key)
                    trim()
                    if let failure {
                        DebugLog.warn("cache", "Couldn't save \"\(song.title)\" (\(quality.rawValue)) after \(seconds) s: \(failure)")
                        failed?(song, failure)
                    } else {
                        DebugLog.info("cache", "Saved \"\(song.title)\" (\(quality.rawValue), \(size >> 20) MB) in \(seconds) s")
                        saved?(song)
                    }
                }
            }
        }
    }

    private static func files() -> [(url: URL, size: Int, date: Date)] {
        let keys: [URLResourceKey] = [.fileSizeKey, .contentModificationDateKey]
        let urls = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: keys)) ?? []
        return urls.compactMap { u in
            guard let v = try? u.resourceValues(forKeys: Set(keys)) else { return nil }
            return (u, v.fileSize ?? 0, v.contentModificationDate ?? .distantPast)
        }
    }

    static var usedMB: Int { files().reduce(0) { $0 + $1.size } >> 20 }
    static var count: Int { files().count }

    /// Removes the least recently played files until the cache fits.
    static func trim() {
        var all = files().sorted { $0.date < $1.date }
        var total = all.reduce(0) { $0 + $1.size }
        let limit = limitMB << 20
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
