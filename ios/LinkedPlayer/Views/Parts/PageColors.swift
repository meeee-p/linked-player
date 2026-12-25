import LinkedCore
import SwiftUI

// Album, playlist and artist pages in their cover's colors, as in Apple Music. The colors come from
// the shared code (CoverColors, also used by the Android app), which darkens or lightens the cover
// until every text color can be read on every spot of it. Putting a page in them: CoverPage.swift.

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

    /// Favorite Songs' star has no picture: one color as a whole cover.
    static func make(from color: Color, dark: Bool, accent: Int32) -> PageColors? {
        make(from: CoverPixels.plain(color.rgb), dark: dark, accent: accent)
    }

    private static func make(from pixels: KotlinIntArray, dark: Bool, accent: Int32) -> PageColors? {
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
        guard let px = pixels(of: cover, side: side, quality: .high) else { return nil }
        return array { i in Int32(px[i * 4]) << 16 | Int32(px[i * 4 + 1]) << 8 | Int32(px[i * 4 + 2]) }
    }

    /// One color as a whole cover.
    static func plain(_ rgb: Int32) -> KotlinIntArray { array { _ in rgb } }

    private static func array(_ pixel: (Int) -> Int32) -> KotlinIntArray {
        let out = KotlinIntArray(size: Int32(side * side))
        for i in 0..<(side * side) { out.set(index: Int32(i), value: pixel(i)) }
        return out
    }

    /// The shared code's background as a picture, to be stretched over the page.
    static func picture(_ pixels: KotlinIntArray) -> UIImage? {
        var px = [UInt8](repeating: 255, count: side * side * 4)
        for i in 0..<(side * side) {
            let c = pixels.get(index: Int32(i))
            px[i * 4] = UInt8((c >> 16) & 0xFF)
            px[i * 4 + 1] = UInt8((c >> 8) & 0xFF)
            px[i * 4 + 2] = UInt8(c & 0xFF)
        }
        let image = px.withUnsafeMutableBytes { pixelContext($0.baseAddress, side: side)?.makeImage() }
        return image.map { UIImage(cgImage: $0) }
    }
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
