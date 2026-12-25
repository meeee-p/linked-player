import SwiftUI

/// What a page's colors come from.
enum CoverSource {
    case song(Song?), playlist(Playlist), color(Color)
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
}

/// Puts a page in its cover's colors. Goes before `.sheet`, so sheets keep the app's own colors.
private struct CoverPageStyle: ViewModifier {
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
            return PageColors.make(from: c, dark: dark, accent: accent)
        case .song(let s):
            if let s { cover = await ArtworkLoader.shared.image(for: s, size: 200) }
        case .playlist(let p):
            cover = ArtworkLoader.shared.own(p)
            if cover == nil, let s = firstSong(p) { cover = await ArtworkLoader.shared.image(for: s, size: 200) }
        }
        guard let found = cover else { return nil }
        return await Task.detached(priority: .userInitiated) { PageColors.make(from: found, dark: dark, accent: accent) }.value
    }
}

/// The top of a playlist's or album's page, as a row on the page's own colors with a line under it.
struct CoverHeaderRow: ViewModifier {
    @Environment(\.pageColors) private var colors
    @Environment(\.pageSolidRows) private var solid

    func body(content: Content) -> some View {
        content
            .frame(maxWidth: .infinity)
            // A line above the first song, as in Apple Music.
            .listRowSeparator(.hidden, edges: .top)
            .alignmentGuide(.listRowSeparatorLeading) { _ in 0 }
            .coverRow(colors, solid: solid)
    }
}

/// "12 songs, 47 minutes" under a list on a page in its cover's colors.
struct CoverFootnote: View {
    let text: String
    @Environment(\.pageColors) private var colors
    @Environment(\.pageSolidRows) private var solid

    var body: some View {
        Text(text).font(.footnote).foregroundStyle(colors.soft)
            .listRowSeparator(.hidden)
            .coverRow(colors, solid: solid)
    }
}

/// Softer text in the page's own soft color.
struct SoftText: View {
    let text: String
    @Environment(\.pageColors) private var colors
    var body: some View { Text(text).foregroundStyle(colors.soft) }
}
