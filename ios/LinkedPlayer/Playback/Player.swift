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
/// Server songs come from [StreamCache], never from the network by Apple's player itself: that one stops
/// for good at a lost connection, or at the end of a song the server just converted (3.0.7).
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
    /// Where the song that's loading starts from (see [load]).
    private var resumeAt: Double? = nil
    /// How often the playing song was picked up again, and the last item that was given up for that.
    private var recoveries = 0
    private var recovered: AVPlayerItem? = nil
    private var startingSong: String? = nil
    private var startingAt = Date()
    private var waitingSince: Date? = nil
    private var statusObserver: NSKeyValueObservation?
    /// Looks after the music while it's meant to play (see [keepWatch]).
    private var guardian: Task<Void, Never>?
    private let awake = StayAwake()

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
    private var playingItem: AVPlayerItem? = nil
    private var nextItem: AVPlayerItem? = nil
    private var nextItemIndex: Int? = nil
    private var nextItemSongId: String? = nil
    private var nextResolved: Resolved? = nil
    private var saveTask: Task<Void, Never>?
    private var artworkFor: String? = nil
    /// Songs that couldn't play, one after another: after [maxFailed] it stops (the server is likely
    /// down) instead of running through the whole queue.
    private var failedInARow = 0
    private static let maxFailed = 5
    /// Playing when a call (or another app) interrupted: only then the music goes on after it.
    private var playingBeforeInterruption = false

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
                    self.awake.on = self.isPlaying && status == .waitingToPlayAtSpecifiedRate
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
        StreamCache.onEnd = { [weak self] song in
            guard let self, song === self.currentResolved?.incoming, song.done else { return }
            self.source = .saved
            self.buffered = self.duration
        }
        // A song that fails partway through: picked up again where it was.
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
        // Headphones unplugged or out of reach: iOS stops the sound, the buttons follow.
        NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] note in
            let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap { AVAudioSession.RouteChangeReason(rawValue: $0) }
            guard reason == .oldDeviceUnavailable else { return }
            MainActor.assumeIsolated { if self?.isPlaying == true { self?.pause() } }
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
        load(play: true, at: seconds)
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
        // Nothing loaded, or it failed to load: try (again).
        if av.currentItem == nil || av.currentItem?.status == .failed { load(play: true); return }
        startPlaying()
        updateNowPlaying()
    }

    private func startPlaying() {
        // A sleep timer that ran out while the music was paused is over: it must not stop it now.
        if let at = sleepAt, at.timeIntervalSinceNow <= 0 { sleepAt = nil; av.volume = levelVolume }
        activateSession()
        isPlaying = true
        av.play()
        keepWatch()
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
            av.advanceToNextItem()
            startPlaying()
            return
        }
        index = target
        load(play: true)
    }

    /// The song is over: on to the next one, or stay on it, ready to play again, when it was the last.
    private func goOn() {
        let more = nextIndex
        if let more { index = more }
        load(play: isPlaying && more != nil)
    }

    /// The song can't play: on to the next one (also with Repeat One), or stop when it was the last.
    private func skipFailed() {
        if index + 1 < queue.count || repeatMode == .all { next() } else { pause() }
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
        // The server converts the song as it goes, and isn't there yet.
        if let i = currentResolved?.incoming, i.converting, !i.done, t > i.part * duration { model.showSnack("Jumps there once the song has loaded") }
        av.currentItem?.cancelPendingSeeks()
        seekTarget = t
        position = t
        lastTick = t
        // A song that's still coming in: a little leeway lets the player start from the nearest point it
        // can reach quickly, instead of fetching and decoding its way to the exact sample.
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
        cancelSleep() // also brings the volume back if the last timer was fading out
        sleepAt = Date().addingTimeInterval(Double(minutes) * 60)
    }

    func sleepAtEndOfThisSong() {
        cancelSleep()
        sleepAtEndOfSong = true
    }

    /// Stops after the playing song's linked group (as :core's `LinkedStart.stopsAfter`).
    func sleepAtEndOfThisGroup(_ songIds: [String]) {
        cancelSleep()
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

    /// What actually plays for a song: which copy it is, where from, at what quality, and its file (or
    /// the song as it comes in).
    private struct Resolved {
        let from: Song
        let source: SongSource
        let quality: StreamQuality?
        var url: URL? = nil
        var incoming: StreamCache.Incoming? = nil
    }

    /// An iPhone song plays from the iPhone, unless the server has a better (lossless) copy and
    /// "Play the better copy" is on; a server song plays from the cache, else streams. [fallback]:
    /// the first try failed, so use the safe choice (the iPhone's file, or MP3 320).
    private func resolve(_ song: Song, fallback: Bool) -> Resolved? {
        if song.isDevice {
            if !fallback, let server = model.betterServerCopy(song), let r = stream(server, fallback: false) { return r }
            guard let a = song.assetURL, let u = URL(string: a) else { return nil }
            return Resolved(from: song, source: .device, quality: nil, url: u)
        }
        return stream(song, fallback: fallback)
    }

    private func stream(_ song: Song, fallback: Bool) -> Resolved? {
        let q: StreamQuality = fallback ? .high : model.currentQuality
        if let saved = StreamCache.cached(song, q) { return Resolved(from: song, source: .saved, quality: q, url: saved) }
        guard let i = StreamCache.stream(song, q) else { return nil }
        return Resolved(from: song, source: .streaming, quality: q, incoming: i)
    }

    private func makeItem(_ song: Song, fallback: Bool = false) -> (AVPlayerItem, Resolved)? {
        guard let r = resolve(song, fallback: fallback), let asset = r.incoming?.loader.asset() ?? r.url.map({ AVURLAsset(url: $0) }) else { return nil }
        return (AVPlayerItem(asset: asset), r)
    }

    /// The song that plays after this one (the same song again with Repeat One).
    private var nextIndex: Int? {
        if repeatMode == .one { return queue.isEmpty ? nil : index }
        if index + 1 < queue.count { return index + 1 }
        return repeatMode == .all && !queue.isEmpty ? 0 : nil
    }

    /// Puts the current song (and the next behind it) into the player, to start [at] seconds in.
    private func load(play: Bool, at start: Double = 0) {
        guard let song = current else { return }
        resumeAt = start > 1 ? start : nil
        clearNext()
        if !play { av.pause() } // at the end of the queue the player is still going: the next thing put in would start
        av.removeAllItems()
        itemObservers = []
        let fallback = triedFallback.contains(song.id)
        guard let made = makeItem(song, fallback: fallback) else {
            model.showSnack("Can't play \(song.title): no server connected")
            isPlaying = false
            position = 0
            duration = song.duration
            updateNowPlaying()
            return
        }
        let (item, r) = made
        watch(item, song: song)
        currentResolved = r
        playingItem = item
        av.insert(item, after: nil)
        queueNext(after: item)
        startedSong(song)
        if play { startPlaying() } else { isPlaying = false }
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
        loadAhead()
    }

    /// The playing song comes in first, then the next two, so they start at once and a connection that
    /// goes away for a while isn't heard.
    private func loadAhead() {
        let ahead = upNext.prefix(2).filter { !$0.isDevice && $0.id != nextItemSongId }
            .map { resolve($0, fallback: triedFallback.contains($0.id))?.incoming }
        StreamCache.load(([currentResolved?.incoming, nextResolved?.incoming] + ahead).compactMap { $0 })
    }

    private func clearNext() {
        nextItem = nil
        nextItemIndex = nil
        nextItemSongId = nil
        nextResolved = nil
    }

    /// Songs that start and songs that can't: one that can't be played (an original file iPhones can't
    /// play) plays as MP3 instead, else it's skipped.
    private func watch(_ item: AVPlayerItem, song: Song) {
        let obs = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            let status = item.status
            guard status != .unknown else { return }
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    guard let self else { return }
                    if status == .failed { self.failed(item, song); return }
                    guard item === self.playingItem else { return }
                    self.failedInARow = 0
                    guard let t = self.resumeAt else { return }
                    self.resumeAt = nil
                    self.seek(to: t)
                }
            }
        }
        itemObservers.append(obs)
    }

    private func failed(_ item: AVPlayerItem, _ song: Song) {
        let isNext = item === nextItem
        guard isNext || item === playingItem else { return }
        // It had been playing: the file is fine. Carry on.
        if !isNext, playedPosition() > 3 { recover(song, reason: item.error?.localizedDescription); return }
        DebugLog.warn("player", "\"\(song.title)\" couldn't play: \(item.error?.localizedDescription ?? "unknown error")")
        let again = triedFallback.insert(song.id).inserted
        if isNext {
            av.remove(item)
            clearNext()
            // When its MP3 can't play either, it gets one more chance in its turn, and is skipped then.
            if again { rebuildNext() }
        } else if again {
            load(play: isPlaying, at: resumeAt ?? 0)
        } else {
            failedInARow += 1
            if failedInARow >= Self.maxFailed {
                failedInARow = 0
                DebugLog.error("player", "Stopped: \(Self.maxFailed) songs in a row couldn't play")
                model.showSnack("Stopped: these songs can't be played right now")
                pause()
            } else {
                model.showSnack("Couldn't play \(song.title)")
                if isPlaying { skipFailed() }
            }
        }
    }

    /// A song played to its end. Moving on to the next one is done by AVQueuePlayer itself (no
    /// gap, nothing reloaded) and noticed in [currentItemChanged]; here only the sleep timer and
    /// a missing next song need handling.
    private func itemEnded(_ item: AVPlayerItem?) {
        guard let item, item === playingItem else { return }
        if sleepAtEndOfSong || (sleepAtEndOfGroup.map(groupEndsHere) ?? false) {
            sleepAtEndOfSong = false
            sleepAtEndOfGroup = nil
            av.pause()
            isPlaying = false
            updateNowPlaying()
            save()
        }
        // Nothing behind it: the end of the queue, or the next song wouldn't load earlier.
        if nextItem == nil {
            DispatchQueue.main.async { MainActor.assumeIsolated { if item === self.playingItem { self.goOn() } } }
        }
    }

    private func currentItemChanged() {
        guard let now = av.currentItem, let next = nextItem, now === next, let n = nextItemIndex,
              queue.indices.contains(n) else { return }
        index = n
        currentResolved = nextResolved
        playingItem = now
        if now.status == .readyToPlay { failedInARow = 0 } // else [watch] hears of it
        itemObservers.removeFirst(max(0, itemObservers.count - 1))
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
        recoveries = 0
        seekTarget = nil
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
        loadAhead()
    }

    /// Where the playing song is now (the player's own clock, else the last tick).
    private func playedPosition() -> Double { max(clock.seconds, position) }

    /// What Apple's player itself plays, and where in it: [index] and [position] follow a moment later.
    var clock: (index: Int, seconds: Double) {
        let movedOn = nextItem != nil && av.currentItem === nextItem
        let t = av.currentTime().seconds
        return (movedOn ? nextItemIndex ?? index : index, t.isFinite ? t : 0)
    }

    /// The playing song failed or stood still partway through: load it again and go on from a couple of
    /// seconds before. It still counts as one play (scrobble, History). After three times in the same song, it moves on.
    private func recover(_ song: Song, reason: String?) {
        // The same failure can be reported twice (the item fails and says it couldn't reach the end).
        guard current?.id == song.id, recovered !== playingItem else { return }
        recovered = playingItem
        recoveries += 1
        let at = max(0, playedPosition() - 2)
        guard recoveries <= 3 else {
            model.showSnack("Couldn't keep playing \(song.title)")
            DebugLog.error("player", "Gave up on \"\(song.title)\" at \(formatTime(at)) after 3 tries")
            skipFailed()
            return
        }
        DebugLog.warn("player", "\"\(song.title)\" stopped at \(formatTime(at)) (\(streamQuality?.rawValue ?? "iPhone file"))\(reason.map { ": " + $0 } ?? ""); picked up again (\(recoveries) of 3)")
        reload(at: at)
    }

    /// Loads the playing song again, to go on at [at] as the same play.
    private func reload(at: Double) {
        let keep = (startedAt, playedSeconds, counted, scrobbled, inHistory, nowPlayingSent, recoveries)
        load(play: isPlaying, at: at)
        (startedAt, playedSeconds, counted, scrobbled, inHistory, nowPlayingSent, recoveries) = keep
        position = at
        lastTick = at
    }

    // MARK: When the music stands still

    /// Looks every 2 seconds whether music that should be playing is. Nothing else would notice when it
    /// isn't: the player's ticks stop with the music, and Apple's player can wait forever without a word.
    private func keepWatch() {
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

    /// What Apple's player itself says about it, for the debug log and the playing test.
    var inside: String {
        "\(av.reasonForWaitingToPlay?.rawValue ?? "no reason"), rate \(av.rate), at \(String(format: "%.1f", av.currentTime().seconds)), "
            + "error \(av.currentItem?.error?.localizedDescription ?? "none")"
    }

    /// The music hasn't moved for [seconds].
    private func stoodStill(for seconds: Double, told: inout Bool) {
        guard let song = current, seconds >= 2 else { return }
        if av.currentItem == nil { // it ran out of songs without a word
            DebugLog.warn("player", "Nothing was playing after \"\(song.title)\"")
            goOn()
            return
        }
        if av.timeControlStatus == .paused { // a phone call, or another app has the sound: the button follows
            DebugLog.info("player", "Paused by the iPhone")
            isPlaying = false
            updateNowPlaying()
            return
        }
        // Is there something to play? Apple's player may hold out for more when the song comes in slowly.
        let loaded = av.currentItem?.loadedTimeRanges.last?.timeRangeValue.end.seconds ?? 0
        let coming = currentResolved?.incoming.map { !$0.done } ?? false
        if coming, loaded < (seekTarget ?? position) + 5 || seconds < 45 {
            if song.isDevice, seconds >= 5 { // the iPhone has a copy of its own
                DebugLog.warn("player", "The server's copy of \"\(song.title)\" doesn't come; playing the iPhone's")
                triedFallback.insert(song.id)
                reload(at: position)
            } else if seconds >= 600 {
                DebugLog.error("player", "Stopped: nothing came from the server for 10 minutes")
                model.showSnack("Stopped: your server can't be reached")
                pause()
            } else if seconds >= 6, !told {
                told = true
                DebugLog.warn("player", "Waiting for the server at \(formatTime(position)) of \"\(song.title)\"")
                model.showSnack("Waiting for your server. The music goes on by itself.")
            }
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

    // MARK: Every half second

    private func tick() {
        guard let item = av.currentItem, let song = current else { return }
        // While a seek is on its way, the player still reports the old place: keep showing the new one.
        if let target = seekTarget { position = target; lastTick = target; return }
        let t = av.currentTime().seconds
        if t.isFinite { position = t }
        // While a converted song comes in, its player only knows a guess ([SongLoader]): the library knows better.
        let guessed = currentResolved?.incoming.map { $0.quality != .original } ?? false
        let d = item.duration.seconds
        duration = d.isFinite && d > 0 && !(guessed && song.duration > 0) ? d : song.duration
        if let i = currentResolved?.incoming { buffered = i.part * duration }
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
        checkSleep()
        // Where you are, for resuming: every 30 seconds (and at every pause and song change).
        if Date().timeIntervalSince(lastSaved) > 30 { save() }
    }

    /// The sleep timer, fading out over its last 10 seconds.
    private func checkSleep() {
        guard let at = sleepAt else { return }
        let left = at.timeIntervalSinceNow
        if left <= 0 {
            sleepAt = nil
            pause()
            av.volume = levelVolume
        } else if left < 10 {
            av.volume = levelVolume * Float(left / 10)
        }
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
            playingBeforeInterruption = isPlaying
            isPlaying = false
            updateNowPlaying()
        } else if playingBeforeInterruption, let opts = info?[AVAudioSessionInterruptionOptionKey] as? UInt,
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
        /// The queue before it was shuffled, for turning shuffle off.
        var original: [String]?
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
        let saved = Saved(ids: queue.map(\.id), index: index, position: position, repeatMode: repeatMode, shuffle: shuffle, playlistId: playlistId,
                          original: unshuffled?.map(\.id))
        Files.save(saved, "queue.json")
    }

    /// Restores the last queue, paused, when the app starts (once the library is loaded).
    func restore() {
        guard !restored, queue.isEmpty else { return }
        restored = true
        guard let saved = Files.load(Saved.self, "queue.json"), !saved.ids.isEmpty else { return }
        let found = saved.ids.map { model.song($0) }
        let songs = found.compactMap { $0 }
        guard !songs.isEmpty else { return }
        // Songs that are gone shift the rest: find the saved song's place again. Its position only
        // counts for that song.
        let spot = SavedPlace.shared.resumeAt(kept: found.map { KotlinBoolean(bool: $0 != nil) }, index: Int32(max(0, saved.index)))
        queue = songs
        index = Int(spot.index)
        unshuffled = saved.original?.compactMap { model.song($0) }
        repeatMode = saved.repeatMode
        shuffle = saved.shuffle
        playlistId = saved.playlistId
        load(play: false)
        if spot.same && saved.position > 0 { seek(to: saved.position) }
    }
}
