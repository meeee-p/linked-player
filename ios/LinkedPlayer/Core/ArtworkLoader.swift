import UIKit

/// Album covers: from the server (cached on disk by URLCache) or from the iPhone's music library.
@MainActor
final class ArtworkLoader {
    static let shared = ArtworkLoader()
    private let cache = NSCache<NSString, UIImage>()
    private let session: URLSession

    private init() {
        cache.countLimit = 300
        let config = URLSessionConfiguration.default
        config.urlCache = URLCache(memoryCapacity: 32 << 20, diskCapacity: 300 << 20, diskPath: "covers")
        config.requestCachePolicy = .returnCacheDataElseLoad
        session = URLSession(configuration: config)
    }

    func cached(_ song: Song, size: Int) -> UIImage? { cache.object(forKey: key(song, size)) }

    private func key(_ song: Song, _ size: Int) -> NSString {
        let bucket = size > 300 ? "big" : "small"
        return "\(song.coverArt ?? song.albumId):\(bucket)" as NSString
    }

    func image(for song: Song, size: Int) async -> UIImage? {
        let k = key(song, size)
        if let hit = cache.object(forKey: k) { return hit }
        var image: UIImage? = nil
        if song.isDevice {
            image = DeviceLibrary.artwork(song, size: CGFloat(size))
        }
        if image == nil, let url = AppModel.shared.coverURL(song, size: size > 300 ? 600 : 300) {
            if let (data, _) = try? await session.data(from: url) {
                image = UIImage(data: data)
                // An error text instead of a picture: don't keep it, so the cover is asked for again.
                if image == nil { session.configuration.urlCache?.removeCachedResponse(for: URLRequest(url: url)) }
            }
        }
        if let image { cache.setObject(image, forKey: k) }
        return image
    }

    /// A playlist's own picture, if it has one.
    func own(_ playlist: Playlist) -> UIImage? {
        guard let data = playlist.art else { return nil }
        let k = "\(playlist.id):\(data.hashValue)" as NSString
        if let hit = cache.object(forKey: k) { return hit }
        let image = UIImage(data: data)
        if let image { cache.setObject(image, forKey: k) }
        return image
    }
}
