import AVFoundation
import Foundation
import LinkedCore
import Observation
import UIKit

/// When the music stops by itself.
enum SleepTimer: Equatable {
    case off, at(Date), endOfSong
    /// After the last song of a linked group (these songs) in the queue.
    case endOfGroup([String])
}

/// The player: plays the [PlayQueue] on AVQueuePlayer. The next song is always loaded behind the current
/// one, so songs follow each other without a gap. Also here: the sleep timer, the A–B loop, volume leveling
/// and picking up where you left off. Looking after music that stops: PlayerWatch.swift.
/// Server songs come from [StreamCache], never from the network by Apple's player itself: that one stops
/// for good at a lost connection, or at the end of a song the server just converted (3.0.7).
@Observable
@MainActor
final class Player {
    static let shared = Player()

    private(set) var queue = PlayQueue()
    var current: Song? { queue.current }
    private(set) var isPlaying = false
    private(set) var position = 0.0
    private(set) var duration = 0.0
    /// How far the song has come in, in seconds.
    private(set) var buffered = 0.0
    private(set) var source: SongSource = .streaming
    private(set) var sleep: SleepTimer = .off
    private(set) var loopA: Double?
    private(set) var loopB: Double?
    var toolOn: Bool { sleep != .off || loopA != nil }

    /// "Play from Here" in a song's menu: the next `play` starts right at the song, even in the
    /// middle of a linked group (set just before the row's own action runs).
    @ObservationIgnored var fromHereOnce = false

    // MARK: Inside

    @ObservationIgnored let av = AVQueuePlayer()
    /// The song in Apple's player, and the one behind it: it moves on to that one by itself, without a gap.
    private(set) var playing: SongItem?
    @ObservationIgnored private(set) var behind: SongItem?
    /// Songs that failed once: they get the safe choice from then on (see [SongCopy.find]).
    @ObservationIgnored var playSafe = Set<String>()
    /// How often the playing song was picked up again, and the last item that was given up for that.
    @ObservationIgnored var recoveries = 0
    @ObservationIgnored var recovered: AVPlayerItem?
    /// Songs that couldn't play, one after another.
    @ObservationIgnored var failedInARow = 0
    /// Looks after the music while it's meant to play (see [keepWatch]).
    @ObservationIgnored var guardian: Task<Void, Never>?
    @ObservationIgnored let awake = StayAwake()

    @ObservationIgnored private var tracker = PlayTracker()
    @ObservationIgnored private let lockScreen = LockScreen()
    /// The volume leveling gives the playing song (0–1); the sleep timer fades out from here.
    @ObservationIgnored private var levelVolume: Float = 1
    /// Where the song that's loading starts from.
    @ObservationIgnored private(set) var resumeAt: Double?
    /// A seek on its way: the bar shows where you went until the player gets there.
    @ObservationIgnored private(set) var seekTarget: Double?
    /// Playing when a call (or another app) interrupted: only then the music goes on after it.
    @ObservationIgnored private var playingBeforeInterruption = false
    @ObservationIgnored private var observers: [NSKeyValueObservation] = []
    @ObservationIgnored private var ticks: Any?
    @ObservationIgnored private var saving: Task<Void, Never>?
    @ObservationIgnored private var lastSaved = Date.distantPast
    // For the debug log: how long a song took to start, and how long the music waited for data.
    @ObservationIgnored private var starting: (song: String, since: Date)?
    @ObservationIgnored private var waitingSince: Date?

    private var library: Library { AppModel.shared.library }
    private var lists: UserLists { AppModel.shared.lists }

    private init() {
        av.actionAtItemEnd = .advance
        av.automaticallyWaitsToMinimizeStalling = true
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
        lockScreen.setUpButtons(self)
        tick(every: 0.5)
        listen()
    }

