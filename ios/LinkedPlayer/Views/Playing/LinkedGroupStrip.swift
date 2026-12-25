import LinkedCore
import SwiftUI

/// A linked song's group under the volume: one box per song, the playing one lit in the group's
/// color; tap another to play it (when it's in the queue near this one). Same as the Windows app.
struct LinkedGroupStrip: View {
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model

    var body: some View {
        if let song = player.current, let group = model.lists.group(of: song.id, playlistId: player.queue.playlistId), group.songIds.count > 1 {
            let color = groupColor(group, model)
            VStack(spacing: 6) {
                HStack(spacing: 4) {
                    ForEach(group.songIds, id: \.self) { id in box(id, in: group, color: color) }
                }
                GroupProgressBar(group: group, color: color)
            }
        }
    }

    private func box(_ id: String, in group: LinkGroup, color: Color) -> some View {
        let shown = model.library.song(id)
        let playing = [id, shown?.id].contains(player.current?.id)
        return Button { play(shown?.id ?? id, in: group) } label: {
            Text(shown?.title ?? "Missing song")
                .font(.caption.weight(playing ? .semibold : .regular)).lineLimit(1)
                .foregroundStyle(playing ? .white : .white.opacity(0.7))
                .padding(.horizontal, 6)
                .frame(maxWidth: .infinity, minHeight: 30)
                .background(RoundedRectangle(cornerRadius: 6).fill(playing ? color.opacity(0.85) : .white.opacity(0.09)))
        }
        .buttonStyle(.plain)
        .disabled(playing)
    }

    /// The group's songs sit next to the playing one in the queue.
    private func play(_ id: String, in group: LinkGroup) {
        let songs = player.queue.songs, at = player.queue.index, size = group.songIds.count
        let near = songs.indices.clamped(to: (at - size)..<(at + size + 1))
        if let i = near.first(where: { model.library.canonical(songs[$0].id) == id }) { player.jump(to: i) }
    }
}

/// The linked group's progress, under its songs: one piece per song (as long as the song), filled
/// as the group plays, with the group's name and its time played and left. It covers only the
/// group's songs queued together around the playing one, in the group's order
/// (`GroupProgress.queueRun`), and hides when there aren't two; the queue keeps played
/// songs, so going back doesn't change it. Drag it (or tap it) to move through those songs.
private struct GroupProgressBar: View {
    let group: LinkGroup
    let color: Color
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model
    @State private var dragging: Double? = nil

    var body: some View {
        let ids = group.songIds
        // (A song the iPhone also has can be saved in the group, or queued, under its server id.)
        let queue = player.queue.songs.map { model.library.canonical($0.id) }
        if let run = GroupProgress.shared.queueRun(queue: queue, current: Int32(player.queue.index), group: ids.map(model.library.canonical)) {
            bar(run: Int(run.first)...Int(run.last), ids: ids)
        }
    }

    @ViewBuilder
    private func bar(run: ClosedRange<Int>, ids: [String]) -> some View {
        let at = player.queue.index - run.lowerBound
        let lengths: [Int64] = run.enumerated().map { k, q in
            let secs = k == at && player.duration > 0 ? player.duration : player.queue.songs[q].duration
            return Int64(secs * 1000)
        }
        let name = LinkedNames.shared.shown(name: group.name, titles: model.library.songs(ids).map(\.title))
        let boxed = lengths.map { KotlinLong(value: $0) }
        let total = Double(GroupProgress.shared.totalMs(lengths: boxed)) / 1000
        let fraction = dragging ?? GroupProgress.shared.fraction(lengths: boxed, playing: Int32(at), positionMs: Int64(player.position * 1000))
        VStack(spacing: 2) {
            GeometryReader { geo in
                let w = geo.size.width
                let gap: CGFloat = 3
                let usable = max(1, w - gap * CGFloat(max(0, lengths.count - 1)))
                let pieces = lengths.reduce(into: [(CGFloat, CGFloat)]()) { acc, len in
                    let x = (acc.last.map { $0.0 + $0.1 + gap }) ?? 0
                    acc.append((x, total > 0 ? usable * CGFloat(Double(len) / 1000 / total) : usable / CGFloat(lengths.count)))
                }
                let filled = CGFloat(fraction) * w
                ZStack(alignment: .leading) {
                    capsules(pieces, .white.opacity(0.2))
                    capsules(pieces, color.opacity(dragging == nil ? 0.9 : 1))
                        .mask(alignment: .leading) { Rectangle().frame(width: max(0, filled)) }
                }
                .frame(height: dragging == nil ? 5 : 9)
                .frame(maxHeight: .infinity)
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0)
                    .onChanged { v in dragging = min(max(0, v.location.x / w), 1) }
                    .onEnded { _ in
                        if let f = dragging { go(to: f, lengths: boxed, at: at, run: run) }
                        dragging = nil
                    })
                .animation(.spring(response: 0.25), value: dragging == nil)
            }
            .frame(height: 18)
            HStack {
                Text(formatTime(fraction * total))
                Spacer()
                Text(name).lineLimit(1).padding(.horizontal, 8)
                Spacer()
                Text("-" + formatTime(max(0, total - fraction * total)))
            }
            .font(.caption2.monospacedDigit())
            .foregroundStyle(.secondary)
        }
    }

    private func capsules(_ pieces: [(CGFloat, CGFloat)], _ color: Color) -> some View {
        ForEach(Array(pieces.enumerated()), id: \.offset) { _, p in
            Capsule().fill(color).frame(width: max(2, p.1)).offset(x: p.0)
        }
    }

    private func go(to fraction: Double, lengths: [KotlinLong], at: Int, run: ClosedRange<Int>) {
        let spot = GroupProgress.shared.spotAt(lengths: lengths, fraction: fraction)
        let i = Int(spot.index)
        let seconds = Double(spot.positionMs) / 1000
        if i == at { player.seek(to: seconds) } else { player.jump(to: run.lowerBound + i, at: seconds) }
    }
}
