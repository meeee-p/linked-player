import SwiftUI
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
}

/// A song's (or album's) cover, with a soft placeholder while it loads.
struct ArtworkView: View {
    let song: Song?
    var size: CGFloat
    var corner: CGFloat = 6
    @State private var image: UIImage? = nil

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: corner, style: .continuous).fill(Color.secondary.opacity(0.15))
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Image(systemName: "music.note").font(.system(size: size * 0.35)).foregroundStyle(.secondary)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
        .task(id: song?.id) {
            guard let song else { image = nil; return }
            let px = Int(size * UIScreen.main.scale)
            image = ArtworkLoader.shared.cached(song, size: px)
            if image == nil {
                let loaded = await ArtworkLoader.shared.image(for: song, size: px)
                if !Task.isCancelled { image = loaded } // another song's cover may be up by now
            }
        }
    }
}

/// A playlist's cover: its custom image, or the first song's cover.
struct PlaylistArtView: View {
    let playlist: Playlist
    var size: CGFloat
    @Environment(AppModel.self) private var model
    /// Big covers are rounder, as on an album's page.
    private var corner: CGFloat { size > 200 ? 16 : 8 }

    var body: some View {
        if let data = playlist.art, let ui = UIImage(data: data) {
            Image(uiImage: ui).resizable().scaledToFill()
                .frame(width: size, height: size)
                .clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
        } else {
            ArtworkView(song: playlist.songIds.lazy.compactMap { model.library.song($0) }.first, size: size, corner: corner)
        }
    }
}

/// Link bar colors taken from each group's album art (the first song's cover), worked out once.
@Observable
@MainActor
final class GroupColors {
    static let shared = GroupColors()
    private(set) var colors: [String: Color] = [:]
    @ObservationIgnored private var pending = Set<String>()

    /// The art color for a group, or nil while it's being worked out (or the cover has none).
    func color(for g: LinkGroup, song: Song?) -> Color? {
        let key = g.id + ":" + (song?.id ?? "")
        if let c = colors[key] { return c }
        guard let song, !pending.contains(key) else { return nil }
        pending.insert(key)
        Task {
            guard let image = await ArtworkLoader.shared.image(for: song, size: 100), let c = Self.vivid(image) else { return }
            colors[key] = c
        }
        return nil
    }

    /// The cover's average color, made bright enough to show as a thin bar.
    private static func vivid(_ image: UIImage) -> Color? {
        guard let cg = image.cgImage else { return nil }
        var px = [UInt8](repeating: 0, count: 4)
        let drawn: Bool = px.withUnsafeMutableBytes { buf in
            guard let ctx = CGContext(data: buf.baseAddress, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            ctx.interpolationQuality = .medium
            ctx.draw(cg, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            return true
        }
        guard drawn else { return nil }
        return tune(px[0], px[1], px[2])
    }

    /// The gray for covers with no color (black and white art).
    static let gray = Color(red: 0x8E / 255, green: 0x8E / 255, blue: 0x93 / 255)

    /// A color made bright enough to show as a thin bar; gray when it has (almost) no color.
    static func tune(_ r: UInt8, _ g: UInt8, _ b: UInt8) -> Color {
        var h: CGFloat = 0, s: CGFloat = 0, v: CGFloat = 0, a: CGFloat = 0
        UIColor(red: CGFloat(r) / 255, green: CGFloat(g) / 255, blue: CGFloat(b) / 255, alpha: 1).getHue(&h, saturation: &s, brightness: &v, alpha: &a)
        if s < 0.12 { return gray }
        return Color(hue: Double(h), saturation: Double(max(s, 0.45)), brightness: Double(max(v, 0.7)))
    }

    /// Colors found in a group's covers, for the color picker: the cover cut into a 6×6 grid,
    /// each square's color tuned for a bar, near-duplicates dropped.
    static func suggestions(for songs: [Song]) async -> [Color] {
        var out: [(Color, (Int, Int, Int))] = []
        for song in songs.prefix(6) {
            guard let image = await ArtworkLoader.shared.image(for: song, size: 100), let cg = image.cgImage else { continue }
            let n = 6
            var px = [UInt8](repeating: 0, count: n * n * 4)
            let drawn: Bool = px.withUnsafeMutableBytes { buf in
                guard let ctx = CGContext(data: buf.baseAddress, width: n, height: n, bitsPerComponent: 8, bytesPerRow: n * 4,
                                          space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
                ctx.draw(cg, in: CGRect(x: 0, y: 0, width: n, height: n))
                return true
            }
            guard drawn else { continue }
            for i in 0..<(n * n) {
                let c = tune(px[i * 4], px[i * 4 + 1], px[i * 4 + 2])
                let rgb = rgbOf(c)
                if !out.contains(where: { abs($0.1.0 - rgb.0) + abs($0.1.1 - rgb.1) + abs($0.1.2 - rgb.2) < 60 }) { out.append((c, rgb)) }
            }
        }
        return out.prefix(10).map(\.0)
    }

    private static func rgbOf(_ c: Color) -> (Int, Int, Int) {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(c).getRed(&r, green: &g, blue: &b, alpha: &a)
        return (Int(r * 255), Int(g * 255), Int(b * 255))
    }
}
