import LinkedCore
import SwiftUI

extension Color {
    /// 0xRRGGBB, as the shared color code has them (a linked group's color has 0xFF in front of it).
    init(rgb: Int32) {
        self.init(red: Double((rgb >> 16) & 0xFF) / 255, green: Double((rgb >> 8) & 0xFF) / 255, blue: Double(rgb & 0xFF) / 255)
    }

    /// 0xRRGGBB, for the shared color code.
    var rgb: Int32 {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(self).getRed(&r, green: &g, blue: &b, alpha: &a)
        func byte(_ part: CGFloat) -> Int32 { Int32(min(max(part, 0), 1) * 255) }
        return byte(r) << 16 | byte(g) << 8 | byte(b)
    }

    /// This color for a solid button with white text: a little darker when the text needs it.
    var fill: Color { Color(rgb: CoverColors.shared.legible(color: rgb, background: CoverColors.shared.WHITE, target: 4.5)) }
}

/// A linked group's own color, saved as on Android: ARGB in a signed 32-bit number.
enum GroupColor {
    static func color(_ argb: Int) -> Color { Color(rgb: Int32(truncatingIfNeeded: argb & 0xFFFFFF)) }
    static func argb(_ color: Color) -> Int { argb(rgb: Int(color.rgb)) }
    private static func argb(rgb: Int) -> Int { Int(Int32(truncatingIfNeeded: 0xFF00_0000 | rgb)) }

    /// "#RRGGBB" (or "RRGGBB", "#RGB", "#AARRGGBB"), typed or pasted.
    static func parse(_ text: String) -> Int? {
        var t = text.trimmingCharacters(in: .whitespaces)
        if t.hasPrefix("#") { t.removeFirst() }
        if t.count == 3 { t = t.map { "\($0)\($0)" }.joined() }
        if t.count == 8 { t = String(t.dropFirst(2)) }
        return t.count == 6 ? Int(t, radix: 16).map { argb(rgb: $0) } : nil
    }

    static func hex(_ argb: Int) -> String { String(format: "#%06X", argb & 0xFFFFFF) }
}

/// [image] shrunk to [side] × [side] pixels: red, green, blue and alpha for each.
func pixels(of image: UIImage, side: Int, quality: CGInterpolationQuality = .default) -> [UInt8]? {
    guard let picture = image.cgImage else { return nil }
    var bytes = [UInt8](repeating: 0, count: side * side * 4)
    let drawn: Bool = bytes.withUnsafeMutableBytes { buffer in
        guard let context = pixelContext(buffer.baseAddress, side: side) else { return false }
        context.interpolationQuality = quality
        context.draw(picture, in: CGRect(x: 0, y: 0, width: side, height: side))
        return true
    }
    return drawn ? bytes : nil
}

func pixelContext(_ bytes: UnsafeMutableRawPointer?, side: Int) -> CGContext? {
    CGContext(data: bytes, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side * 4,
              space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
}
