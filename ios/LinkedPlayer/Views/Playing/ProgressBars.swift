import SwiftUI

/// A flat bar you drag: thin, thicker while dragging, no knob (Apple Music's progress and volume).
struct FlatBar: View {
    /// 0…1
    let value: Double
    var loaded: Double? = nil
    var onChange: (Double) -> Void
    var onEnd: (Double) -> Void
    @State private var dragging: Double? = nil

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let shown = dragging ?? value
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.2))
                if let loaded { Capsule().fill(.white.opacity(0.18)).frame(width: w * min(1, max(0, loaded))) }
                Capsule().fill(.white.opacity(dragging == nil ? 0.7 : 0.95)).frame(width: w * min(1, max(0, shown)))
            }
            .frame(height: dragging == nil ? 7 : 12)
            .frame(maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { v in
                    let f = min(max(0, v.location.x / w), 1)
                    dragging = f
                    onChange(f)
                }
                .onEnded { _ in
                    if let f = dragging { onEnd(f) }
                    dragging = nil
                })
            .animation(.spring(response: 0.25), value: dragging == nil)
        }
        .frame(height: 24)
    }
}

/// The song's progress; the lighter part is what has loaded. Between the times: the quality
/// badge and where the song plays from (tap the badge for details).
struct ProgressBar: View {
    let song: Song?
    @Binding var showQuality: Bool
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model
    @State private var dragging: Double? = nil

    var body: some View {
        let duration = max(player.duration, 1)
        let shown = dragging ?? player.position
        VStack(spacing: 4) {
            FlatBar(value: player.position / duration,
                    loaded: player.source == .streaming ? player.buffered / duration : nil,
                    onChange: { dragging = $0 * duration },
                    onEnd: { player.seek(to: $0 * duration); dragging = nil })
            ZStack {
                HStack {
                    Text(formatTime(shown)).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    Spacer()
                    Text("-" + formatTime(max(0, duration - shown))).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                }
                if let song {
                    let playing = player.playing?.copy.song ?? song
                    HStack(spacing: 6) {
                        QualityBadge(song: playing, quality: player.playing?.copy.quality, file: model.library.deviceAudio[playing.id])
                            .onTapGesture { showQuality = true }
                        SourcePill(source: player.source)
                        // How many times you've played it (the usual play rule).
                        let n = model.lists.playCount(song)
                        HStack(spacing: 3) {
                            Image(systemName: "headphones").accessibilityHidden(true)
                            Text(n == 0 ? "1st play" : n == 1 ? "Played once" : "Played \(n) times")
                        }
                        .foregroundStyle(.secondary).pill()
                    }
                }
            }
        }
    }
}
