import AVFoundation
import XCTest
@testable import LinkedPlayer

/// Temporary: where Apple's player really ends each kind of song, all at once.
@MainActor
final class ProbeTests: XCTestCase {
    private struct Case { let name, file: String; let length: Double; var kbps = 0; var query = ""; var saved = false }
    private final class Run {
        let c: Case, av = AVQueuePlayer(), first: AVPlayerItem, second: AVPlayerItem, keep: Any?
        var began: Date?, last = 0.0, over: Date?, told: String = "-"
        init(_ c: Case, _ a: AVURLAsset, _ next: URL, _ keep: Any?) {
            self.c = c; self.keep = keep
            first = AVPlayerItem(asset: a); second = AVPlayerItem(url: next)
            av.insert(first, after: nil); av.insert(second, after: first)
        }
    }

    func testWhereSongsEnd() async throws {
        let base = "http://127.0.0.1:8100/"
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("probe-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try? AVAudioSession.sharedInstance().setCategory(.playback)
        try? AVAudioSession.sharedInstance().setActive(true)
        func get(_ f: String) async throws -> URL {
            let to = dir.appendingPathComponent("saved-" + f)
            if !FileManager.default.fileExists(atPath: to.path) { try await URLSession.shared.data(from: URL(string: base + f)!).0.write(to: to) }
            return to
        }
        let next = try await get("next.wav")
        let s = 65.9, l = 150.9
        var cases = [
            Case(name: "converted 320, first time", file: "cbr320-65.9.mp3", length: s, kbps: 320, query: "?chunk=1"),
            Case(name: "converted 320, slow", file: "cbr320-65.9.mp3", length: s, kbps: 320, query: "?chunk=1&rate=60000"),
            Case(name: "converted 320, long", file: "cbr320-150.9.mp3", length: l, kbps: 320, query: "?chunk=1&rate=200000"),
            Case(name: "converted 128, first time", file: "cbr128.mp3", length: s, kbps: 128, query: "?chunk=1"),
            Case(name: "converted 320 with cover", file: "convart.mp3", length: s, kbps: 320, query: "?chunk=1"),
            Case(name: "converted 320, long, slow original", file: "src150.9.flac", length: l, query: "?rate=300000"),
        ]
        for f in ["cbr320-65.9.mp3", "cbr320-150.9.mp3", "cbr128.mp3", "convart.mp3", "src65.9.flac", "src150.9.flac", "art.flac", "hires.flac", "vbrxing.mp3", "vbrnoxing.mp3", "aac.m4a", "alac.m4a"] {
            let length = f.contains("150.9") ? l : s
            cases.append(Case(name: "size known", file: f, length: length))
            cases.append(Case(name: "saved", file: f, length: length, saved: true))
        }
        var runs: [Run] = []
        for c in cases {
            if c.saved { runs.append(Run(c, AVURLAsset(url: try await get(c.file)), next, nil)); continue }
            let ext = (c.file as NSString).pathExtension
            let d = SongDownload(url: URL(string: base + c.file + c.query)!, target: dir.appendingPathComponent(UUID().uuidString + "." + ext))
            let loader = SongLoader(d, suffix: ext, guess: Int((c.length.rounded(.down) + 2) * Double(c.kbps) * 125))
            SongDownload.queue.async { d.start() }
            runs.append(Run(c, loader.asset(), next, loader))
        }
        runs.forEach { $0.av.volume = 0.05; $0.av.play() }
        let start = Date()
        while Date().timeIntervalSince(start) < 185, runs.contains(where: { $0.over == nil }) {
            for r in runs where r.over == nil {
                if r.av.currentItem === r.first {
                    let t = r.av.currentTime().seconds
                    if t.isFinite, t > 0 { if r.began == nil { r.began = Date().addingTimeInterval(-t) }; r.last = t }
                    r.told = String(format: "%.2f", r.first.duration.seconds)
                } else { r.over = Date() }
            }
            try? await Task.sleep(nanoseconds: 20_000_000)
        }
        for r in runs {
            let wall = r.over.flatMap { o in r.began.map { o.timeIntervalSince($0) } } ?? -1
            print(String(format: "Heard-probe %@ | %@ | real %.1f | last place %.2f | took %.2f | player's length %@ | missing %.2f%@%@", r.c.name, r.c.file, r.c.length,
                         r.last, wall, r.told, r.c.length - r.last, r.over == nil ? " NEVER MOVED ON" : "", r.first.error.map { " \($0.localizedDescription)" } ?? ""))
        }
    }

    /// The app's own player: where each song ends, first streamed and then saved.
    func testWhereTheAppEndsSongs() async {
        for (quality, files) in [(StreamQuality.original, ["s.flac", "s-hires.flac", "s-art.flac", "s-aac.m4a", "s-alac.m4a", "s-vbr.mp3"]), (.high, ["s.flac", "short", "s-art.flac"])] {
            StreamCache.clear()
            let model = AppModel.shared, player = Player.shared
            model.server.config = ServerConfig(url: "http://127.0.0.1:8100", user: "test", salt: "salt", token: "token")
            model.settings.wifiQuality = quality
            model.settings.mobileQuality = quality
            DebugLog.clear()
            let run = Int.random(in: 1000...9999)
            let once = files.enumerated().map { Song(id: "\(run)\($0)-\($1)", title: $1, artist: "Test", album: "Test", albumId: "t", duration: 30, suffix: ($1 as NSString).pathExtension) }
            let songs = once + once
            player.play(songs)
            var (index, last, since) = (0, 0.0, Date())
            func over() {
                print(String(format: "Heard-app %@ | %@ | %@ | real 30.9 | last place %.2f | took %.2f", quality.rawValue, songs[index].title, index < once.count ? "streamed" : "saved", last, Date().timeIntervalSince(since)))
            }
            let start = Date()
            while player.isPlaying, Date().timeIntervalSince(start) < Double(songs.count) * 33 + 20 {
                let now = player.clock
                if now.index != index { over(); (index, since) = (now.index, Date().addingTimeInterval(-now.seconds)) }
                last = now.seconds
                try? await Task.sleep(nanoseconds: 30_000_000)
            }
            over()
            print(DebugLog.text().split(separator: "\n").map { "Heard-log \($0)" }.joined(separator: "\n"))
            player.pause()
        }
    }
}
