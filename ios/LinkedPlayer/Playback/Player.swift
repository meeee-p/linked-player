import Foundation
import AVFoundation
import MediaPlayer
import Observation
import UIKit
import SwiftUI
import LinkedCore

enum RepeatMode: String, Codable { case off, all, one }

/// Up Next's shuffle: off, shuffle, or smart shuffle (artists spread out). Linked songs stay together either way.
enum QueueShuffle: String, Codable { case off, shuffle, smart }

/// Where the playing song comes from, for the pill in Now Playing.
enum SongSource { case device, streaming, saved }

/// The player: a queue of songs on AVQueuePlayer (the next song is always loaded behind the
/// current one, so songs follow each other without a gap), the lock screen and Control Center,
/// play counting (the shared rule), History, Last.fm, sleep timer, A–B loop and resume.
@Observable
@MainActor
final class Player {
    static let shared = Player()

    private let av = AVQueuePlayer()
    private var model: AppModel { AppModel.shared }

    private(set) var queue: [Song] = []
    private(set) var index = 0
    var current: Song? { queue.indices.contains(index) ? queue[index] : nil }
    var upNext: [Song] { index + 1 < queue.count ? Array(queue[(index + 1)...]) : [] }
    private(set) var isPlaying = false
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    /// How far ahead the stream has loaded, in seconds.
    private(set) var buffered: Double = 0
    private(set) var source: SongSource = .streaming
    /// The quality the playing stream was asked for (nil for iPhone songs).
    private(set) var streamQuality: StreamQuality? = nil
    /// The copy that's playing: the song itself, or its better server copy.
    private(set) var playingFrom: Song? = nil
    var repeatMode: RepeatMode = .off { didSet { rebuildNext(); saveSoon() } }
    private(set) var shuffle: QueueShuffle = .off
    /// The queue in its played order, to go back to when shuffle is turned off.
    private var unshuffled: [Song]? = nil
    /// The playlist the queue came from, so its own links count when shuffling Up Next.
    private(set) var playlistId: String? = nil

    // Sleep timer
    private(set) var sleepAt: Date? = nil
    private(set) var sleepAtEndOfSong = false
    // A–B loop
    private(set) var loopA: Double? = nil
    private(set) var loopB: Double? = nil

    // Counting the playing song
    private var startedAt = Date()
    private var playedSeconds: Double = 0
    private var lastTick: Double = 0
    private var counted = false
    private var inHistory = false
    private var nowPlayingSent = false
    private var triedFallback = Set<String>()

    private var timeObserver: Any?
    private var itemObservers: [NSKeyValueObservation] = []
    private var saveTask: Task<Void, Never>?
    private var artworkFor: String? = nil

