import SwiftUI
import LinkedCore

// Album, playlist and artist pages in their cover's colors, as in Apple Music. The colors come from
// the shared code (CoverColors, also used by the Android app), which darkens or lightens the cover
// until every text color can be read on every spot of it.

/// A page's colors, with its background ready to draw.
struct PageColors: @unchecked Sendable {
    let image: UIImage
    let shared: CoverPage

    var page: Color { Color(rgb: shared.page) }
    var secondary: Color { Color(rgb: shared.secondary) }
    var accent: Color { Color(rgb: shared.accent) }
    var line: Color { Color(rgb: shared.line) }
    var button: Color { Color(rgb: shared.button) }
    var onButton: Color { Color(rgb: shared.onButton) }

    /// A linked group's bar, moved until it stands out here (its color often comes from this same cover).
    func bar(_ color: Color) -> Color { Color(rgb: shared.bar(color: color.rgb)) }

    /// Colors of the last few pages, so going back to one doesn't flash the plain background first.
    @MainActor static var recent: [String: PageColors] = [:]

    static func make(from cover: UIImage, dark: Bool, accent: Int32) -> PageColors? {
        guard let pixels = CoverPixels.read(cover) else { return nil }
        return make(from: pixels, dark: dark, accent: accent)
    }

    static func make(from pixels: KotlinIntArray, dark: Bool, accent: Int32) -> PageColors? {
        let page = CoverColors.shared.page(cover: pixels, dark: dark, accent: accent)
        guard let image = CoverPixels.picture(page.pixels) else { return nil }
        return PageColors(image: image, shared: page)
    }
}

/// Covers to small pixel lists and back, for the shared color code.
enum CoverPixels {
    private static var side: Int { Int(CoverColors.shared.SIDE) }

    /// The cover shrunk to the size the shared code works with, as 0xRRGGBB pixels.
    static func read(_ cover: UIImage) -> KotlinIntArray? {
        guard let cg = cover.cgImage else { return nil }
        let n = side
        var px = [UInt8](repeating: 0, count: n * n * 4)
        let drawn: Bool = px.withUnsafeMutableBytes { buf in
            guard let ctx = context(buf.baseAddress, n) else { return false }
            ctx.interpolationQuality = .high
            ctx.draw(cg, in: CGRect(x: 0, y: 0, width: n, height: n))
            return true
        }
        guard drawn else { return nil }
        let out = KotlinIntArray(size: Int32(n * n))
        for i in 0..<(n * n) {
            out.set(index: Int32(i), value: Int32(px[i * 4]) << 16 | Int32(px[i * 4 + 1]) << 8 | Int32(px[i * 4 + 2]))
        }
        return out
    }

    /// One color as a whole cover (Favorite Songs' star has no picture).
    static func plain(_ rgb: Int32) -> KotlinIntArray {
        let out = KotlinIntArray(size: Int32(side * side))
        for i in 0..<(side * side) { out.set(index: Int32(i), value: rgb) }
        return out
    }

    /// The shared code's background as a picture, to be stretched over the page.
    static func picture(_ pixels: KotlinIntArray) -> UIImage? {
        let n = side
        var px = [UInt8](repeating: 255, count: n * n * 4)
        for i in 0..<(n * n) {
            let c = pixels.get(index: Int32(i))
            px[i * 4] = UInt8((c >> 16) & 0xFF)
            px[i * 4 + 1] = UInt8((c >> 8) & 0xFF)
            px[i * 4 + 2] = UInt8(c & 0xFF)
        }
        let image: CGImage? = px.withUnsafeMutableBytes { buf in context(buf.baseAddress, n)?.makeImage() }
        return image.map { UIImage(cgImage: $0) }
    }

    private static func context(_ data: UnsafeMutableRawPointer?, _ n: Int) -> CGContext? {
        CGContext(data: data, width: n, height: n, bitsPerComponent: 8, bytesPerRow: n * 4,
                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    }
}

extension Color {
    init(rgb: Int32) {
        self.init(red: Double((rgb >> 16) & 0xFF) / 255, green: Double((rgb >> 8) & 0xFF) / 255, blue: Double(rgb & 0xFF) / 255)
    }

