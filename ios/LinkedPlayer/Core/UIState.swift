import Foundation
import Observation

/// What's open on screen, shared by every view.
@Observable
@MainActor
final class UIState {
    var showNowPlaying = false
    /// Now Playing shows Up Next (the queue) in place of the big cover.
    var showUpNext = false
    /// Songs waiting for "Add to Playlist…" to pick a playlist, and the playlist they're from.
    var addingToPlaylist: [Song]? = nil
    private(set) var addingFrom: String? = nil
    /// Pages open in the Library tab.
    var libraryPath: [Route] = []
    /// Pages open in the Stats tab (a song's, an artist's, a period's).
    var statsPath: [StatsRoute] = []
    var tab: AppTab = .library

    func addToPlaylist(_ songs: [Song], except playlistId: String?) {
        addingFrom = playlistId
        addingToPlaylist = songs
    }

    /// Opens a page of the Library tab, from anywhere.
    func open(_ route: Route) {
        showNowPlaying = false
        tab = .library
        libraryPath.append(route)
    }
}

enum AppTab: Hashable { case library, stats, server, settings, search }
