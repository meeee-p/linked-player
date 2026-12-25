import Foundation
import Observation

/// The app's data, in its parts. One instance, shared by every screen.
@Observable
@MainActor
final class AppModel {
    static let shared = AppModel()

    let settings: Settings
    /// The songs: the server's and the iPhone's own.
    let library: Library
    /// What you made of them: favorites, playlists, links, plays.
    let lists: UserLists
    let server: ServerLink

    /// Nothing in here may use `AppModel.shared` (or the player, which does): it isn't made yet, and iOS
    /// closes an app that asks for it twice.
    private init() {
        settings = Settings()
        library = Library(settings)
        lists = UserLists(library, settings)
        server = ServerLink(library)
        library.changed = { [lists] in lists.libraryChanged() }
        library.rebuild()
        library.refreshSaved()
    }

    /// The cover from the server (for an iPhone song, its server copy's), if there is one.
    func coverURL(_ song: Song, size: Int = 600) -> URL? {
        guard let c = server.config, let art = song.coverArt ?? library.serverSong(song)?.coverArt else { return nil }
        return Subsonic.coverURL(c, coverArt: art, size: size)
    }
}

/// A short message at the bottom of the screen, gone after a couple of seconds.
@Observable
@MainActor
final class Snack {
    static let shared = Snack()
    var text: String?

    static func show(_ text: String) { shared.text = text }
}