    /// 0xRRGGBB, for the shared color code.
    var rgb: Int32 { Int32(truncatingIfNeeded: argb(self) & 0xFFFFFF) }

    /// This color for a solid button with white text: a little darker when the text needs it.
    var fill: Color { Color(rgb: CoverColors.shared.legible(color: rgb, background: CoverColors.shared.WHITE, target: 4.5)) }
}

/// What a page's colors come from.
enum CoverSource {
    case song(Song?), playlist(Playlist), color(Color)
}

private struct PageColorsKey: EnvironmentKey { static let defaultValue: PageColors? = nil }
private struct PageSolidRowsKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    /// The colors of the page around a view, when it's in its cover's colors.
    var pageColors: PageColors? {
        get { self[PageColorsKey.self] }
        set { self[PageColorsKey.self] = newValue }
    }
    /// Rows on such a page are solid instead of clear (while editing: a dragged row mustn't show the others through it).
    var pageSolidRows: Bool {
        get { self[PageSolidRowsKey.self] }
        set { self[PageSolidRowsKey.self] = newValue }
    }
}

extension Optional where Wrapped == PageColors {
    /// Softer text: the cover's own soft color, or the system's.
    var soft: AnyShapeStyle { map { AnyShapeStyle($0.secondary) } ?? AnyShapeStyle(.secondary) }
    /// The accent color, readable on this page.
    func accent(_ usual: Color) -> Color { self?.accent ?? usual }
}

/// Puts a page in its cover's colors. Goes before `.sheet`, so sheets keep the app's own colors.
struct CoverPageStyle: ViewModifier {
    let source: CoverSource
    /// Only the top of the page, fading out below (an artist's page).
    var topOnly = false
    /// One plain color and solid rows, while editing.
    var solid = false
    @Environment(\.colorScheme) private var scheme
    @Environment(AppModel.self) private var model
    @State private var made: PageColors? = nil

    func body(content: Content) -> some View {
        let dark = scheme == .dark
        let accent = model.settings.accent.color.rgb
        let key = "\(name)|\(dark)|\(accent)"
        let colors = PageColors.recent[key] ?? made
        content
            .environment(\.pageColors, colors)
            .environment(\.pageSolidRows, solid)
            .tint(colors.accent(model.settings.accent.color))
            .scrollContentBackground(.hidden)
            .background { backdrop(colors).ignoresSafeArea() }
            .task(id: key) {
                guard PageColors.recent[key] == nil else { return }
                let new = await make(dark: dark, accent: accent)
                guard !Task.isCancelled else { return }
                if let new {
                    if PageColors.recent.count > 24 { PageColors.recent.removeAll() }
                    PageColors.recent[key] = new
                }
                withAnimation(.easeInOut(duration: 0.4)) { made = new }
            }
    }

    @ViewBuilder
    private func backdrop(_ colors: PageColors?) -> some View {
        ZStack(alignment: .top) {
            Color(.systemBackground)
            if let colors {
                if solid {
                    colors.page
                } else if topOnly {
                    Image(uiImage: colors.image).resizable().interpolation(.high)
                        .frame(height: 520)
                        .mask(LinearGradient(colors: [.black, .black.opacity(0.7), .clear], startPoint: .top, endPoint: .bottom))
                        .transition(.opacity)
                } else {
                    Image(uiImage: colors.image).resizable().interpolation(.high)
                        .transition(.opacity)
                }
            }
        }
    }

    /// Names the cover, so its colors are only worked out again when it changes.
    private var name: String {
        switch source {
        case .song(let s): return s.map { "song:" + ($0.coverArt ?? $0.albumId) + ($0.isDevice ? $0.id : "") } ?? "none"
        case .playlist(let p):
            if let art = p.art { return "playlist:\(p.id):\(art.hashValue)" }
            return "playlist:\(p.id):" + (firstSong(p)?.id ?? "none")
        case .color(let c): return "color:\(c.rgb)"
        }
    }

