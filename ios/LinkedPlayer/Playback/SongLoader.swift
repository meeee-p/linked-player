import AVFoundation
import Foundation
import UniformTypeIdentifiers

/// Gives Apple's player a song that's still loading: the player asks for bytes, and gets them from the
/// [download]'s file as they arrive. The player never sees the network, so a lost connection is only a
/// wait: it can't fail, skip or stop because of one.
/// A song the server converts as it goes has no known size, but the player wants one before it plays. It
/// gets a guess that's a little too big, and zeros after the song's real end: it takes those for the end and
/// moves on to the next song without a gap. (With less than it was promised it waits forever; tried with
/// Apple's player in Dec 2026, HISTORY.md 3.0.7.)
/// Works on [SongDownload.queue].
final class SongLoader: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    let download: SongDownload
    private let type: String
    private let guess: Int
    /// The size the player was told.
    private var promised = 0
    private var requests: [AVAssetResourceLoadingRequest] = []

    /// [suffix]: the file type (mp3, flac…). [guess]: the likely size, for when the server doesn't know it:
    /// a little too much, as the end of the song is lost with too little.
    init(_ download: SongDownload, suffix: String, guess: Int) {
        self.download = download
        self.guess = guess
        type = (UTType(filenameExtension: suffix) ?? .mp3).identifier
        super.init()
        SongDownload.queue.async { [weak self] in
            download.onChange.append { [weak self] in self?.answer() }
        }
    }

    /// The song as something to play. Keep the loader for as long as it plays (the asset doesn't).
    func asset() -> AVURLAsset {
        let asset = AVURLAsset(url: URL(string: "linkedplayer-song://song/\(UUID().uuidString)")!)
        asset.resourceLoader.setDelegate(self, queue: SongDownload.queue)
        return asset
    }

    func resourceLoader(_ loader: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource request: AVAssetResourceLoadingRequest) -> Bool {
        requests.append(request)
        answer()
        return true
    }

    func resourceLoader(_ loader: AVAssetResourceLoader, didCancel request: AVAssetResourceLoadingRequest) {
        requests.removeAll { $0 === request }
    }

    /// Gives every request what's here. The newest one that's still short says where to load next.
    private func answer() {
        var short: Int? = nil
        for request in requests.reversed() {
            if let why = download.failure {
                request.finishLoading(with: NSError(domain: "LinkedPlayer", code: 1, userInfo: [NSLocalizedDescriptionKey: why]))
                requests.removeAll { $0 === request }
                continue
            }
            // Nothing from the server yet: the size isn't known, or that there is none.
            if download.total == nil && download.have.isEmpty { short = short ?? 0; continue }
            if let info = request.contentInformationRequest {
                promised = download.total ?? max(guess, download.have.count + 1)
                info.contentType = type
                info.contentLength = Int64(promised)
                info.isByteRangeAccessSupported = true
            }
            guard let data = request.dataRequest else { finish(request); continue }
            let end = data.requestsAllDataToEndOfResource ? promised : min(promised, Int(data.requestedOffset) + data.requestedLength)
            var at = Int(data.currentOffset)
            while at < end, let bytes = download.read(at, max: min(256 << 10, end - at)), !bytes.isEmpty {
                data.respond(with: bytes)
                at += bytes.count
            }
            if let total = download.total, at >= total, at < end {
                data.respond(with: Data(count: end - at)) // the zeros
                at = end
            }
            if at >= end { finish(request) } else { short = short ?? at }
        }
        if let short { download.want(short) }
    }

    private func finish(_ request: AVAssetResourceLoadingRequest) {
        request.finishLoading()
        requests.removeAll { $0 === request }
    }
}
