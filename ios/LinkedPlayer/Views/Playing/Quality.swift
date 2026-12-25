import LinkedCore
import SwiftUI

/// What a song sounds like as it plays now, for the badge and its details: the iPhone's file as it really is,
/// the server's original, or the MP3 the server makes of it.
struct AudioQuality {
    private let codec: String
    private let lossless: Bool
    /// 0 when it isn't known.
    private let kbps: Int, sampleRate: Int, bitDepth: Int
    /// Nil: it plays from this iPhone.
    private let streamed: StreamQuality?

    init(_ song: Song, _ streamed: StreamQuality?, _ file: AudioDetails? = nil) {
        self.streamed = streamed
        if let file {
            (codec, lossless) = (file.codec, file.lossless)
            (kbps, sampleRate, bitDepth) = (file.kbps, file.sampleRate, file.bitDepth)
        } else {
            codec = AudioFormat.shared.codec(suffix: song.suffix, bitDepth: Int32(song.bitDepth), bitRate: Int32(song.bitRate))
            lossless = song.isLossless
            (kbps, sampleRate, bitDepth) = (song.bitRate, song.sampleRate, song.bitDepth)
        }
    }

    /// "FLAC · 24/96" or "MP3 · 320", and its color: yellow lossless, green high, orange medium, red low.
    var badge: (text: String, color: Color) {
        if let streamed, streamed != .original { return ("MP3 · \(streamed.kbps)", Self.color(streamed.kbps)) }
        if lossless { return (bitDepth > 0 && sampleRate > 0 ? "\(codec) · \(bitDepth)/\(kiloHertz)" : codec, .yellow) }
        return kbps > 0 ? ("\(codec) · \(kbps)", Self.color(kbps)) : (codec, .green)
    }

    private var kiloHertz: String { sampleRate % 1000 == 0 ? "\(sampleRate / 1000)" : String(format: "%.1f", Double(sampleRate) / 1000) }
    private static func color(_ kbps: Int) -> Color { kbps >= 256 ? .green : kbps >= 160 ? .orange : .red }

    /// Everything about it, one thing a line.
    func details(betterCopy: Bool) -> String {
        var lines = [AudioFormat.shared.describe(codec: codec)]
        if kbps > 0 { lines.append("Bit rate: \(kbps) kbps") }
        if sampleRate > 0 { lines.append("Sample rate: \(sampleRate) Hz") }
        if bitDepth > 0 { lines.append("Bit depth: \(bitDepth)-bit") }
        if betterCopy { lines.append("This iPhone's copy is compressed, so the server's lossless copy is playing.") }
        switch streamed {
        case nil: lines.append("Playing from this iPhone.")
        case .original?: lines.append("Streaming the original file.")
        case let mp3?: lines.append("Streaming as MP3 \(mp3.kbps) kbps (the server converts it).")
        }
        return lines.joined(separator: "\n")
    }
}

/// A small dark capsule between the times.
private struct Pill: ViewModifier {
    func body(content: Content) -> some View {
        content
            .font(.system(size: 10, weight: .semibold))
            .padding(.horizontal, 7).padding(.vertical, 3)
            .background(Capsule().fill(.black.opacity(0.3)))
    }
}

extension View {
    func pill() -> some View { modifier(Pill()) }
}

struct QualityBadge: View {
    let song: Song
    let quality: StreamQuality?
    var file: AudioDetails? = nil

    var body: some View {
        let badge = AudioQuality(song, quality, file).badge
        Text(badge.text).foregroundStyle(badge.color).pill()
    }
}

/// Where the song plays from: this iPhone or streaming from the server.
struct SourcePill: View {
    let source: SongSource

    var body: some View {
        Group {
            switch source {
            case .device: Label("iPhone", systemImage: "iphone")
            case .saved: Label("Saved", systemImage: "checkmark.icloud")
            case .streaming: Label("Streaming", systemImage: "icloud")
            }
        }
        .foregroundStyle(.secondary).pill()
    }
}