    private func firstSong(_ p: Playlist) -> Song? { p.songIds.lazy.compactMap { model.library.song($0) }.first }

    private func make(dark: Bool, accent: Int32) async -> PageColors? {
        var cover: UIImage? = nil
        switch source {
        case .color(let c):
            return PageColors.make(from: CoverPixels.plain(c.rgb), dark: dark, accent: accent)
        case .song(let s):
            if let s { cover = await ArtworkLoader.shared.image(for: s, size: 200) }
        case .playlist(let p):
            if let art = p.art { cover = UIImage(data: art) }
            if cover == nil, let s = firstSong(p) { cover = await ArtworkLoader.shared.image(for: s, size: 200) }
        }
        guard let found = cover else { return nil }
        return await Task.detached(priority: .userInitiated) { PageColors.make(from: found, dark: dark, accent: accent) }.value
    }
}

extension View {
    func coverPage(_ source: CoverSource, topOnly: Bool = false, solid: Bool = false) -> some View {
        modifier(CoverPageStyle(source: source, topOnly: topOnly, solid: solid))
    }

    /// A row that isn't a song on a page in its cover's colors: no background of its own, and the cover's line.
    func coverRow(_ colors: PageColors?, solid: Bool = false) -> some View {
        listRowBackground(colors.map { solid ? $0.page : Color.clear })
            .listRowSeparatorTint(colors?.line)
    }

    /// Drawn glass, for buttons inside a list that fades out at its edges, where the system's own
    /// glass has nothing behind it to work with: a clear tint with a lit edge (as on Android).
    func drawnGlass<S: InsettableShape>(_ shape: S, strength: Double = 0.14) -> some View {
        background {
            shape.fill(.white.opacity(strength))
                .overlay(shape.strokeBorder(LinearGradient(colors: [.white.opacity(0.4), .white.opacity(0.08)], startPoint: .top, endPoint: .bottom), lineWidth: 0.75))
        }
    }
}

/// An album's or playlist's buttons, as in Apple Music: a small round Shuffle, then Play in white
/// with the cover's deep color (the other way round in light mode).
struct CoverPlayButtons: View {
    let songs: [Song]
    var playlistId: String? = nil
    @Environment(Player.self) private var player
    @Environment(\.pageColors) private var colors

    var body: some View {
        HStack(spacing: 14) {
            Button { Haptics.tap(); player.shufflePlay(songs, playlistId: playlistId) } label: {
                Image(systemName: "shuffle").font(.body.weight(.semibold))
                    .foregroundStyle(.primary)
                    .frame(width: 48, height: 48)
                    .glassEffect(.regular.interactive(), in: .circle)
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Shuffle")
            .contextMenu { ShuffleChoices(songs: songs, playlistId: playlistId) }
            Button { Haptics.tap(); player.play(songs, playlistId: playlistId) } label: {
                Label("Play", systemImage: "play.fill").font(.headline)
                    .foregroundStyle(colors?.onButton ?? Color(.systemBackground))
                    .frame(width: 160, height: 48)
                    .background(Capsule().fill(colors?.button ?? Color.primary))
                    .contentShape(Capsule())
            }
            .buttonStyle(PressScale())
        }
        .opacity(songs.isEmpty ? 0.4 : 1)
        .disabled(songs.isEmpty)
    }
}

/// A long press on Shuffle: which kind.
struct ShuffleChoices: View {
    let songs: [Song]
    var playlistId: String? = nil
    @Environment(Player.self) private var player

    var body: some View {
        Button { player.shufflePlay(songs, smart: false, playlistId: playlistId) } label: { Label("Shuffle", systemImage: "shuffle") }
        Button { player.shufflePlay(songs, smart: true, playlistId: playlistId) } label: { Label("Smart Shuffle (artists spread out)", systemImage: "sparkles") }
    }
}
