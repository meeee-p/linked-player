import AVFoundation

/// Where the playing song comes from, for the pill in Now Playing.
enum SongSource { case device, streaming, saved }

/// What actually plays for a song: which copy it is, where from, at what quality (nil for the iPhone's own),
/// and its file (or the song as it comes in).
struct SongCopy {
    let song: Song
    let source: SongSource
    var quality: StreamQuality? = nil
    var file: URL? = nil
    var incoming: StreamCache.Incoming? = nil

    /// An iPhone song plays from the iPhone, unless the server has a better (lossless) copy and
    /// "Play the better copy" is on; a server song plays from the cache, else streams. [safe]:
    /// the first try failed, so use the safe choice (the iPhone's file, or MP3 320).
    @MainActor
    static func find(_ song: Song, safe: Bool) -> SongCopy? {
        if song.isDevice {
            if !safe, let better = AppModel.shared.library.betterServerCopy(song), let copy = onServer(better, safe: false) { return copy }
            return song.assetURL.flatMap { URL(string: $0) }.map { SongCopy(song: song, source: .device, file: $0) }
        }
        return onServer(song, safe: safe)
    }

    @MainActor
    private static func onServer(_ song: Song, safe: Bool) -> SongCopy? {
        let quality = safe ? .high : AppModel.shared.settings.quality
        if let file = StreamCache.cached(song, quality) { return SongCopy(song: song, source: .saved, quality: quality, file: file) }
        return StreamCache.stream(song, quality).map { SongCopy(song: song, source: .streaming, quality: quality, incoming: $0) }
    }
}

/// A song of the queue, put into Apple's player.
@MainActor
final class SongItem {
    let song: Song
    /// Its place in the queue.
    var index: Int
    let copy: SongCopy
    let item: AVPlayerItem
    private var status: NSKeyValueObservation?

    /// Nil when there's nothing to play it from (a server song, without a server). [changed]: it's ready to
    /// play, or it failed.
    init?(_ song: Song, at index: Int, safe: Bool, changed: @escaping (SongItem) -> Void) {
        guard let copy = SongCopy.find(song, safe: safe), let asset = copy.incoming?.loader.asset() ?? copy.file.map({ AVURLAsset(url: $0) }) else { return nil }
        self.song = song
        self.index = index
        self.copy = copy
        item = AVPlayerItem(asset: asset)
        status = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            guard item.status != .unknown else { return }
            DispatchQueue.main.async { MainActor.assumeIsolated { if let self { changed(self) } } }
        }
    }
}
