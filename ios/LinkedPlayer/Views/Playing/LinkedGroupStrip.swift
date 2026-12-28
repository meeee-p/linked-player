import LinkedCore
import SwiftUI

/// A linked song's group under the volume: one box per song, the playing one lit in the group's
/// color; tap another to play it. Only the group's songs queued together around the playing one, in
/// the group's order (`GroupProgress.queueRun`), so the boxes and the bar under them show the same
/// songs. Hidden when there aren't two. Same as the Windows app.
struct LinkedGroupStrip: View {
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model

    var body: some View {
        if let song = player.current, let group = model.lists.group(of: song.id, playlistId: player.queue.playlistId), let run = run(of: group) {
            let color = groupColor(group, model)
            VStack(spacing: 6) {
                HStack(spacing: 4) {
                    ForEach(Array(run.songs.enumerated()), id: \.offset) { i, song in box(song, at: run.first + i, playing: i == run.at, color: color) }
                }
                GroupProgressBar(group: group, run: run, color: color)
            }
        }
    }

    /// The group's songs around the playing one, as they're queued.
    private func run(of group: LinkGroup) -> QueuedRun? {
        // (A song the iPhone also has can be saved in the group, or queued, under its server id.)
        let songs = player.queue.songs, index = player.queue.index
        let ids = group.songIds.map(model.library.canonical)
        guard let run = GroupProgress.shared.queueRun(queue: songs.map { model.library.canonical($0.id) }, current: Int32(index), group: ids) else { return nil }
        let first = Int(run.first)
        return QueuedRun(first: first, at: index - first, songs: Array(songs[first...Int(run.last)]))
    }

    /// The box of [song], which is at [index] in the queue.
    private func box(_ song: Song, at index: Int, playing: Bool, color: Color) -> some View {
        Button { player.jump(to: index) } label: {
            Text(song.title)
                .font(.caption.weight(playing ? .semibold : .regular)).lineLimit(1)
                .foregroundStyle(playing ? .white : .white.opacity(0.7))
                .padding(.horizontal, 6)
                .frame(maxWidth: .infinity, minHeight: 30)
                .background(RoundedRectangle(cornerRadius: 6).fill(playing ? color.opacity(0.85) : .white.opacity(0.09)))
        }
        .buttonStyle(.plain)
        .disabled(playing)
    }
}

/// A linked group's songs as they're queued together.
private struct QueuedRun {
    /// The first one's place in the queue.
    let first: Int
    /// The playing one's place among them.
    let at: Int
    let songs: [Song]
}

/// The linked group's progress, under its songs: one piece per song (as long as the song), filled
/// as the group plays, with the group's name and its time played and left. The queue keeps played
/// songs, so going back doesn't change it. Drag it (or tap it) to move through those songs.
private struct GroupProgressBar: View {
    let group: LinkGroup
    let run: QueuedRun
    let color: Color
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model
    @State private var dragging: Double? = nil

    var body: some View {
        let at = run.at
        let lengths = run.songs.enumerated().map { k, song in
            Int64((k == at && player.duration > 0 ? player.duration : song.duration) * 1000)
        }
        let name = LinkedNames.shared.shown(name: group.name, titles: model.library.songs(group.songIds).map(\.title))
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
                        if let f = dragging { go(to: f, lengths: boxed) }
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

    private func go(to fraction: Double, lengths: [KotlinLong]) {
        let spot = GroupProgress.shared.spotAt(lengths: lengths, fraction: fraction)
        let i = Int(spot.index)
        let seconds = Double(spot.positionMs) / 1000
        if i == run.at { player.seek(to: seconds) } else { player.jump(to: run.first + i, at: seconds) }
    }
}
