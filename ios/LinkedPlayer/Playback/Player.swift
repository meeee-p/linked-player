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
    /// The volume leveling gives the playing song (0–1); the sleep timer fades out from here.
    private var levelVolume: Float = 1
    var repeatMode: RepeatMode = .off { didSet { rebuildNext(); saveSoon() } }
    private(set) var shuffle: QueueShuffle = .off
    /// The queue in its played order, to go back to when shuffle is turned off.
    private var unshuffled: [Song]? = nil
    /// The playlist the queue came from, so its own links count when shuffling Up Next.
    private(set) var playlistId: String? = nil

    // Sleep timer
    private(set) var sleepAt: Date? = nil
    private(set) var sleepAtEndOfSong = false
    /// "End of linked group": the group's song ids; stops after its last song in the queue.
    private(set) var sleepAtEndOfGroup: [String]? = nil
    // A–B loop
    private(set) var loopA: Double? = nil
    private(set) var loopB: Double? = nil

    // Counting the playing song
    private var startedAt = Date()
    private var playedSeconds: Double = 0
    private var lastTick: Double = 0
    private var counted = false
    private var scrobbled = false
    private var inHistory = false
    private var nowPlayingSent = false
    private var triedFallback = Set<String>()
    /// A stream that dropped partway through is picked up again where it was (see [recover]).
    private var resumeAt: Double? = nil
    private var recoveringSongId: String? = nil
    private var recoveries = 0
    private var lastRecovery = Date.distantPast
    /// A seek the stream couldn't do (a converted stream can't jump): done once the song is saved.
    private var seekWhenSaved: Double? = nil
    private var startingSong: String? = nil
    private var startingAt = Date()
    private var waitingSince: Date? = nil
    private var statusObserver: NSKeyValueObservation?

    private var timeObserver: Any?
    /// How often the player is checked: twice a second on screen, every 2 seconds in the
    /// background (nothing to draw, and waking up less often saves battery).
    private var tickInterval: Double = 0.5
    /// A seek on its way: the bar shows where you went until the player gets there.
    private var seekTarget: Double? = nil
    private var lastSaved = Date.distantPast
    private var itemObservers: [NSKeyValueObservation] = []
    private var currentItemObserver: NSKeyValueObservation?
    /// What the playing item really plays (which copy, from where), and the same for the item
    /// loaded behind it. AVQueuePlayer moves on to that item by itself, without a gap.
    private var currentResolved: Resolved? = nil
    private var nextItem: AVPlayerItem? = nil
    private var nextItemIndex: Int? = nil
    private var nextItemSongId: String? = nil
    private var nextResolved: Resolved? = nil
    private var saveTask: Task<Void, Never>?
    private var artworkFor: String? = nil

    private init() {
        av.actionAtItemEnd = .advance
        av.automaticallyWaitsToMinimizeStalling = true
        setUpSession()
        setUpRemoteCommands()
        startTicking(0.5)
        NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.startTicking(2) }
        }
        NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.startTicking(0.5) }
        }
        // For the debug log: how long a song took to start, and how long the music waited for data.
        statusObserver = av.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            let status = player.timeControlStatus
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    guard let self else { return }
                    if status == .playing {
                        if let s = self.startingSong {
                            DebugLog.info("player", "Playing \(s), started in \(Int(Date().timeIntervalSince(self.startingAt) * 1000)) ms")
                            self.startingSong = nil
                        }
                        if let w = self.waitingSince, Date().timeIntervalSince(w) >= 0.5 {
                            DebugLog.warn("player", "Waited \(String(format: "%.1f", Date().timeIntervalSince(w))) s for data at \(formatTime(self.position)) of \"\(self.current?.title ?? "?")\"")
                        }
                        self.waitingSince = nil
                    } else if status == .waitingToPlayAtSpecifiedRate, self.startingSong == nil, self.position > 1 {
                        if self.waitingSince == nil { self.waitingSince = Date() }
                    }
                }
            }
        }
        // The player moved on to the item behind the playing one: that's the next song starting.
        currentItemObserver = av.observe(\.currentItem, options: [.new]) { [weak self] _, _ in
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.currentItemChanged() } }
        }
        NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main) { [weak self] note in
            let item = note.object as? AVPlayerItem
            MainActor.assumeIsolated { self?.itemEnded(item) }
        }
        // A stream waiting for data (worth knowing when songs stop or skip).
        NotificationCenter.default.addObserver(forName: AVPlayerItem.playbackStalledNotification, object: nil, queue: .main) { [weak self] note in
            MainActor.assumeIsolated {
                guard let self, let item = note.object as? AVPlayerItem, item === self.av.currentItem, let song = self.current else { return }
                DebugLog.warn("player", "Waiting for data at \(formatTime(self.position)) of \"\(song.title)\"")
            }
        }
        // A stream that fails partway through (connection lost): picked up again where it was.
        NotificationCenter.default.addObserver(forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: nil, queue: .main) { [weak self] note in
            let item = note.object as? AVPlayerItem
            MainActor.assumeIsolated {
                guard let self, let item, item === self.av.currentItem, let song = self.current else { return }
                self.recover(song, reason: (note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error)?.localizedDescription)
            }
        }
        NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            let info = note.userInfo
            MainActor.assumeIsolated { self?.interrupted(info) }
        }
    }

    private var restored = false

    // MARK: Starting playback

    /// "Play from Here" in a song's menu: the next `play` starts right at the song, even in the
    /// middle of a linked group (set just before the row's own action runs).
    var fromHereOnce = false

    /// Plays [songs] from [startAt]. [playlistId]: the playlist they came from (its links count when shuffling).
    func play(_ all: [Song], startAt: Int = 0, playlistId: String? = nil) {
        // Offline: leave out what can't play now, starting from the song that was tapped.
        let songs = model.playable(all)
        let startId = all.indices.contains(startAt) ? all[startAt].id : nil
        let startAt = startId.flatMap { id in songs.firstIndex { $0.id == id } } ?? 0
        guard !songs.isEmpty else {
            if !all.isEmpty { model.showSnack("Offline: none of these songs are on this iPhone.") }
            return
        }
        // A linked group always plays from its first song (as on Android), unless "Play from Here".
        let fromHere = fromHereOnce
        fromHereOnce = false
        let (ordered, from) = fromHere ? (songs, max(0, min(startAt, songs.count - 1)))
            : LinkedStart.arrange(songs, start: max(0, min(startAt, songs.count - 1))) { model.group(of: $0, playlistId: playlistId)?.songIds }
        queue = ordered
        index = from
        shuffle = .off
        unshuffled = nil
        self.playlistId = playlistId
        load(play: true)
    }

    /// Shuffles [songs] keeping linked songs together (smart: artists spread out) and plays them.
    func shufflePlay(_ all: [Song], smart: Bool? = nil, playlistId: String? = nil) {
        let songs = model.playable(all)
        guard !songs.isEmpty else {
            if !all.isEmpty { model.showSnack("Offline: none of these songs are on this iPhone.") }
            return
        }
        let useSmart = smart ?? model.smartShuffle
        let order = model.linkedShuffle(songs, smart: useSmart, playlistId: playlistId)
        queue = order
        index = 0
        unshuffled = songs
        shuffle = useSmart ? .smart : .shuffle
        self.playlistId = playlistId
        load(play: true)
    }

    func playNext(_ all: [Song]) {
        let songs = model.playable(all)
        guard !songs.isEmpty else { return }
        if queue.isEmpty { play(songs); return }
        queue.insert(contentsOf: songs, at: index + 1)
        unshuffled?.append(contentsOf: songs)
        rebuildNext()
        saveSoon()
        model.showSnack(songs.count == 1 ? "Playing next" : "\(songs.count) songs playing next")
    }

    func addToQueue(_ all: [Song]) {
        let songs = model.playable(all)
        guard !songs.isEmpty else { return }
        if queue.isEmpty { play(songs); return }
        queue.append(contentsOf: songs)
        unshuffled?.append(contentsOf: songs)
        rebuildNext()
        saveSoon()
        model.showSnack(songs.count == 1 ? "Added to queue" : "Added \(songs.count) songs to queue")
    }

    /// Plays a song again from History: it goes right after the playing one and starts, and the
    /// rest of the queue stays (as on Android).
    func playFromHistory(_ s: Song) {
        if queue.isEmpty { play([s]); return }
        queue.insert(s, at: index + 1)
        unshuffled?.append(s)
        index += 1
        load(play: true)
        saveSoon()
    }

    /// Jumps to a song in Up Next (an index in [upNext]).
    func jump(toUpNext offset: Int) {
        let target = index + 1 + offset
        guard queue.indices.contains(target) else { return }
        index = target
        load(play: true)
    }

    /// Plays the queue's song at [i] (Now Playing's linked group strip).
    func jump(toIndex i: Int) {
        guard queue.indices.contains(i), i != index else { return }
        index = i
        load(play: true)
    }

    /// Plays the queue's song at [i] from [seconds] in (dragging Now Playing's linked group bar).
    func jump(toIndex i: Int, at seconds: Double) {
        guard queue.indices.contains(i) else { return }
        if i == index { seek(to: seconds); return }
        index = i
        resumeAt = seconds > 1 ? seconds : nil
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

    /// Links the Up Next songs at [offsets] (in the order picked) everywhere and gathers them in
    /// the queue right after the first one picked (as on Android; same as `QueueLink` in :core).
    func linkInUpNext(_ offsets: [Int]) {
        var rest = upNext
        var picked: [Int] = []
        for o in offsets where rest.indices.contains(o) && !picked.contains(o) { picked.append(o) }
        guard picked.count >= 2 else { model.showSnack("Select at least 2 songs to link"); return }
        model.link(picked.map { rest[$0].id })
        var order = Array(rest.indices)
        for k in 1..<picked.count {
            guard let prev = order.firstIndex(of: picked[k - 1]), let from = order.firstIndex(of: picked[k]) else { continue }
            let to = from > prev ? prev + 1 : prev
            if from != to { order.insert(order.remove(at: from), at: to) }
        }
        rest = order.map { rest[$0] }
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
        let target: Int
        if index + 1 < queue.count { target = index + 1 } else if repeatMode == .all { target = 0 } else { return }
        // The next song is already loaded behind this one: just move on to it.
        if nextItem != nil, nextItemIndex == target, target != index {
            activateSession()
            av.advanceToNextItem()
            av.play()
            isPlaying = true
            return
        }
        index = target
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
        let t = max(0, seconds)
        // A streamed song that has been saved since it started: play the saved file from there
        // (seeking in a file is exact and needs no data).
        if source == .streaming, let song = current, let saved = StreamCache.cached(playingFrom ?? song, streamQuality ?? model.currentQuality),
           let current = av.currentItem {
            let item = AVPlayerItem(asset: AVURLAsset(url: saved))
            watch(item, song: song)
            av.insert(item, after: current)
            av.advanceToNextItem()
            source = .saved
            currentResolved = Resolved(url: saved, from: playingFrom ?? song, source: .saved, quality: streamQuality)
        }
        // A stream that can't jump there (the server converts it as it goes, so only what has
        // arrived can be reached): save the whole song and jump once it's saved (seconds on Wi-Fi).
        if source == .streaming, let item = av.currentItem, item.status == .readyToPlay {
            let target = CMTime(seconds: t, preferredTimescale: 600)
            let reachable = item.seekableTimeRanges.contains { $0.timeRangeValue.containsTime(target) }
            // Back to the start (the restart and previous buttons): a fresh stream starts there.
            if !reachable && t < 1 {
                let keep = (startedAt, playedSeconds, counted, inHistory, nowPlayingSent)
                let wasPlaying = isPlaying
                load(play: wasPlaying)
                (startedAt, playedSeconds, counted, inHistory, nowPlayingSent) = keep
                startingSong = nil
                return
            }
            if !reachable {
                seekWhenSaved = t
                saveCurrentSong()
                model.showSnack("Jumps there once the song has loaded")
                DebugLog.info("player", "Can't jump to \(formatTime(t)) in the stream of \"\(current?.title ?? "?")\" yet; saving it first")
                return
            }
        }
        av.currentItem?.cancelPendingSeeks()
        seekTarget = t
        position = t
        lastTick = t
        // Streams: a little leeway lets the player start from the nearest point it can reach
        // quickly, instead of fetching and decoding its way to the exact sample.
        let leeway = source == .streaming ? CMTime(seconds: 0.3, preferredTimescale: 600) : .zero
        av.seek(to: CMTime(seconds: t, preferredTimescale: 600), toleranceBefore: leeway, toleranceAfter: leeway) { [weak self] _ in
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    guard let self, self.seekTarget == t else { return }
                    self.seekTarget = nil
                    let now = self.av.currentTime().seconds
                    if now.isFinite { self.position = now; self.lastTick = now }
                    self.updateNowPlaying()
                }
            }
        }
        updateNowPlaying()
    }

    /// Saves the playing song in full (in the background). Seeking then plays from the saved file,
    /// and a later drop picks up from it instead of the stream.
    private func saveCurrentSong() {
        guard let song = current else { return }
        let from = playingFrom ?? song
        let q = streamQuality ?? model.currentQuality
        StreamCache.preload([from], quality: q, first: true, saved: { [weak self] saved in
            guard let self, saved.id == from.id, self.current?.id == song.id else { return }
            if let t = self.seekWhenSaved {
                self.seekWhenSaved = nil
                self.seek(to: t)
            } else if self.source == .streaming, q != .original {
                // Saved: play on from the file (same place) instead of the converted stream, which
                // can drop and can't jump. seek() moves to the saved file by itself.
                DebugLog.info("player", "\"\(song.title)\" saved; playing on from the file")
                self.seek(to: self.playedPosition())
            }
        }, failed: { [weak self] failedSong, _ in
            guard let self, failedSong.id == from.id, self.current?.id == song.id, self.seekWhenSaved != nil else { return }
            self.seekWhenSaved = nil
            self.model.showSnack("Couldn't load the whole song to jump there")
        })
    }

    private func startTicking(_ interval: Double) {
        if let o = timeObserver { av.removeTimeObserver(o) }
        tickInterval = interval
        timeObserver = av.addPeriodicTimeObserver(forInterval: CMTime(seconds: interval, preferredTimescale: 600), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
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
        sleepAtEndOfGroup = nil
    }

    func sleepAtEndOfThisSong() {
        sleepAt = nil
        sleepAtEndOfGroup = nil
        sleepAtEndOfSong = true
    }

    /// Stops after the playing song's linked group (as :core's `LinkedStart.stopsAfter`).
    func sleepAtEndOfThisGroup(_ songIds: [String]) {
        sleepAt = nil
        sleepAtEndOfSong = false
        sleepAtEndOfGroup = songIds
    }

    func cancelSleep() {
        sleepAt = nil
        sleepAtEndOfSong = false
        sleepAtEndOfGroup = nil
        av.volume = levelVolume
    }

    func setLoopPoint() {
        if loopA == nil { loopA = position } else if loopB == nil, position > (loopA ?? 0) + 1 { loopB = position } else { clearLoop() }
        Haptics.tap()
    }

    func clearLoop() {
        loopA = nil
        loopB = nil
    }

    var anyToolOn: Bool { sleepAt != nil || sleepAtEndOfSong || sleepAtEndOfGroup != nil || loopA != nil }

    /// Whether "End of linked group" stops after the playing song: it's the group's last in the
    /// queue (the next one isn't in the group), or not in the group at all.
    private func groupEndsHere(_ group: [String]) -> Bool {
        guard let id = current?.id, group.contains(id) else { return true }
        guard queue.indices.contains(index + 1) else { return true }
        let next = queue[index + 1].id
        return !group.contains(next) || next == id
    }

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

    private func makeItem(_ song: Song, fallback: Bool = false) -> (AVPlayerItem, Resolved)? {
        guard let r = resolve(song, fallback: fallback) else { return nil }
        let item = AVPlayerItem(asset: AVURLAsset(url: r.url))
        item.preferredForwardBufferDuration = 0
        return (item, r)
    }

    /// The song that plays after this one (the same song again with Repeat One).
    private var nextIndex: Int? {
        if repeatMode == .one { return queue.isEmpty ? nil : index }
        if index + 1 < queue.count { return index + 1 }
        return repeatMode == .all && !queue.isEmpty ? 0 : nil
    }

    /// Puts the current song (and the next behind it) into the player.
    private func load(play: Bool) {
        guard let song = current else { return }
        clearNext()
        av.removeAllItems()
        itemObservers = []
        let fallback = triedFallback.contains(song.id)
        guard let made = makeItem(song, fallback: fallback) else {
            model.showSnack("Can't play \(song.title): no server connected")
            return
        }
        let (item, r) = made
        watch(item, song: song)
        currentResolved = r
        av.insert(item, after: nil)
        queueNext(after: item)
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

    /// The queue changed after the playing song: make sure the right song is loaded behind it.
    /// When it already is, it's kept (with what it has buffered), so the change can't cause a gap.
    private func rebuildNext() {
        guard let currentItem = av.currentItem else { return }
        if let n = nextIndex, nextItem != nil, nextItemSongId == queue[n].id,
           av.items().contains(where: { $0 === nextItem }) {
            nextItemIndex = n
            return
        }
        for item in av.items() where item !== currentItem { av.remove(item) }
        clearNext()
        queueNext(after: currentItem)
    }

    private func queueNext(after item: AVPlayerItem) {
        guard let n = nextIndex, let made = makeItem(queue[n], fallback: triedFallback.contains(queue[n].id)) else { return }
        let (next, r) = made
        watch(next, song: queue[n])
        av.insert(next, after: item)
        nextItem = next
        nextItemIndex = n
        nextItemSongId = queue[n].id
        nextResolved = r
    }

    private func clearNext() {
        nextItem = nil
        nextItemIndex = nil
        nextItemSongId = nil
        nextResolved = nil
    }

    /// If a song can't be played (an original file iPhones can't play), it plays as MP3 instead.
    private func watch(_ item: AVPlayerItem, song: Song) {
        let obs = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            if item.status == .readyToPlay {
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        guard let self, item === self.av.currentItem, let t = self.resumeAt else { return }
                        self.resumeAt = nil
                        self.seek(to: t)
                    }
                }
                return
            }
            guard item.status == .failed else { return }
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    guard let self else { return }
                    // It had been playing: the connection dropped, the file is fine. Carry on.
                    if item === self.av.currentItem, self.current?.id == song.id, self.playedPosition() > 3 {
                        self.recover(song, reason: item.error?.localizedDescription)
                        return
                    }
                    DebugLog.warn("player", "\"\(song.title)\" couldn't play: \(item.error?.localizedDescription ?? "unknown error")")
                    if !self.triedFallback.contains(song.id) {
                        self.triedFallback.insert(song.id)
                        if item === self.nextItem {
                            self.nextItemSongId = nil
                            self.rebuildNext()
                        } else if self.current?.id == song.id { self.load(play: true) }
                    } else if self.current?.id == song.id {
                        self.model.showSnack("Couldn't play \(song.title)")
                        self.next()
                    }
                }
            }
        }
        itemObservers.append(obs)
    }

    /// A song played to its end. Moving on to the next one is done by AVQueuePlayer itself (no
    /// gap, nothing reloaded) and noticed in [currentItemChanged]; here only the sleep timer and
    /// the end of the queue need handling.
    private func itemEnded(_ item: AVPlayerItem?) {
        guard let item, item === av.currentItem || av.currentItem == nil else { return }
        // A stream that "ended" well before the song does: the server or the connection stopped
        // sending. Pick it up again instead of skipping to the next song (or starting over).
        if source == .streaming, let song = current, song.duration > 30 {
            let at = playedPosition()
            if at > 3 && at < song.duration - 10 && at < song.duration * 0.92 {
                recover(song, reason: nil)
                return
            }
        }
        if sleepAtEndOfSong || (sleepAtEndOfGroup.map(groupEndsHere) ?? false) {
            sleepAtEndOfSong = false
            sleepAtEndOfGroup = nil
            av.pause()
            isPlaying = false
            updateNowPlaying()
            save()
        }
        if nextItem == nil {
            // End of the queue: stay on the last song, ready to play it again.
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    self.isPlaying = false
                    self.load(play: false)
                }
            }
        }
    }

    private func currentItemChanged() {
        guard let now = av.currentItem, let next = nextItem, now === next, let n = nextItemIndex,
              queue.indices.contains(n) else { return }
        index = n
        currentResolved = nextResolved
        clearNext()
        if let song = current {
            startedSong(song)
            rebuildNext()
            updateNowPlaying()
            saveSoon()
        }
    }

    /// Volume leveling (Settings → Sound): the server's ReplayGain numbers for the playing song
    /// (or for its server copy, when it's the iPhone's own file), by :core's `VolumeLeveling`. The
    /// player can only turn a song down, so quiet songs play at full volume; no numbers, full volume.
    /// Set when a song starts: after a gapless change it lands a moment into the new song.
    func applyLeveling() {
        var gain: (track: Double?, album: Double?) = (nil, nil)
        if let song = current, let server = model.serverSong(playingFrom ?? song) {
            gain = (server.trackGain, server.albumGain)
        }
        levelVolume = Float(VolumeLeveling.shared.volumeFor(
            mode: model.leveling,
            trackGain: gain.track.map { KotlinDouble(value: $0) },
            albumGain: gain.album.map { KotlinDouble(value: $0) }
        ))
        if sleepAt == nil || (sleepAt?.timeIntervalSinceNow ?? 0) >= 10 { av.volume = levelVolume }
    }

    private func startedSong(_ song: Song) {
        startedAt = Date()
        playedSeconds = 0
        lastTick = 0
        counted = false
        scrobbled = false
        inHistory = false
        nowPlayingSent = false
        position = 0
        duration = song.duration
        buffered = 0
        let r = currentResolved ?? resolve(song, fallback: triedFallback.contains(song.id))
        source = r?.source ?? (song.isDevice ? .device : .streaming)
        streamQuality = r?.quality
        playingFrom = r?.from ?? song
        applyLeveling()
        // Logged once it actually plays, with how long that took.
        startingSong = "\"\(song.title)\" (\(source == .streaming ? "streaming" : source == .saved ? "saved copy" : "iPhone file")\(streamQuality.map { ", " + $0.rawValue } ?? ""))"
        startingAt = Date()
        // The iPhone's own files: find out their format for the quality badge.
        if source == .device { Task { await model.probe(song) } }
        clearLoop()
        seekWhenSaved = nil
        // A converted stream (MP3) can't jump around: save it whole now so seeking works soon.
        if source == .streaming, (streamQuality ?? .original) != .original { saveCurrentSong() }
        // Download the next songs now, so they start at once and play again without data.
        let upcoming = Array(upNext.prefix(2))
        if !upcoming.isEmpty {
            StreamCache.preload(upcoming, quality: model.currentQuality) { [weak self] saved in self?.savedAhead(saved) }
        }
    }

    /// A song saved ahead of time. If it's the one loaded behind the playing song as a stream,
    /// load the file instead: otherwise the same song would be downloaded twice (once saved, once
    /// streamed), which costs data and battery.
    private func savedAhead(_ song: Song) {
        guard nextItemSongId == song.id, nextResolved?.source == .streaming,
              let next = nextItem, next !== av.currentItem else { return }
        nextItemSongId = nil
        rebuildNext()
    }

    /// Where the playing song is now (the player's own clock, else the last tick).
    private func playedPosition() -> Double {
        let t = av.currentTime().seconds
        return max(t.isFinite ? t : 0, position)
    }

    /// The playing stream dropped partway through: load the same song again and go on from a
    /// couple of seconds before where it stopped. It still counts as one play (scrobble, History).
    /// After three drops of the same song in a row, it moves on.
    private func recover(_ song: Song, reason: String?) {
        // The same drop can be reported twice (the item fails and says it couldn't reach the end).
        guard current?.id == song.id, Date().timeIntervalSince(lastRecovery) > 2 else { return }
        lastRecovery = Date()
        if recoveringSongId == song.id { recoveries += 1 } else { recoveringSongId = song.id; recoveries = 1 }
        guard recoveries <= 3 else {
            model.showSnack("Couldn't keep streaming \(song.title)")
            DebugLog.error("player", "Gave up on \"\(song.title)\" after 3 drops")
            next()
            return
        }
        let at = max(0, playedPosition() - 2)
        // Save it whole too, so another drop (or a jump) plays from the file.
        saveCurrentSong()
        let keep = (startedAt, playedSeconds, counted, inHistory, nowPlayingSent)
        resumeAt = at > 1 ? at : nil
        load(play: true)
        (startedAt, playedSeconds, counted, inHistory, nowPlayingSent) = keep
        position = at
        lastTick = at
        model.showSnack("The stream dropped at \(formatTime(at)), picked up again")
        DebugLog.warn("player", "Stream of \"\(song.title)\" dropped at \(formatTime(at)) (\(streamQuality?.rawValue ?? "?") quality)\(reason.map { ": " + $0 } ?? ""); picked up again (\(recoveries) of 3)")
    }

    // MARK: Every half second

    private func tick() {
        guard let item = av.currentItem, let song = current else { return }
        // While a seek is on its way, the player still reports the old place: keep showing the new one.
        if let target = seekTarget { position = target; lastTick = target; return }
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
        if delta > 0 && delta < max(2, tickInterval * 3) { playedSeconds += delta }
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
        }
        // Scrobbles follow the owner's own rule (Settings → Last.fm); by default the same as a play.
        if !scrobbled && LastFmClient.shared.scrobbleDue(playedMs: Int64(playedSeconds * 1000), lengthMs: Int64(duration * 1000)) {
            scrobbled = true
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
                av.volume = levelVolume
            } else if left < 10 {
                av.volume = levelVolume * Float(left / 10)
            }
        }
        // Where you are, for resuming: every 30 seconds (and at every pause and song change).
        if Date().timeIntervalSince(lastSaved) > 30 { save() }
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
        lastSaved = Date()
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
