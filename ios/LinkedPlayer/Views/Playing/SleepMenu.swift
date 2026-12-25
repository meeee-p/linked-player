import SwiftUI

/// ⋯ → Sleep Timer.
struct SleepMenu: View {
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model

    var body: some View {
        Menu {
            if player.sleep != .off {
                Button("Turn Off Sleep Timer", role: .destructive) { player.setSleep(.off) }
            }
            ForEach([15, 30, 45, 60, 90], id: \.self) { m in
                Button(m < 60 ? "\(m) minutes" : (m == 60 ? "1 hour" : "1½ hours")) { player.setSleep(.at(Date().addingTimeInterval(Double(m) * 60))) }
            }
            Button("End of Song") { player.setSleep(.endOfSong) }
            // A linked song: stop when its group is over.
            if let song = player.current, let group = model.lists.group(of: song.id, playlistId: player.queue.playlistId), group.songIds.count > 1 {
                Button("End of Linked Group") { player.setSleep(.endOfGroup(group.songIds)) }
            }
        } label: {
            Label(title, systemImage: player.sleep == .off ? "moon" : "moon.fill")
        }
    }

    private var title: String {
        switch player.sleep {
        case .off: "Sleep Timer"
        case .at(let at): "Sleep Timer: \(formatTime(max(0, at.timeIntervalSinceNow)))"
        case .endOfSong: "Sleep Timer: End of Song"
        case .endOfGroup: "Sleep Timer: End of Linked Group"
        }
    }
}
