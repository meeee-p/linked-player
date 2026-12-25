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
        _ = MainWatch.shared
        run = String(UUID().uuidString.prefix(8))
        SongDownload.quiet = 3
        StreamCache.clear()
        model.server.config = ServerConfig(url: "http://127.0.0.1:8099", user: "test", salt: "salt", token: "token")
        model.settings.wifiQuality = .high
        model.settings.mobileQuality = .high
        DebugLog.clear()
    }

    private func song(_ n: Int, _ faults: String, seconds: Int = 12) -> Song {
        Song(id: "dur=\(seconds);\(faults);n=\(n)-\(run)", title: "\(n) \(faults)", artist: "Test", album: "Test", albumId: "t",
             duration: Double(seconds), suffix: "flac")
    }

    /// Plays [songs] and gives how many seconds were heard of each, until the queue ends.
    private func listen(_ songs: [Song], within limit: Double, _ during: (Double) -> Void = { _ in }) async -> [Double] {
        var heard = Heard(songs.map(\.duration))
        // How long the test had to wait for its turn, and a part of it that the app can't hold up.
        var late = 0.0
        let mac = Task.detached {
            var late = 0.0
            while !Task.isCancelled {
                let before = Date()
                try? await Task.sleep(nanoseconds: 100_000_000)
                late = max(late, Date().timeIntervalSince(before) - 0.1)
            }
            return late
        }
        // Since when the player stands still, and what it says meanwhile.
        var still = (index: -1, place: 0.0, since: 0.0), looks: [String] = []

        let start = Date()
        player.play(songs)
        var time: Double { Date().timeIntervalSince(start) }
        while time < limit, player.isPlaying {
            let before = Date()
            try? await Task.sleep(nanoseconds: 100_000_000)
            let waited = Date().timeIntervalSince(before) - 0.1
            if waited > 0.7 { print("Held up \(String(format: "%.1f", waited)) s until \(String(format: "%.1f", Date().timeIntervalSince1970)), at \(String(format: "%.1f", time)) s") }
            late = max(late, waited)
            let (now, clock) = (time, player.clock)
            during(now)
            heard.look(clock.index, clock.seconds, time: now)
            if clock.index != still.index || clock.seconds != still.place {
                if now - still.since > 1, still.index >= 0 {
                    print("Stood still at \(still.place) of song \(still.index + 1) for \(String(format: "%.1f", now - still.since)) s. The player: \(looks.joined(separator: " | "))")
                }
                still = (clock.index, clock.seconds, now)
                looks = []
            }
            looks.append("\(String(format: "%.1f", now)): \(player.inside)")
        }
        if !player.isPlaying { heard.ended(time: time) }
        mac.cancel()
        let macLate = await mac.value
        print("Heard \(zip(songs, heard.seconds).map { "\($0.title): \(String(format: "%.1f", $1)) s" }) in \(Int(time)) s. "
            + "Held up for at most \(String(format: "%.1f", late)) s in the app, \(String(format: "%.1f", macLate)) s on the whole Mac")
        print(DebugLog.text())
        XCTAssertFalse(player.isPlaying, "Still not at the end of the queue after \(limit) s: at \(player.position) of \(player.current?.title ?? "-")")
        return heard.seconds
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
        for (s, h) in zip(songs, heard) { XCTAssertGreaterThan(h, 11, "Only \(h) of 12 s heard of \(s.title)") }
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