    private init() {
        av.actionAtItemEnd = .advance
        av.automaticallyWaitsToMinimizeStalling = true
        setUpSession()
        setUpRemoteCommands()
        timeObserver = av.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main) { [weak self] note in
            let item = note.object as? AVPlayerItem
            MainActor.assumeIsolated { self?.itemEnded(item) }
        }
        NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            let info = note.userInfo
            MainActor.assumeIsolated { self?.interrupted(info) }
        }
    }

    private var restored = false

    // MARK: Starting playback

    /// Plays [songs] from [startAt]. [playlistId]: the playlist they came from (its links count when shuffling).
    func play(_ songs: [Song], startAt: Int = 0, playlistId: String? = nil) {
        guard !songs.isEmpty else { return }
        queue = songs
        index = max(0, min(startAt, songs.count - 1))
        shuffle = .off
        unshuffled = nil
        self.playlistId = playlistId
        load(play: true)
    }

    /// Shuffles [songs] keeping linked songs together (smart: artists spread out) and plays them.
    func shufflePlay(_ songs: [Song], smart: Bool? = nil, playlistId: String? = nil) {
        guard !songs.isEmpty else { return }
        let useSmart = smart ?? model.smartShuffle
        let order = model.linkedShuffle(songs, smart: useSmart, playlistId: playlistId)
        queue = order
        index = 0
        unshuffled = songs
        shuffle = useSmart ? .smart : .shuffle
        self.playlistId = playlistId
        load(play: true)
    }

    func playNext(_ songs: [Song]) {
        guard !songs.isEmpty else { return }
        if queue.isEmpty { play(songs); return }
        queue.insert(contentsOf: songs, at: index + 1)
        unshuffled?.append(contentsOf: songs)
        rebuildNext()
        saveSoon()
        model.showSnack(songs.count == 1 ? "Playing next" : "\(songs.count) songs playing next")
    }

    func addToQueue(_ songs: [Song]) {
        guard !songs.isEmpty else { return }
        if queue.isEmpty { play(songs); return }
        queue.append(contentsOf: songs)
        unshuffled?.append(contentsOf: songs)
        rebuildNext()
        saveSoon()
        model.showSnack(songs.count == 1 ? "Added to queue" : "Added \(songs.count) songs to queue")
    }

    /// Jumps to a song in Up Next (an index in [upNext]).
    func jump(toUpNext offset: Int) {
        let target = index + 1 + offset
        guard queue.indices.contains(target) else { return }
        index = target
        load(play: true)
    }

    func removeFromUpNext(_ offsets: IndexSet) {
        let absolute = IndexSet(offsets.map { $0 + index + 1 })
        let removed = absolute.map { queue[$0].id }
        queue.remove(atOffsets: absolute)
        unshuffled?.removeAll { removed.contains($0.id) }
        rebuildNext()
        saveSoon()
    }

    func moveInUpNext(from: IndexSet, to: Int) {
        var rest = upNext
        rest.move(fromOffsets: from, toOffset: to)
        queue = Array(queue[...index]) + rest
        rebuildNext()
        saveSoon()
    }

    // MARK: Controls

    func toggle() { isPlaying ? pause() : resume() }

    func resume() {
        guard current != nil else { return }
        if av.currentItem == nil { load(play: true); return }
        activateSession()
        av.play()
        isPlaying = true
        updateNowPlaying()
    }

    func pause() {
        av.pause()
        isPlaying = false
        updateNowPlaying()
        save()
    }

    func next() {
        guard !queue.isEmpty else { return }
        if index + 1 < queue.count { index += 1 } else if repeatMode == .all { index = 0 } else { return }
        load(play: true)
    }

    /// Back to the start of the song, or the previous song in its first 3 seconds.
    func previous() {
        if position > 3 || index == 0 {
            seek(to: 0)
            return
        }
        index -= 1
        load(play: true)
    }

    func seek(to seconds: Double) {
        av.seek(to: CMTime(seconds: max(0, seconds), preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        position = seconds
        lastTick = seconds
        updateNowPlaying()
    }

    func cycleRepeat() {
        switch repeatMode {
        case .off: repeatMode = .all
        case .all: repeatMode = .one
        case .one: repeatMode = .off
        }
        Haptics.tap()
    }

    /// Up Next's shuffle: reshuffles what's after the playing song (keeping the rest of its linked
    /// group right after it), or puts the queue back in its played order.
    func setShuffle(_ mode: QueueShuffle) {
        guard let playing = current else { shuffle = mode; return }
        if mode == .off {
            if let original = unshuffled, let at = original.firstIndex(where: { $0.id == playing.id }) {
                queue = Array(original[at...])
                index = 0
            }
            unshuffled = nil
        } else {
            if unshuffled == nil { unshuffled = queue }
            let group = model.group(of: playing.id, playlistId: playlistId)
            let groupRest = group.map { g in
                Array(g.songIds.drop { $0 != playing.id }.dropFirst())
            } ?? []
            let rest = upNext
            let stay = rest.filter { groupRest.contains($0.id) }.sorted { (groupRest.firstIndex(of: $0.id) ?? 0) < (groupRest.firstIndex(of: $1.id) ?? 0) }
            let others = rest.filter { !groupRest.contains($0.id) }
            queue = [playing] + stay + model.linkedShuffle(others, smart: mode == .smart, playlistId: playlistId)
            index = 0
        }
        shuffle = mode
        rebuildNext()
        saveSoon()
        Haptics.tap()
    }

    // MARK: Sleep timer and A–B loop

    func sleep(minutes: Int) {
        sleepAt = Date().addingTimeInterval(Double(minutes) * 60)
        sleepAtEndOfSong = false
    }

    func sleepAtEndOfThisSong() {
        sleepAt = nil
        sleepAtEndOfSong = true
    }

    func cancelSleep() {
        sleepAt = nil
        sleepAtEndOfSong = false
        av.volume = 1
    }

    func setLoopPoint() {
        if loopA == nil { loopA = position } else if loopB == nil, position > (loopA ?? 0) + 1 { loopB = position } else { clearLoop() }
        Haptics.tap()
    }

    func clearLoop() {
        loopA = nil
        loopB = nil
    }

    var anyToolOn: Bool { sleepAt != nil || sleepAtEndOfSong || loopA != nil }

    // MARK: Loading songs into AVQueuePlayer

    /// What actually plays for a song: the file, which copy it is, where from, at what quality.
    private struct Resolved { let url: URL; let from: Song; let source: SongSource; let quality: StreamQuality? }

    /// An iPhone song plays from the iPhone, unless the server has a better (lossless) copy and
    /// "Play the better copy" is on; a server song plays from the cache, else streams. [fallback]:
    /// the first try failed, so use the safe choice (the iPhone's file, or MP3 320).
    private func resolve(_ song: Song, fallback: Bool) -> Resolved? {
        if song.isDevice {
            if !fallback, let server = model.betterServerCopy(song), let r = stream(server, fallback: false) { return r }
            guard let a = song.assetURL, let u = URL(string: a) else { return nil }
            return Resolved(url: u, from: song, source: .device, quality: nil)
        }
        return stream(song, fallback: fallback)
    }

    private func stream(_ song: Song, fallback: Bool) -> Resolved? {
        let q: StreamQuality = fallback ? .high : model.currentQuality
        if let saved = StreamCache.cached(song, q) { return Resolved(url: saved, from: song, source: .saved, quality: q) }
        guard let c = model.server, let u = Subsonic.streamURL(c, songId: song.id, quality: q) else { return nil }
        return Resolved(url: u, from: song, source: .streaming, quality: q)
    }

    private func makeItem(_ song: Song, fallback: Bool = false) -> AVPlayerItem? {
        guard let u = resolve(song, fallback: fallback)?.url else { return nil }
        let item = AVPlayerItem(asset: AVURLAsset(url: u))
        item.preferredForwardBufferDuration = 0
        return item
    }

    private var nextIndex: Int? {
        if repeatMode == .one { return nil }
        if index + 1 < queue.count { return index + 1 }
        return repeatMode == .all && !queue.isEmpty ? 0 : nil
    }

    /// Puts the current song (and the next behind it) into the player.
    private func load(play: Bool) {
        guard let song = current else { return }
        av.removeAllItems()
        itemObservers = []
        let fallback = triedFallback.contains(song.id)
        guard let item = makeItem(song, fallback: fallback) else {
            model.showSnack("Can't play \(song.title): no server connected")
            return
        }
        watch(item, song: song)
        av.insert(item, after: nil)
        if let n = nextIndex, let nextItem = makeItem(queue[n]) { watch(nextItem, song: queue[n]); av.insert(nextItem, after: item) }
        startedSong(song)
        if play {
            activateSession()
            av.play()
            isPlaying = true
        } else {
            isPlaying = false
        }
        updateNowPlaying()
        saveSoon()
    }

    /// The queue changed after the playing song: reload what's behind it.
    private func rebuildNext() {
        guard let currentItem = av.currentItem else { return }
        for item in av.items() where item !== currentItem { av.remove(item) }
        if let n = nextIndex, let nextItem = makeItem(queue[n]) {
            watch(nextItem, song: queue[n])
            av.insert(nextItem, after: currentItem)
        }
    }

    /// If a song can't be played (an original file iPhones can't play), it plays as MP3 instead.
    private func watch(_ item: AVPlayerItem, song: Song) {
        let obs = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            guard item.status == .failed else { return }
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    guard let self else { return }
                    if !self.triedFallback.contains(song.id) {
                        self.triedFallback.insert(song.id)
                        if self.current?.id == song.id { self.load(play: true) } else { self.rebuildNext() }
                    } else if self.current?.id == song.id {
                        self.model.showSnack("Couldn't play \(song.title)")
                        self.next()
                    }
                }
            }
        }
        itemObservers.append(obs)
    }

    private func itemEnded(_ item: AVPlayerItem?) {
        if sleepAtEndOfSong {
            sleepAtEndOfSong = false
            pause()
            seek(to: 0)
            return
        }
        if repeatMode == .one {
            seek(to: 0)
            av.play()
            startedSong(current!)
            return
        }
        guard let n = nextIndex else {
            // End of the queue.
            isPlaying = false
            updateNowPlaying()
            return
        }
        index = n
        // AVQueuePlayer moves on to the item behind by itself (no gap); queue up the one after.
        // If it hasn't (nothing was loaded behind), load the next song now.
        guard let moved = av.currentItem, moved !== item else {
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    if let moved = self.av.currentItem, moved !== item { self.continueAfterAdvance() } else { self.load(play: true) }
                }
            }
            return
        }
        continueAfterAdvance()
    }

    private func continueAfterAdvance() {
        do {
            if let song = current {
                startedSong(song)
                rebuildNext()
                updateNowPlaying()
                saveSoon()
            }
        }
    }

    private func startedSong(_ song: Song) {
        startedAt = Date()
        playedSeconds = 0
        lastTick = 0
        counted = false
        inHistory = false
        nowPlayingSent = false
        position = 0
        duration = song.duration
        buffered = 0
        let r = resolve(song, fallback: triedFallback.contains(song.id))
        source = r?.source ?? (song.isDevice ? .device : .streaming)
        streamQuality = r?.quality
        playingFrom = r?.from ?? song
        // The iPhone's own files: find out their format for the quality badge.
        if source == .device { Task { await model.probe(song) } }
        clearLoop()
        // Download the next songs now, so they start at once and play again without data.
        let upcoming = Array(upNext.prefix(2))
        if !upcoming.isEmpty { StreamCache.preload(upcoming, quality: model.currentQuality) }
    }

    // MARK: Every half second

    private func tick() {
        guard let item = av.currentItem, let song = current else { return }
        let t = av.currentTime().seconds
        if t.isFinite { position = t }
        let d = item.duration.seconds
        duration = d.isFinite && d > 0 ? d : song.duration
        if let range = item.loadedTimeRanges.last?.timeRangeValue {
            let end = (range.start + range.duration).seconds
            if end.isFinite { buffered = end }
        }
        guard isPlaying else { lastTick = position; return }
        let delta = position - lastTick
        if delta > 0 && delta < 2 { playedSeconds += delta }
        lastTick = position

        if !inHistory && playedSeconds >= 10 {
            inHistory = true
            model.addHistory(song)
        }
        if !nowPlayingSent && playedSeconds >= 2 {
            nowPlayingSent = true
            LastFmClient.shared.nowPlaying(song)
        }
        if !counted && LinkedShuffleCoreKt.countsAsPlay(playedMs: Int64(playedSeconds * 1000), lengthMs: Int64(duration * 1000)) {
            counted = true
            model.recordPlay(song, startedAt: startedAt, length: duration)
            LastFmClient.shared.scrobble(song, startedAt: startedAt, length: duration)
        }
        // A–B loop
        if let a = loopA, let b = loopB, position >= b { seek(to: a) }
        // Sleep timer, fading out over the last 10 seconds.
        if let at = sleepAt {
            let left = at.timeIntervalSinceNow
            if left <= 0 {
                sleepAt = nil
                pause()
                av.volume = 1
            } else if left < 10 {
                av.volume = Float(left / 10)
            }
        }
        if Int(position) % 5 == 0 { save() }
    }

    // MARK: Audio session, interruptions

    private func setUpSession() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
    }

    private func activateSession() {
        try? AVAudioSession.sharedInstance().setActive(true)
    }

    private func interrupted(_ info: [AnyHashable: Any]?) {
        guard let raw = info?[AVAudioSessionInterruptionTypeKey] as? UInt, let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
        if type == .began {
            isPlaying = false
            updateNowPlaying()
        } else if let opts = info?[AVAudioSessionInterruptionOptionKey] as? UInt,
                  AVAudioSession.InterruptionOptions(rawValue: opts).contains(.shouldResume) {
            resume()
        }
    }

    // MARK: Lock screen and Control Center

    private func setUpRemoteCommands() {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.resume() }; return .success }
        c.pauseCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.pause() }; return .success }
        c.togglePlayPauseCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.toggle() }; return .success }
        c.nextTrackCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.next() }; return .success }
        c.previousTrackCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.previous() }; return .success }
        c.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let t = e.positionTime
            MainActor.assumeIsolated { self?.seek(to: t) }
            return .success
        }
    }

    private func updateNowPlaying() {
        guard let song = current else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: song.title,
            MPMediaItemPropertyArtist: song.artist,
            MPMediaItemPropertyAlbumTitle: song.album,
            MPMediaItemPropertyPlaybackDuration: duration > 0 ? duration : song.duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
        ]
        if let old = MPNowPlayingInfoCenter.default().nowPlayingInfo, artworkFor == song.id, let art = old[MPMediaItemPropertyArtwork] {
            info[MPMediaItemPropertyArtwork] = art
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        if artworkFor != song.id {
            artworkFor = song.id
            Task {
                guard let image = await ArtworkLoader.shared.image(for: song, size: 600) else { return }
                guard self.current?.id == song.id else { return }
                var now = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]
                now[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
                MPNowPlayingInfoCenter.default().nowPlayingInfo = now
            }
        }
    }

    // MARK: Resume where you left off

    private struct Saved: Codable {
        var ids: [String]
        var index: Int
        var position: Double
        var repeatMode: RepeatMode
        var shuffle: QueueShuffle
        var playlistId: String?
    }

    private func saveSoon() {
        saveTask?.cancel()
        saveTask = Task {
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            if !Task.isCancelled { self.save() }
        }
    }

    private func save() {
        let saved = Saved(ids: queue.map(\.id), index: index, position: position, repeatMode: repeatMode, shuffle: shuffle, playlistId: playlistId)
        Files.save(saved, "queue.json")
    }

    /// Restores the last queue, paused, when the app starts (once the library is loaded).
    func restore() {
        guard !restored, queue.isEmpty else { return }
        restored = true
        guard let saved = Files.load(Saved.self, "queue.json"), !saved.ids.isEmpty else { return }
        let songs = saved.ids.compactMap { model.song($0) }
        guard !songs.isEmpty else { return }
        queue = songs
        index = min(max(0, saved.index), songs.count - 1)
        repeatMode = saved.repeatMode
        shuffle = saved.shuffle
        playlistId = saved.playlistId
        load(play: false)
        if saved.position > 0 { seek(to: saved.position) }
    }
}
