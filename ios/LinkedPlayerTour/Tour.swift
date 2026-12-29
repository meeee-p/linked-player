import XCTest

/// Opens the real app in a simulator, with a made-up library, server, links, playlists and plays, goes
/// through its screens in a fixed order and takes a picture of each. Not a test by itself:
/// tools/dev/iphone-tour.py runs it before and after a change and compares the pictures.
///
/// Each class is a part of the tour. A line is one stop: the picture's name, then what to do before it,
/// separated by |. A step is what to tap (its text, the start of it, or its symbol's name), or: `^` start
/// the app again (`^-theme Dark`: with that setting), `~X` hold X, `@X` the last X instead of the first,
/// `<` go back, `!` tap beside the menu, `>3` scroll down 3 times, `v` pull the page down,
/// `_35,42` drag slowly from 35 to 42 percent of the way down the screen and let go, `?X` X has to be
/// on the screen, `?-X` it must not be,
/// `*` open what's playing, `.83,93` tap there (in percent), `=X` type X, `:2` wait 2 seconds.
final class TourSongs: Tour {
    func testTour() {
        tour("""
            home                ^
            home-down           >1
            new-playlist        plus
            songs               ^ | Songs
            songs-down          >2
            songs-menu          Filter
            songs-artist        One Artist…
            songs-of            Mira Sol
            songs-select        ^ | Songs | Select | Glow | Polar Night
            songs-select-menu   More
            song-menu           ^ | Songs | ~Glow
            song-to-playlist    Add to Playlist…
            artists             ^ | Artists
            artist              Kepler
            artist-down         >1
            albums              ^ | Albums
            albums-down         >1
            album               ^ | Albums | Orbit
            album-down          >1
            album-menu          More
            album-song-menu     ! | ~Orbit II
            albums-menu         ^ | Albums | Filter
            albums-year         Year (Newest)
            album-single        ^ | Albums | >1 | Paper Planes
            linked              ^ | Linked
            linked-down         >1
            linked-fold         ^ | Linked | Everywhere
            linked-find         ^ | Linked | v | =glow
            linked-menu         ^ | Linked | More
            linked-rename       Rename…
            linked-color        ^ | Linked | More | Color…
            duplicates          ^ | Duplicates
            search              ^ | Search
            search-found        =or
            songs-select-link   ^ | Songs | Select | Polar Night | Glow | Link
            songs-linked        :3
        """)
    }
}

final class TourLists: Tour {
    func testTour() {
        tour("""
            playlists           ^ | Playlists
            playlist            Night Drive
            playlist-down       >1
            playlist-end        >3
            playlist-missing    1 song can't be found
            playlist-menu       ^ | Playlists | Night Drive | More
            playlist-info       Edit Name and Image
            playlist-song-menu  ^ | Playlists | Night Drive | ~Orbit II
            playlist-edit       ^ | Playlists | Night Drive | Edit | >1 | Taxi
            playlist-add        ^ | Playlists | Night Drive | >4 | Add Music
            playlist-add-find   =home
            playlist-empty      ^ | Playlists | >1 | Empty One
            favorites           ^ | Playlists | Favorite Songs
            favorites-edit      Edit
            smart-added         ^ | Playlists | Recently Added
            smart-most          ^ | Playlists | Most Played
            smart-recent        ^ | Playlists | Recently Played
            smart-never         ^ | Playlists | Never Played
        """)
    }
}

