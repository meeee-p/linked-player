import MediaPlayer
import UIKit

/// The lock screen and Control Center: what's playing, and the buttons there.
@MainActor
final class LockScreen {
    private var artwork: (songId: String, picture: MPMediaItemArtwork?)?

    func setUpButtons(_ player: Player) {
        let center = MPRemoteCommandCenter.shared()
        func button(_ command: MPRemoteCommand, _ action: @escaping @MainActor (Player) -> Void) {
            command.addTarget { [weak player] _ in
                MainActor.assumeIsolated { if let player { action(player) } }
                return .success
            }
        }
        button(center.playCommand) { $0.resume() }
        button(center.pauseCommand) { $0.pause() }
        button(center.togglePlayPauseCommand) { $0.toggle() }
        button(center.nextTrackCommand) { $0.next() }
        button(center.previousTrackCommand) { $0.previous() }
        center.changePlaybackPositionCommand.addTarget { [weak player] event in
            guard let to = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime else { return .commandFailed }
            MainActor.assumeIsolated { player?.seek(to: to) }
            return .success
        }
    }

    func show(_ player: Player) {
        guard let song = player.current else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: song.title,
            MPMediaItemPropertyArtist: song.artist,
            MPMediaItemPropertyAlbumTitle: song.album,
            MPMediaItemPropertyPlaybackDuration: player.duration > 0 ? player.duration : song.duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: player.position,
            MPNowPlayingInfoPropertyPlaybackRate: player.isPlaying ? 1.0 : 0.0,
        ]
        if artwork?.songId == song.id { info[MPMediaItemPropertyArtwork] = artwork?.picture } else { getArtwork(song) }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func getArtwork(_ song: Song) {
        artwork = (song.id, nil)
        Task {
            guard let image = await ArtworkLoader.shared.image(for: song, size: 600), artwork?.songId == song.id else { return }
            let picture = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
            artwork = (song.id, picture)
            MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyArtwork] = picture
        }
    }
}
