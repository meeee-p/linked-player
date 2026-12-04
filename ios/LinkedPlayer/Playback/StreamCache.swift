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

    /// A song waiting to be saved.
    private struct Job {
        let song: Song
        let quality: StreamQuality
        var saved: [@MainActor (Song) -> Void]
        var failed: [@MainActor (Song, String) -> Void]
        var key: String { song.id + "@" + quality.rawValue }
    }
    private static var jobs: [Job] = []
    private static var busy = false

    /// Saves these songs (server songs not saved yet) in the background, ONE AT A TIME: on a slow
    /// connection several at once (plus the song streaming) made everything wait. [first]: the
    /// playing song, which goes ahead of the queue.
    static func preload(_ songs: [Song], quality: StreamQuality, first: Bool = false,
                        saved: (@MainActor (Song) -> Void)? = nil, failed: (@MainActor (Song, String) -> Void)? = nil) {
        guard AppModel.shared.server != nil else { return }
        for song in songs where !song.isDevice && cached(song, quality) == nil {
            let key = song.id + "@" + quality.rawValue
            if downloading.contains(key) { continue } // being saved now
            if let i = jobs.firstIndex(where: { $0.key == key }) {
                if let saved { jobs[i].saved.append(saved) }
                if let failed { jobs[i].failed.append(failed) }
                if first { jobs.insert(jobs.remove(at: i), at: 0) }
                continue
            }
            let job = Job(song: song, quality: quality, saved: saved.map { [$0] } ?? [], failed: failed.map { [$0] } ?? [])
            if first { jobs.insert(job, at: 0) } else { jobs.append(job) }
        }
        runNext()
    }

    private static func runNext() {
        guard !busy, !jobs.isEmpty, let c = AppModel.shared.server else { return }
        let job = jobs.removeFirst()
        if cached(job.song, job.quality) != nil { job.saved.forEach { $0(job.song) }; runNext(); return }
        guard let url = Subsonic.streamURL(c, songId: job.song.id, quality: job.quality, forSaving: true) else { runNext(); return }
        busy = true
        downloading.insert(job.key)
        let target = file(job.song, job.quality)
        let started = Date()
        let song = job.song, quality = job.quality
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
                downloading.remove(job.key)
                busy = false
                trim()
                if let failure {
                    DebugLog.warn("cache", "Couldn't save \"\(song.title)\" (\(quality.rawValue)) after \(seconds) s: \(failure)")
                    job.failed.forEach { $0(song, failure) }
                } else {
                    DebugLog.info("cache", "Saved \"\(song.title)\" (\(quality.rawValue), \(size >> 20) MB) in \(seconds) s")
                    job.saved.forEach { $0(song) }
                }
                runNext()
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
