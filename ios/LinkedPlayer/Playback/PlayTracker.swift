import Foundation
import LinkedCore

/// Counts how long the playing song has really been heard, and passes that on: History, play counts,
/// Last.fm. By the shared rules (:core).
@MainActor
struct PlayTracker {
    private var startedAt = Date()
    private var heard = 0.0
    /// Where the song was at the last look, and when that was.
    private var place = 0.0
    private var looked = Date()
    // What was passed on already.
    private var announced = false
    private var inHistory = false
    private var counted = false
    private var scrobbled = false

    /// The song is at [position] now. Moving on further than the time that passed is a jump, not music. (A
    /// look can come late, and what played meanwhile still counts.)
    mutating func look(at position: Double, playing: Bool, now: Date = Date()) {
        let moved = position - place
        if playing, moved > 0, moved < now.timeIntervalSince(looked) + 1 { heard += moved }
        jumped(to: position, now: now)
    }

    /// A seek: what was skipped wasn't heard.
    mutating func jumped(to position: Double, now: Date = Date()) { (place, looked) = (position, now) }

    /// Passes on what [song] has come to by now.
    mutating func report(_ song: Song, length: Double) {
        let lastFm = LastFmClient.shared
        let (heardMs, lengthMs) = (Int64(heard * 1000), Int64(length * 1000))
        if !announced, heard >= 2 {
            announced = true
            lastFm.nowPlaying(song)
        }
        if !inHistory, heard >= 10 {
            inHistory = true
            AppModel.shared.lists.addHistory(song)
        }
        if !counted, LinkedShuffleCoreKt.countsAsPlay(playedMs: heardMs, lengthMs: lengthMs) {
            counted = true
            AppModel.shared.lists.addPlay(song, startedAt: startedAt, length: length)
        }
        // Scrobbles follow the owner's own rule (Settings → Last.fm); by default the same as a play.
        if !scrobbled, lastFm.scrobbleDue(playedMs: heardMs, lengthMs: lengthMs) {
            scrobbled = true
            lastFm.scrobble(song, startedAt: startedAt, length: length)
        }
    }
}