    private func listen() {
        observers.append(av.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            let status = player.timeControlStatus
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.statusChanged(status) } }
        })
        // The player moved on to the item behind the playing one: that's the next song starting.
        observers.append(av.observe(\.currentItem, options: [.new]) { [weak self] _, _ in
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.movedOn() } }
        })
        StreamCache.onEnd = { [weak self] song in
            guard let self, song === self.playing?.copy.incoming, song.done else { return }
            self.source = .saved
            self.buffered = self.duration
        }

        func on(_ name: Notification.Name, _ action: @escaping @MainActor (Player, Notification) -> Void) {
            NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] note in
                MainActor.assumeIsolated { if let self { action(self, note) } }
            }
        }
        on(UIApplication.didEnterBackgroundNotification) { player, _ in player.tick(every: 2) }
        on(UIApplication.willEnterForegroundNotification) { player, _ in player.tick(every: 0.5) }
        on(AVPlayerItem.didPlayToEndTimeNotification) { player, note in player.ended(note.object as? AVPlayerItem) }
        on(AVPlayerItem.failedToPlayToEndTimeNotification) { player, note in
            guard let item = note.object as? AVPlayerItem, item === player.av.currentItem, let song = player.current else { return }
            player.recover(song, reason: (note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error)?.localizedDescription)
        }
        on(AVAudioSession.interruptionNotification) { player, note in player.interrupted(note.userInfo) }
        // Headphones unplugged or out of reach: iOS stops the sound, the buttons follow.
        on(AVAudioSession.routeChangeNotification) { player, note in
            let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap { AVAudioSession.RouteChangeReason(rawValue: $0) }
            if reason == .oldDeviceUnavailable, player.isPlaying { player.pause() }
        }
    }

    private func statusChanged(_ status: AVPlayer.TimeControlStatus) {
        awake.on = isPlaying && status == .waitingToPlayAtSpecifiedRate
        if status == .playing {
            if let (song, since) = starting {
                DebugLog.info("player", "Playing \(song), started in \(Int(Date().timeIntervalSince(since) * 1000)) ms")
                starting = nil
            }
            if let since = waitingSince, Date().timeIntervalSince(since) >= 0.5 {
                DebugLog.warn("player", "Waited \(String(format: "%.1f", Date().timeIntervalSince(since))) s for data at \(formatTime(position)) of \"\(current?.title ?? "?")\"")
            }
            waitingSince = nil
        } else if status == .waitingToPlayAtSpecifiedRate, starting == nil, position > 1, waitingSince == nil {
            waitingSince = Date()
        }
    }

    private func interrupted(_ info: [AnyHashable: Any]?) {
        guard let raw = info?[AVAudioSessionInterruptionTypeKey] as? UInt, let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
        if type == .began {
            playingBeforeInterruption = isPlaying
            stopped()
        } else if playingBeforeInterruption, let options = info?[AVAudioSessionInterruptionOptionKey] as? UInt,
                  AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume) {
            resume()
        }
    }

    // MARK: Starting playback

    /// Offline: only what can play now. Nil (and a word about it) when nothing's left.
    private func playable(_ all: [Song]) -> [Song]? {
        let songs = library.playable(all)
        if songs.isEmpty, !all.isEmpty { Snack.show("Offline: none of these songs are on this iPhone.") }
        return songs.isEmpty ? nil : songs
    }

    /// Plays [songs] from [startAt]. [playlistId]: the playlist they came from (its links count when shuffling).
    func play(_ all: [Song], startAt: Int = 0, playlistId: String? = nil) {
        guard var songs = playable(all) else { return }
        let wanted = all.indices.contains(startAt) ? all[startAt].id : nil
        var start = songs.firstIndex { $0.id == wanted } ?? 0
        // A linked group always plays from its first song (as on Android), unless "Play from Here".
        if !fromHereOnce { (songs, start) = lists.fromTheTop(songs, start: start, playlistId: playlistId) }
        fromHereOnce = false
        begin(PlayQueue(songs, from: start, playlistId: playlistId, repeatMode: queue.repeatMode))
    }

    /// Shuffles [songs] keeping linked songs together (smart: artists spread out) and plays them.
    func shufflePlay(_ all: [Song], smart: Bool? = nil, playlistId: String? = nil) {
        guard let songs = playable(all) else { return }
        let settings = AppModel.shared.settings
        if let smart { settings.smartShuffle = smart }
        let smart = settings.smartShuffle
        begin(PlayQueue(lists.shuffled(songs, smart: smart, playlistId: playlistId), playlistId: playlistId, repeatMode: queue.repeatMode,
                        shuffle: smart ? .smart : .shuffle, unshuffled: songs))
    }

    /// Plays something else. Songs still in the Queue stay in it.
    private func begin(_ new: PlayQueue) {
        let old = queue
        queue = new
        queue.keepQueue(of: old, group: group(at: queue.index))
        load(play: true)
    }

    /// The linked group of the queue's song at [i] (its playlist's own links first), or nothing.
    private func group(at i: Int) -> [String] {
        guard queue.songs.indices.contains(i) else { return [] }
        return lists.group(of: queue.songs[i].id, playlistId: queue.playlistId)?.songIds ?? []
    }

    func playNext(_ all: [Song]) {
        enqueue(all, next: true) { $0 == 1 ? "Playing next" : "\($0) songs playing next" }
    }

    func addToQueue(_ all: [Song]) {
        enqueue(all, next: false) { $0 == 1 ? "Added to queue" : "Added \($0) songs to queue" }
    }

    private func enqueue(_ all: [Song], next: Bool, told: (Int) -> String) {
        let songs = library.playable(all)
        guard !songs.isEmpty else { return }
        if queue.isEmpty { play(songs); return }
        movedOn() // the linked group is the one of the song that plays now
        let linked = group(at: queue.index)
        change { $0.add(songs, next: next, group: linked) }
        Snack.show(told(songs.count))
    }

    /// Plays a song again from History: it goes right after the playing one and starts, and the
    /// rest of the queue stays (as on Android).
    func playFromHistory(_ song: Song) {
        if queue.isEmpty { play([song]); return }
        queue.insertAgain(song)
        jump(to: queue.index + 1)
    }

    /// Plays the queue's song at [i], from [seconds] in.
    func jump(to i: Int, at seconds: Double = 0) {
        guard queue.songs.indices.contains(i) else { return }
        if i == queue.index { seek(to: seconds); return }
        queue.go(to: i, group: group(at: i))
        load(play: true, at: seconds)
    }

    // MARK: Changing the queue

    /// Changes the queue around the playing song.
    private func change(_ f: (inout PlayQueue) -> Void) {
        movedOn() // the player may have a moment ago
        f(&queue)
        loadNext()
        saveSoon()
    }

    // What's picked in Up Next is a place in the whole queue before anything else: [change] may notice that
    // the first of those songs has just started.
    func removeFromUpNext(_ offsets: IndexSet) {
        let first = queue.index + 1
        change { $0.remove(IndexSet(offsets.map { $0 + first })) }
    }

    /// Drops the song at [song] in Up Next's row [row] (counted without it; :core's `HandQueue` says what the rows are).
    func moveInUpNext(_ song: Int, toRow row: Int) {
        let first = queue.index + 1
        let parts = queue.parts
        let at = HandQueue.shared.landing(parts: HandQueue.Parts(lead: Int32(parts.lead), queued: Int32(parts.queued)), song: Int32(song), row: Int32(row))
        change { $0.move(song + first, to: Int(at.to) + first, byHand: at.byHand) }
    }

    /// Empties the Queue; Continue Playing stays.
    func clearQueue() {
        change { $0.clearQueue() }
        Haptics.tap()
        Snack.show("Queue cleared")
    }

    /// Links the Up Next songs at [picked] (in the order picked) everywhere and gathers them in
    /// the queue right after the first one picked (as on Android).
    func linkInUpNext(_ picked: [Int]) {
        let (upNext, first) = (queue.upNext, queue.index + 1)
        let picked = picked.filter(upNext.indices.contains).unique()
        guard picked.count >= 2 else { Snack.show("Select at least 2 songs to link"); return }
        lists.link(picked.map { upNext[$0].id })
        change { $0.gather(picked.map { $0 + first }) }
    }

    func cycleRepeat() {
        let next: [RepeatMode: RepeatMode] = [.off: .all, .all: .one, .one: .off]
        change { $0.repeatMode = next[$0.repeatMode] ?? .off }
        Haptics.tap()
    }

    /// Up Next's shuffle: reshuffles Continue Playing after the playing song, or puts it back in its order.
    func setShuffle(_ mode: QueueShuffle) {
        movedOn() // the linked group is the one of the song that plays now
        let playlist = queue.playlistId
        let linked = group(at: queue.index)
        change { $0.setShuffle(mode, group: linked) { lists.shuffled($0, smart: mode == .smart, playlistId: playlist) } }
        if mode != .off { AppModel.shared.settings.smartShuffle = mode == .smart }
        Haptics.tap()
    }

    // MARK: Controls

    func toggle() { isPlaying ? pause() : resume() }

    func resume() {
        guard current != nil else { return }
        // Nothing loaded, or it failed to load: try (again).
        if av.currentItem == nil || av.currentItem?.status == .failed { load(play: true); return }
        startPlaying()
        lockScreen.show(self)
    }

    private func startPlaying() {
        // A sleep timer that ran out while the music was paused is over: it must not stop it now.
        if case .at(let at) = sleep, at <= Date() { setSleep(.off) }
        try? AVAudioSession.sharedInstance().setActive(true)
        isPlaying = true
        av.play()
        keepWatch()
    }

    func pause() {
        av.pause()
        stopped()
        save()
    }

    /// The music isn't playing any more (iOS may have stopped it itself): the buttons follow.
    func stopped() {
        isPlaying = false
        lockScreen.show(self)
    }

    func next() {
        guard let i = queue.following else { return }
        // The next song is already loaded behind this one: just move on to it.
        if behind?.index == i, i != queue.index {
            av.advanceToNextItem()
            startPlaying()
            return
        }
        queue.goOn(to: i)
        load(play: true)
    }

    /// The song is over: on to the next one, or stay on it, ready to play again, when it was the last.
    func goOn() {
        let next = queue.nextIndex
        if let next { queue.goOn(to: next) }
        load(play: isPlaying && next != nil)
    }

    /// Back to the start of the song, or the previous song in its first 3 seconds.
    func previous() {
        if position > 3 || queue.index == 0 { seek(to: 0) } else { jump(to: queue.index - 1) }
    }

    func seek(to seconds: Double) {
        let to = max(0, seconds)
        // The server converts the song as it goes, and isn't there yet.
        if let i = playing?.copy.incoming, i.converting, !i.done, to > i.part * duration { Snack.show("Jumps there once the song has loaded") }
        av.currentItem?.cancelPendingSeeks()
        seekTarget = to
        position = to
        // A song that's still coming in: a little leeway lets the player start from the nearest point it
        // can reach quickly, instead of fetching and decoding its way to the exact sample.
        let leeway = source == .streaming ? CMTime(seconds: 0.3, preferredTimescale: 600) : .zero
        av.seek(to: CMTime(seconds: to, preferredTimescale: 600), toleranceBefore: leeway, toleranceAfter: leeway) { [weak self] _ in
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    guard let self, self.seekTarget == to else { return }
                    self.seekTarget = nil
                    let now = self.av.currentTime().seconds
                    if now.isFinite { self.position = now }
                    self.tracker.jumped(to: self.position)
                    self.lockScreen.show(self)
                }
            }
        }
        lockScreen.show(self)
    }

    // MARK: Sleep timer and A–B loop

    func setSleep(_ timer: SleepTimer) {
        sleep = timer
        av.volume = levelVolume // the last one may have been fading out
    }

    /// The sleep timer, fading out over its last 10 seconds.
    func checkSleep() {
        guard case .at(let at) = sleep else { return }
        let left = at.timeIntervalSinceNow
        if left <= 0 {
            pause()
            setSleep(.off)
        } else if left < 10 {
            av.volume = levelVolume * Float(left / 10)
        }
    }

    /// Whether the music stops at the end of the playing song.
    private var sleepsAfterThis: Bool {
        guard case .endOfGroup(let ids) = sleep else { return sleep == .endOfSong }
        let i = queue.index + 1
        return LinkedStart.shared.stopsAfter(current: current?.id ?? "", next: queue.songs.indices.contains(i) ? queue.songs[i].id : nil, group: ids)
    }

    func setLoopPoint() {
        if loopA == nil { loopA = position } else if loopB == nil, position > (loopA ?? 0) + 1 { loopB = position } else { clearLoop() }
        Haptics.tap()
    }

    func clearLoop() { (loopA, loopB) = (nil, nil) }

    // MARK: Loading songs into Apple's player

    /// Puts the current song (and the next behind it) into the player, to start [at] seconds in.
    func load(play: Bool, at start: Double = 0) {
        guard let song = current else { return }
        resumeAt = start > 1 ? start : nil
        behind = nil
        if !play { av.pause() } // at the end of the queue the player is still going: the next thing put in would start
        av.removeAllItems()
        playing = item(song, at: queue.index)
        if let playing {
            av.insert(playing.item, after: nil)
            started(playing)
            loadNext()
            if play { startPlaying() } else { isPlaying = false }
        } else {
            Snack.show("Can't play \(song.title): no server connected")
            isPlaying = false
            position = 0
            duration = song.duration
        }
        lockScreen.show(self)
        saveSoon()
    }

    /// Loads the playing song again, to go on at [at] as the same play.
    func reload(at: Double) {
        let keep = (tracker, recoveries)
        load(play: isPlaying, at: at)
        (tracker, recoveries) = keep
        position = at
        tracker.jumped(to: at)
    }

    private func item(_ song: Song, at index: Int) -> SongItem? {
        SongItem(song, at: index, safe: playSafe.contains(song.id)) { [weak self] item in self?.statusChanged(item) }
    }

    private func statusChanged(_ item: SongItem) {
        if item.item.status == .failed { failed(item); return }
        guard item === playing else { return }
        failedInARow = 0
        if let at = resumeAt {
            resumeAt = nil
            seek(to: at)
        }
    }

    /// Makes sure the right song is loaded behind the playing one. When it already is, it's kept (with what
    /// it has buffered), so a change of the queue can't cause a gap.
    func loadNext() {
        guard let item = playing?.item, av.items().contains(item) else { return }
        let next = queue.nextIndex
        if let next, let behind, behind.song.id == queue.songs[next].id, av.items().contains(behind.item) {
            behind.index = next
        } else {
            for other in av.items() where other !== item { av.remove(other) }
            behind = next.flatMap { self.item(queue.songs[$0], at: $0) }
            if let behind { av.insert(behind.item, after: item) }
        }
        loadAhead()
    }

    /// The song behind the playing one can't play.
    func dropNext() {
        if let behind { av.remove(behind.item) }
        behind = nil
    }

    /// The playing song comes in first, then the next two, so they start at once and a connection that
    /// goes away for a while isn't heard.
    private func loadAhead() {
        let ahead = queue.upNext.prefix(2).filter { !$0.isDevice && $0.id != behind?.song.id }
            .map { SongCopy.find($0, safe: playSafe.contains($0.id))?.incoming }
        StreamCache.load(([playing?.copy.incoming, behind?.copy.incoming] + ahead).compactMap { $0 })
    }

    /// A song played to its end. Moving on to the next one is done by AVQueuePlayer itself (no
    /// gap, nothing reloaded) and noticed in [movedOn]; here only the sleep timer and
    /// a missing next song need handling.
    private func ended(_ item: AVPlayerItem?) {
        guard let item, item === playing?.item else { return }
        if sleepsAfterThis {
            sleep = .off
            pause()
        }
        // Nothing behind it: the end of the queue, or the next song wouldn't load earlier.
        if behind == nil {
            DispatchQueue.main.async { MainActor.assumeIsolated { if item === self.playing?.item { self.goOn() } } }
        }
    }

    private func movedOn() {
        guard let next = behind, av.currentItem === next.item, queue.songs.indices.contains(next.index) else { return }
        queue.goOn(to: next.index)
        next.index = queue.index
        playing = next
        behind = nil
        if next.item.status == .readyToPlay { failedInARow = 0 } // else [statusChanged] hears of it
        started(next)
        loadNext()
        lockScreen.show(self)
        saveSoon()
    }

    private func started(_ now: SongItem) {
        tracker = PlayTracker()
        recoveries = 0
        seekTarget = nil
        position = 0
        duration = now.song.duration
        buffered = 0
        source = now.copy.source
        applyLeveling()
        clearLoop()
        // Logged once it actually plays, with how long that took.
        let from = source == .streaming ? "streaming" : source == .saved ? "saved copy" : "iPhone file"
        starting = ("\"\(now.song.title)\" (\([from, now.copy.quality?.rawValue].compactMap { $0 }.joined(separator: ", ")))", Date())
        // The iPhone's own files: find out their format for the quality badge.
        if source == .device { Task { await library.probe(now.song) } }
    }

    /// Volume leveling (Settings → Sound): the server's ReplayGain numbers for the playing song
    /// (or for its server copy, when it's the iPhone's own file), by :core's `VolumeLeveling`. The
    /// player can only turn a song down, so quiet songs play at full volume; no numbers, full volume.
    /// Set when a song starts: after a gapless change it lands a moment into the new song.
    func applyLeveling() {
        let numbers = (playing?.copy.song ?? current).flatMap(library.serverSong)
        levelVolume = Float(VolumeLeveling.shared.volumeFor(
            mode: AppModel.shared.settings.leveling,
            trackGain: numbers?.trackGain.map { KotlinDouble(value: $0) },
            albumGain: numbers?.albumGain.map { KotlinDouble(value: $0) }
        ))
        if case .at(let at) = sleep, at.timeIntervalSinceNow < 10 { return } // fading out
        av.volume = levelVolume
    }

    // MARK: As it plays

    /// Twice a second on screen, every 2 seconds in the background (nothing to draw, and waking up less
    /// often saves battery).
    private func tick(every seconds: Double) {
        if let ticks { av.removeTimeObserver(ticks) }
        ticks = av.addPeriodicTimeObserver(forInterval: CMTime(seconds: seconds, preferredTimescale: 600), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
    }

    private func tick() {
        guard let item = av.currentItem, let song = current else { return }
        // While a seek is on its way, the player still reports the old place: keep showing the new one.
        if let target = seekTarget { position = target; return }
        let now = av.currentTime().seconds
        if now.isFinite { position = now }
        // While a converted song comes in, its player only knows a guess ([SongLoader]): the library knows better.
        let incoming = playing?.copy.incoming
        let guessed = incoming.map { $0.quality != .original } ?? false
        let length = item.duration.seconds
        duration = length.isFinite && length > 0 && !(guessed && song.duration > 0) ? length : song.duration
        if let incoming { buffered = incoming.part * duration }
        tracker.look(at: position, playing: isPlaying)
        guard isPlaying else { return }
        tracker.report(song, length: duration)
        if let a = loopA, let b = loopB, position >= b { seek(to: a) }
        checkSleep()
        // Where you are, for resuming: every 30 seconds (and at every pause and song change).
        if Date().timeIntervalSince(lastSaved) > 30 { save() }
    }

    // MARK: Resume where you left off

    private static let file = "queue.json"

    private func saveSoon() {
        saving?.cancel()
        saving = Task {
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            if !Task.isCancelled { save() }
        }
    }

    private func save() {
        lastSaved = Date()
        Files.saveLater(queue.saved(at: position), Self.file)
    }

    /// Restores the last queue, paused, when the app starts (once the library is loaded).
    func restore() {
        guard queue.isEmpty, let saved = Files.load(PlayQueue.Saved.self, Self.file),
              let (queue, at) = PlayQueue.restore(saved, find: library.song) else { return }
        self.queue = queue
        load(play: false)
        if at > 0 { seek(to: at) }
    }
}