final class TourTabs: Tour {
    func testTour() {
        tour("""
            stats               ^ | Stats
            stats-bar           .50,78
            stats-down          >1
            stats-tops          >2
            stats-more          >3
            stats-habits        >2
            stats-end           >4
            stats-year          ^ | Stats | Year
            stats-artist        Top artist
            stats-artist-down   >1
            stats-song          ^ | Stats | Top song
            server              ^ | Server
            server-sync         Sync,
            server-history      Earlier Versions…
            server-streaming    ^ | Server | Streaming
            server-cache        ^ | Server | Song Cache
            server-iphone       ^ | Server | >1 | iPhone Songs
            server-status       ^ | Server | >1 | Server Status
            server-off          ^ | Server | .85,51
            offline-home        Library
            offline-save        ^ | Server | .85,51 | Library | Playlists | Night Drive | Launch | :5
            offline-playlist    ^ | Server | .85,51 | Library | Playlists | Night Drive
            offline-only        Show only these
            settings            ^ | Settings
            settings-down       >1
            settings-end        >3
            settings-lastfm     ^ | Settings | >1 | Last.fm
        """)
    }
}

final class TourPlaying: Tour {
    func testTour() {
        tour("""
            mini                ^ | Playlists | Night Drive | Launch | :1 | Pause
            now                 *
            now-menu            @More
            now-sleep           Sleep Timer
            up-next             ^ | * | :1 | .83,93 | :1 | ?Continue Playing | ?-History
            up-next-pulled      _35,43 | :1 | ?Continue Playing | ?-History
            up-next-history     _26,62 | :1 | ?History | ?Launch, Kepler
            up-next-back        _62,36 | :1 | ?Continue Playing | ?-History
            up-next-far         _28,60 | _28,60 | _28,60 | _28,60 | :1 | ?History | ?-Continue Playing
            up-next-near        _60,28 | _60,28 | _60,28 | _60,28 | :1 | ?Continue Playing | ?-History
            up-next-past        _26,62 | _64,24 | :1 | ?Continue Playing | ?-History
            up-next-down        >1
            up-next-last        ^ | Playlists | Night Drive | >4 | Golden Hour | :1 | Pause | * | .83,93 | :1 | ?Continue Playing
            up-next-last-back   _35,43 | :1 | ?Continue Playing
            now-group           ^ | Playlists | Night Drive | Orbit II | :1 | Pause | *
            now-quality         FLAC
            queue               ^ | Playlists | Night Drive | Launch | :1 | Pause | >1 | ~Taxi | Play Next | :1 | * | :1 | .83,93 | :1 | ?Queue | ?Taxi | ?-History
            queue-clear         Clear | :1 | ?Continue Playing | ?-Queue
            queue-linked        ^ | Playlists | Night Drive | Orbit II | :1 | Pause | >1 | ~Taxi | Play Next | :1 | * | :1 | .83,93 | :1 | ?Linked Songs | ?-History
            queue-down          _55,30 | :1 | ?Continue Playing
        """)
    }
}

final class TourDark: Tour {
    func testTour() {
        tour("""
            dark-home           ^-theme Dark
            dark-songs          Songs
            dark-album          ^-theme Dark | Albums | City Sleeps
            dark-album-down     >1
            dark-playlist       ^-theme Dark | Playlists | Night Drive
            dark-artist         ^-theme Dark | Artists | Mira Sol
            dark-linked         ^-theme Dark | Linked
            dark-stats          ^-theme Dark | Stats
            dark-server         ^-theme Dark | Server
            dark-settings       ^-theme Dark | Settings
            blue-album          ^-accent Blue -theme Dark | Albums | Salt & Honey
            new-home            ^-server none
            new-server          Server
        """)
    }
}

class Tour: XCTestCase {
    private let app = XCUIApplication()
    private let out = URL(fileURLWithPath: ProcessInfo.processInfo.environment["TOUR_OUT"] ?? NSTemporaryDirectory())

