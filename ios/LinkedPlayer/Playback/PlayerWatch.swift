import AVFoundation
import Foundation

/// When the music doesn't go as it should: songs that can't play, and music that stands still.
extension Player {
    /// The server is likely down when so many songs in a row can't play.
    private static let maxFailed = 5

    /// Where the playing song is now (the player's own clock, else the last tick).
    private var playedPosition: Double { max(clock.seconds, position) }

    /// What Apple's player itself plays, and where in it: the queue's index and [position] follow a moment later.
    var clock: (index: Int, seconds: Double) {
        let now = av.currentTime().seconds
        let index = behind.flatMap { $0.item === av.currentItem ? $0.index : nil } ?? queue.index
        return (index, now.isFinite ? now : 0)
    }

    /// What Apple's player itself says about it, for the debug log and the playing test.
    var inside: String {
        "\(av.reasonForWaitingToPlay?.rawValue ?? "no reason"), rate \(av.rate), at \(String(format: "%.1f", av.currentTime().seconds)), "
            + "error \(av.currentItem?.error?.localizedDescription ?? "none")"
    }

    // MARK: Songs that can't play

    /// One that can't be played (an original file iPhones can't play) plays as MP3 instead, else it's skipped.
    func failed(_ item: SongItem) {
        guard item === behind || item === playing else { return }
        let song = item.song, why = item.item.error?.localizedDescription
        // It had been playing: the file is fine. Carry on.
        if item === playing, playedPosition > 3 { recover(song, reason: why); return }
        DebugLog.warn("player", "\"\(song.title)\" couldn't play: \(why ?? "unknown error")")
        let again = playSafe.insert(song.id).inserted
        if item === behind {
            dropNext()
            // When its MP3 can't play either, it gets one more chance in its turn, and is skipped then.
            if again { loadNext() }
        } else if again {
            load(play: isPlaying, at: resumeAt ?? 0)
        } else {
            failedInARow += 1
            if failedInARow >= Self.maxFailed {
                failedInARow = 0
                DebugLog.error("player", "Stopped: \(Self.maxFailed) songs in a row couldn't play")
                Snack.show("Stopped: these songs can't be played right now")
                pause()
            } else {
                Snack.show("Couldn't play \(song.title)")
                if isPlaying { skip() }
            }
        }
    }

    /// The song can't play: on to the next one (also with Repeat One), or stop when it was the last.
    private func skip() {
        if queue.following != nil { next() } else { pause() }
    }

    /// The playing song failed or stood still partway through: load it again and go on from a couple of
    /// seconds before. It still counts as one play (scrobble, History). After three times in the same song, it moves on.
    func recover(_ song: Song, reason: String?) {
        // The same failure can be reported twice (the item fails and says it couldn't reach the end).
        guard current?.id == song.id, let item = playing?.item, recovered !== item else { return }
        recovered = item
        recoveries += 1
        let at = max(0, playedPosition - 2)
        guard recoveries <= 3 else {
            Snack.show("Couldn't keep playing \(song.title)")
            DebugLog.error("player", "Gave up on \"\(song.title)\" at \(formatTime(at)) after 3 tries")
            skip()
            return
        }
        DebugLog.warn("player", "\"\(song.title)\" stopped at \(formatTime(at)) (\(playing?.copy.quality?.rawValue ?? "iPhone file"))\(reason.map { ": " + $0 } ?? ""); picked up again (\(recoveries) of 3)")
        reload(at: at)
    }

    // MARK: Music that stands still

    /// Looks every 2 seconds whether music that should be playing is. Nothing else would notice when it
    /// isn't: the player's ticks stop with the music, and Apple's player can wait forever without a word.
    func keepWatch() {
        guardian?.cancel()
        guardian = Task { [weak self] in
            var place = -2.0, item: AVPlayerItem? = nil, since = Date(), told = false
            while let self, self.isPlaying, !Task.isCancelled {
                let time = self.av.currentTime().seconds
                let now = time.isFinite ? time : -1 // without a song there's no time
                if now != place || self.av.currentItem !== item {
                    (place, item, since, told) = (now, self.av.currentItem, Date(), false)
                } else {
                    self.stoodStill(for: Date().timeIntervalSince(since), told: &told)
                }
                self.checkSleep()
                try? await Task.sleep(nanoseconds: 2_000_000_000)
            }
            if !Task.isCancelled { self?.awake.on = false }
        }
    }

    /// The music hasn't moved for [seconds].
    private func stoodStill(for seconds: Double, told: inout Bool) {
        guard let song = current, seconds >= 2 else { return }
        if av.currentItem == nil { // it ran out of songs without a word
            DebugLog.warn("player", "Nothing was playing after \"\(song.title)\"")
            goOn()
            return
        }
        if av.timeControlStatus == .paused { // a phone call, or another app has the sound
            DebugLog.info("player", "Paused by the iPhone")
            stopped()
            return
        }
        // Is there something to play? Apple's player may hold out for more when the song comes in slowly.
        let loaded = av.currentItem?.loadedTimeRanges.last?.timeRangeValue.end.seconds ?? 0
        let coming = playing?.copy.incoming.map { !$0.done } ?? false
        if coming, loaded < (seekTarget ?? position) + 5 || seconds < 45 {
            waited(for: song, seconds, told: &told)
        } else if seconds >= 10 {
            let why = inside
            if position > duration - 3, duration > 10 {
                DebugLog.error("player", "\"\(song.title)\" didn't end by itself (\(why))")
                goOn()
            } else {
                recover(song, reason: "stood still (\(why))")
            }
        }
    }

    /// The song has been waiting for the server.
    private func waited(for song: Song, _ seconds: Double, told: inout Bool) {
        if song.isDevice, seconds >= 5 { // the iPhone has a copy of its own
            DebugLog.warn("player", "The server's copy of \"\(song.title)\" doesn't come; playing the iPhone's")
            playSafe.insert(song.id)
            reload(at: position)
        } else if seconds >= 600 {
            DebugLog.error("player", "Stopped: nothing came from the server for 10 minutes")
            Snack.show("Stopped: your server can't be reached")
            pause()
        } else if seconds >= 6, !told {
            told = true
            DebugLog.warn("player", "Waiting for the server at \(formatTime(position)) of \"\(song.title)\"")
            Snack.show("Waiting for your server. The music goes on by itself.")
        }
    }
}
