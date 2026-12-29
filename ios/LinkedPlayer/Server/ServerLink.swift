import Foundation
import LinkedCore
import Observation

/// The connection to the music server: which one, and bringing in its songs.
@Observable
@MainActor
final class ServerLink {
    @ObservationIgnored private let library: Library

    /// The server, or nil when none is set up. Its password isn't kept, only a token.
    var config: ServerConfig? = UserDefaults.standard.data(forKey: "server").flatMap { try? JSONDecoder().decode(ServerConfig.self, from: $0) } {
        didSet { UserDefaults.standard.set(config.flatMap { try? JSONEncoder().encode($0) }, forKey: "server")
            if config != oldValue {
                reach.reset()
                library.serverAway = false
                checkAgain()
            }
        }
    }
    /// Its song list is coming in.
    private(set) var syncing = false
    private(set) var status: String?

    init(_ library: Library) { self.library = library }

    // MARK: Is the server there?

    @ObservationIgnored private let reach = ServerReach()
    @ObservationIgnored private var watching: Task<Void, Never>?

    /// Checks the server now and keeps an eye on it while the app is open. When it doesn't answer, offline
    /// mode turns on by itself (`Library.serverAway`).
    func watch() {
        watching?.cancel()
        watching = Task {
            while !Task.isCancelled, let c = config {
                let answered = await Subsonic.answers(c)
                guard !Task.isCancelled else { return }
                // Without any connection it says nothing about the server.
                if !library.noConnection, reach.checked(answered: answered) {
                    DebugLog.info("network", reach.unreachable ? "Server can't be reached: offline mode" : "Server reachable again")
                    library.serverAway = reach.unreachable
                }
                try? await Task.sleep(nanoseconds: UInt64(reach.nextCheckMs) * 1_000_000)
            }
        }
    }

    /// The app is closed. What was found out stays until it's opened again, which checks at once.
    func stopWatching() {
        watching?.cancel()
        watching = nil
    }

    /// Something changed (another network, another server): look now instead of at the next turn.
    func checkAgain() { if watching != nil { watch() } }

    /// Downloads the server's song list. [quiet]: without a word on the Server tab.
    func syncSongs(quiet: Bool = false) async {
        guard let c = config, !syncing else { return }
        syncing = true
        if !quiet { status = "Syncing…" }
        defer { syncing = false }
        do {
            let start = Date()
            let found = try await Subsonic.allSongs(c)
            // Disconnected (or connected to another server) meanwhile: these aren't its songs.
            guard config == c else { return }
            DebugLog.info("server", "Library synced: \(found.count) songs in \(Int(Date().timeIntervalSince(start))) s")
            library.setServerSongs(found)
            if !quiet { status = "Up to date: \(songCount(found.count))." }
        } catch {
            guard config == c else { return }
            status = error.localizedDescription
            DebugLog.warn("server", "Library sync failed: \(error.localizedDescription)")
        }
    }

    /// The songs, then your lists.
    func syncAll(quiet: Bool = false) async {
        guard config != nil else { return }
        await syncSongs(quiet: quiet)
        await SyncEngine.shared.sync()
    }

    func connect(url: String, user: String, password: String) async {
        let c = Subsonic.makeConfig(url: url, user: user, password: password)
        status = "Connecting…"
        do {
            _ = try await Subsonic.call(c, "ping")
            // Another server or user: a sync before its songs are here must not name this iPhone's songs by the old ones.
            if let old = config, old.url != c.url || old.user != c.user { library.forgetServerSongs() }
            config = c
            SyncEngine.shared.reset()
            // The song list of the server before this one may still be on its way.
            while syncing { try await Task.sleep(nanoseconds: 200_000_000) }
            await syncAll()
        } catch {
            status = error.localizedDescription
            DebugLog.warn("server", "Couldn't connect: \(error.localizedDescription)")
        }
    }

    func disconnect() {
        config = nil
        SyncEngine.shared.reset()
        status = nil
        library.forgetServerSongs()
    }
}