    fileprivate func tour(_ stops: String) {
        continueAfterFailure = true
        let part = String(describing: Self.self).dropFirst("Tour".count).lowercased()
        let lines = stops.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }
        for (i, line) in lines.enumerated() {
            let words = line.split(separator: " ", maxSplits: 1).map(String.init)
            let steps = words.count > 1 ? words[1].components(separatedBy: " | ").map { $0.trimmingCharacters(in: .whitespaces) } : []
            let missed = steps.first { !go($0) }
            Thread.sleep(forTimeInterval: 0.8)
            let file = out.appendingPathComponent("\(part)-\(i < 10 ? "0" : "")\(i)-\(words[0])")
            try? XCUIScreen.main.screenshot().pngRepresentation.write(to: file.appendingPathExtension("png"))
            if let missed {
                print("MISSED \(words[0]): \(missed)")
                try? app.debugDescription.write(to: file.appendingPathExtension("txt"), atomically: true, encoding: .utf8)
            }
        }
    }

    /// Does one step; false when there's nothing to do it with.
    private func go(_ step: String) -> Bool {
        let rest = String(step.dropFirst())
        switch step.first {
        case "^":
            app.terminate()
            // (Set each time: before 3.0.11 the app kept what it was started with.)
            let given = rest.split(separator: " ").map(String.init)
            app.launchArguments = ["-theme", "Light", "-accent", "Purple"] + given
            app.launch()
            Thread.sleep(forTimeInterval: 1.5) // the library and the covers come in
        case ":":
            Thread.sleep(forTimeInterval: Double(rest) ?? 1)
        case ">":
            for _ in 0..<(Int(rest) ?? 1) {
                // Slowly and held at the end, so it stops at the same place every time.
                at(0.5, 0.72).press(forDuration: 0.05, thenDragTo: at(0.5, 0.25), withVelocity: .default, thenHoldForDuration: 0.2)
            }
        case "v" where step == "v":
            at(0.5, 0.4).press(forDuration: 0.05, thenDragTo: at(0.5, 0.6))
        case "_":
            // Slowly, and held at the end: it's let go there, not flung.
            let ends = rest.split(separator: ",").compactMap { Double($0) }
            at(0.5, ends[0] / 100).press(forDuration: 0.05, thenDragTo: at(0.5, ends[1] / 100), withVelocity: .slow, thenHoldForDuration: 0.5)
        case "?":
            if rest.first != "-" { return find(rest, last: false) != nil }
            return !app.staticTexts.matching(NSPredicate(format: "label == %@", String(rest.dropFirst()))).allElementsBoundByIndex.contains { $0.exists && $0.isHittable }
        case ".":
            let place = rest.split(separator: ",").compactMap { Double($0) }
            at(place[0] / 100, place[1] / 100).tap()
        case "*":
            at(0.25, 0.87).tap()
            Thread.sleep(forTimeInterval: 0.7)
        case "<":
            app.navigationBars.buttons.firstMatch.tap()
        case "!":
            at(0.1, 0.5).tap()
        case "=":
            let field = [app.searchFields.firstMatch, app.textFields.firstMatch].first { $0.waitForExistence(timeout: 2) }
            guard let field else { return false }
            field.tap()
            field.typeText(rest)
        case "~":
            guard let it = find(rest, last: false) else { return false }
            it.press(forDuration: 1)
        case "@":
            guard let it = find(rest, last: true) else { return false }
            it.tap()
        default:
            guard let it = find(step, last: false) else { return false }
            it.tap()
        }
        return true
    }

    private func at(_ x: Double, _ y: Double) -> XCUICoordinate { app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)) }

    /// What can be tapped by that name: called just that, else beginning with it.
    private func find(_ name: String, last: Bool) -> XCUIElement? {
        let rules = [NSPredicate(format: "label == %@ OR identifier == %@", name, name), NSPredicate(format: "label BEGINSWITH %@", name)]
        let end = Date().addingTimeInterval(5)
        repeat {
            for rule in rules {
                let found = app.descendants(matching: .any).matching(rule).allElementsBoundByIndex.filter { $0.exists && !$0.frame.isEmpty && app.frame.contains($0.frame.origin) && $0.isHittable }
                // The bars at the bottom come last: what's playing there can be called the same.
                let above = found.filter { $0.frame.midY < app.frame.height * 0.82 }
                if let it = last ? found.last : above.first ?? found.first { return it }
            }
            Thread.sleep(forTimeInterval: 0.3)
        } while Date() < end
        return nil
    }
}
