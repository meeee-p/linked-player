import SwiftUI

/// The bar above the tabs: what's playing, play/pause and next. Tap it for Now Playing.
struct MiniPlayer: View {
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui

    var body: some View {
        HStack(spacing: 12) {
            ArtworkView(song: player.current, size: 36, corner: 6)
            VStack(alignment: .leading, spacing: 1) {
                Text(player.current?.title ?? "Not Playing").font(.subheadline.weight(.medium)).lineLimit(1)
                if let s = player.current { Text(s.artist).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            }
            Spacer(minLength: 4)
            Button { player.toggle() } label: {
                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill").font(.title3)
            }
            .buttonStyle(.plain)
            .frame(width: 36, height: 36)
            Button { player.next() } label: {
                Image(systemName: "forward.fill").font(.title3)
            }
            .buttonStyle(.plain)
            .frame(width: 36, height: 36)
        }
        .padding(.horizontal, 12)
        .contentShape(Rectangle())
        .onTapGesture {
            guard player.current != nil else { return }
            // Put away a keyboard left up by a search field, so it doesn't sit behind Now Playing.
            UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
            ui.showNowPlaying = true
        }
    }
}
