import SwiftUI

/// Play (solid, in the accent color) and Shuffle (glass), side by side: artists, Songs, smart lists.
struct PlayShuffleButtons: View {
    let songs: [Song]
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model

    var body: some View {
        HStack(spacing: 14) {
            Button { Haptics.tap(); player.play(songs) } label: {
                Label("Play", systemImage: "play.fill")
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .background(Capsule().fill(model.settings.accent.color.fill))
                    .contentShape(Capsule())
            }
            .buttonStyle(PressScale())
            Button { Haptics.tap(); player.shufflePlay(songs) } label: {
                Label("Shuffle", systemImage: "shuffle")
                    .foregroundStyle(.primary)
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .glassEffect(.regular.interactive(), in: .capsule)
                    .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .contextMenu { ShuffleChoices(songs: songs) }
        }
        .font(.headline)
        .opacity(songs.isEmpty ? 0.4 : 1)
        .disabled(songs.isEmpty)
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
                Image(systemName: "shuffle").font(.body.weight(.semibold)).foregroundStyle(.primary).glassCircle(48)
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

/// Buttons that shrink a little while pressed.
struct PressScale: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.86 : 1)
            .opacity(configuration.isPressed ? 0.7 : 1)
            .animation(.spring(response: 0.25, dampingFraction: 0.6), value: configuration.isPressed)
    }
}

extension View {
    /// An icon as a round glass button.
    func glassCircle(_ size: CGFloat, _ glass: Glass = .regular.interactive()) -> some View {
        frame(width: size, height: size)
            .glassEffect(glass, in: .circle)
            .contentShape(Circle())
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
