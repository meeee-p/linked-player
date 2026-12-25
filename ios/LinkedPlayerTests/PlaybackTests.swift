import XCTest
@testable import LinkedPlayer

/// Plays songs with the real app, in the simulator, from ios/playback-tests/server.py: a made-up music
/// server that answers like Navidrome and breaks the way connections do. A song's id says what goes wrong.
/// That the app starts at all is tested along the way.
@MainActor
final class PlaybackTests: XCTestCase {
    private var player: Player { .shared }
    private var model: AppModel { .shared }
    /// The server remembers what went wrong with a song, per id: every run has its own.
    private var run = ""

    override func setUp() async throws {
        run = String(UUID().uuidString.prefix(8))
        SongDownload.quiet = 3
        StreamCache.clear()
        model.server = ServerConfig(url: "http://127.0.0.1:8099", user: "test", salt: "salt", token: "token")
        model.wifiQuality = .high
        model.mobileQuality = .high
        DebugLog.clear()
    }

    private func song(_ n: Int, _ faults: String, seconds: Int = 12) -> Song {
        Song(id: "dur=\(seconds);\(faults);n=\(n)-\(run)", title: "\(n) \(faults)", artist: "Test", album: "Test", albumId: "t",
             duration: Double(seconds), suffix: "flac")
    }

    /// Plays [songs] and gives how many seconds were heard of each, until the queue ends.
    private func listen(_ songs: [Song], within limit: Double, _ during: (Double) -> Void = { _ in }) async -> [Double] {
        var heard = Array(repeating: 0.0, count: songs.count)
        var last = (index: -1, position: 0.0, at: 0.0) // when it last moved
        var (longest, looks) = (0.0, [String]())
        let start = Date()
        player.play(songs)
        while Date().timeIntervalSince(start) < limit, player.isPlaying {
            try? await Task.sleep(nanoseconds: 100_000_000)
            let now = (index: player.index, position: player.position, at: Date().timeIntervalSince(start))
            during(now.at)
            looks.append("\(String(format: "%.1f", now.at)): \(player.inside)")
            guard now.index != last.index || now.position != last.position else { continue }
            if now.at - last.at > 1, last.index >= 0 { // the position should move twice a second
                print("Stood still at \(last.position) of song \(last.index + 1), then \(now.position) of song \(now.index + 1). The player: \(looks.joined(separator: " | "))")
            }
            looks = []
            // Moving on further than the time that passed is a jump, not music. (The player says where it is
            // twice a second; on a busy Mac that can come seconds late, and then it's further on at once.)
            let moved = now.position - (now.index == last.index ? last.position : 0)
            if moved > 0, moved < now.at - last.at + 1 { heard[now.index] += moved }
            longest = max(longest, now.at - last.at)
            last = now
        }
        print("Heard \(zip(songs, heard).map { "\($0.title): \(String(format: "%.1f", $1)) s" }) in \(Int(Date().timeIntervalSince(start))) s, standing still for at most \(String(format: "%.1f", longest)) s")
        print(DebugLog.text())
        XCTAssertFalse(player.isPlaying, "Still not at the end of the queue after \(limit) s: at \(player.position) of \(player.current?.title ?? "-")")
        return heard
    }

    /// Every song plays whole and the next one follows, whatever happens to the connection.
    func testEverySongPlaysToItsEnd() async {
        let songs = [
            song(1, "conv=1"), // converted for the first time: the size isn't known
            song(2, "conv=1;rate=60000"),
            song(3, "conv=1;rate=60000;drop=200000"),
            song(4, "rate=60000;drop=200000;down=6"),
            song(5, "rate=60000;hang=100000"),
            song(6, "drop=-1;down=5"),
            song(7, "conv=6"),
        ]
        let start = Date()
        let heard = await listen(songs, within: 130)
        XCTAssertGreaterThan(Date().timeIntervalSince(start), 7 * 12 - 1.5, "The queue was over too soon: something was cut short")
        for (s, h) in zip(songs, heard) { XCTAssertGreaterThan(h, 10.5, "Only \(h) of 12 s heard of \(s.title)") }
    }

    /// A song the server doesn't have is skipped, and the music goes on.
    func testSkipsWhatCantPlay() async {
        let songs = [song(1, "rate=200000", seconds: 6), song(2, "fail=404", seconds: 6), song(3, "json=1", seconds: 6), song(4, "conv=1", seconds: 6)]
        let heard = await listen(songs, within: 40)
        XCTAssertGreaterThan(heard[0], 4.5)
        XCTAssertGreaterThan(heard[3], 4.5)
    }

    /// Jumping past what has come in waits for it and goes on there.
    func testJumpsInASongThatsComingIn() async {
        var jumped = false
        let heard = await listen([song(1, "conv=5", seconds: 30), song(2, "", seconds: 6)], within: 40) { t in
            if t > 2, !jumped { jumped = true; self.player.seek(to: 22) }
        }
        XCTAssertTrue(jumped)
        XCTAssertGreaterThan(heard[0], 7)
        XCTAssertLessThan(heard[0], 14)
        XCTAssertGreaterThan(heard[1], 4.5)
    }
}
