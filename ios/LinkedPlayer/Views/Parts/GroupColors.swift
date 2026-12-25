import SwiftUI

/// A linked group's bar color: its own, from its album art (Settings), or the accent color.
@MainActor
func groupColor(_ g: LinkGroup, _ model: AppModel) -> Color {
    if let own = g.color { return GroupColor.color(own) }
    if model.settings.artColors, let art = GroupColors.shared.color(for: g, song: g.songIds.first.flatMap(model.library.song)) { return art }
    return model.settings.accent.color
}

/// Link bar colors taken from each group's album art (the first song's cover), worked out once.
@Observable
@MainActor
final class GroupColors {
    static let shared = GroupColors()
    /// Goes up when a color was found later, so the rows that asked for it ask again.
    private var found = 0
    @ObservationIgnored private var colors: [String: Color] = [:]
    @ObservationIgnored private var pending = Set<String>()

    /// The art color for a group, or nil while it's being worked out (or the cover has none).
    func color(for g: LinkGroup, song: Song?) -> Color? {
        _ = found
        guard let song else { return nil }
        let key = g.id + ":" + song.id
        if let c = colors[key] { return c }
        // At once when the cover is in memory, as it is when songs in a list are linked: a row that just left Select
        // keeps the first color it's given, so one song's bar stayed in the accent color.
        let covers = ArtworkLoader.shared
        if let image = covers.cached(song, size: 100) ?? covers.cached(song, size: 600), let c = Self.vivid(image) {
            colors[key] = c
            return c
        }
        guard pending.insert(key).inserted else { return nil }
        Task {
            guard let image = await covers.image(for: song, size: 100), let c = Self.vivid(image) else { return }
            colors[key] = c
            found += 1
        }
        return nil
    }

    /// The cover's average color, made bright enough to show as a thin bar.
    private static func vivid(_ image: UIImage) -> Color? {
        pixels(of: image, side: 1, quality: .medium).map { tune($0[0], $0[1], $0[2]) }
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
        var out: [Color] = []
        for song in songs.prefix(6) {
            guard let image = await ArtworkLoader.shared.image(for: song, size: 100), let px = pixels(of: image, side: 6) else { continue }
            for i in 0..<36 {
                let c = tune(px[i * 4], px[i * 4 + 1], px[i * 4 + 2])
                if !out.contains(where: { distance($0.rgb, c.rgb) < 60 }) { out.append(c) }
            }
        }
        return Array(out.prefix(10))
    }

    private static func distance(_ a: Int32, _ b: Int32) -> Int32 {
        [16, 8, 0].reduce(0) { $0 + abs((a >> $1) & 0xFF - (b >> $1) & 0xFF) }
    }
}
