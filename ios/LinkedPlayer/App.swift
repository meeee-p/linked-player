import SwiftUI

@main
struct LinkedPlayerApp: App {
    @State private var model = AppModel.shared
    @State private var player = Player.shared
    @State private var lastfm = LastFmClient.shared
    @State private var ui = UIState()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .environment(player)
                .environment(lastfm)
                .environment(ui)
                .tint(model.settings.accent.color)
                .preferredColorScheme(model.settings.theme.scheme)
                .task {
                    CrashLog.install()
                    DebugLog.info("app", "Started: server " + (model.server.config == nil ? "not set up" : "connected") +
                        ", Wi-Fi quality \(model.settings.wifiQuality.rawValue), mobile quality \(model.settings.mobileQuality.rawValue)" +
                        ", Last.fm " + (lastfm.isSignedIn ? "signed in" : "signed out"))
                    await model.library.loadDeviceSongs()
                    player.restore()
                    await model.server.syncAll(quiet: true)
                    await lastfm.flush()
                    await lastfm.history.refreshIfDue()
                }
        }
        .onChange(of: phase) { _, now in
            if now == .background {
                DebugLog.info("app", "Went to the background")
                Files.finish()
                model.server.stopWatching()
                // Leaving the app: send plays and changes to the server now.
                Task { await SyncEngine.shared.sync() }
            } else if now == .active {
                DebugLog.info("app", "Opened")
                model.server.watch()
                if let last = SyncEngine.shared.lastSynced, Date().timeIntervalSince(last) > 60 {
                    Task { await SyncEngine.shared.sync() }
                }
                Task { await lastfm.history.refreshIfDue() }
            }
        }
    }
}

struct RootView: View {
    @Environment(UIState.self) private var ui
    @Namespace private var nowPlaying

    var body: some View {
        @Bindable var ui = ui
        TabView(selection: $ui.tab) {
            Tab("Library", systemImage: "music.note.list", value: AppTab.library) {
                LibraryRoot()
            }
            Tab("Stats", systemImage: "chart.bar.xaxis", value: AppTab.stats) {
                StatsRoot()
            }
            Tab("Server", systemImage: "cloud", value: AppTab.server) {
                NavigationStack { ServerView() }
            }
            Tab("Settings", systemImage: "gearshape", value: AppTab.settings) {
                NavigationStack { SettingsView() }
            }
            Tab(value: AppTab.search, role: .search) {
                NavigationStack { SearchView() }
            }
        }
        .tabViewBottomAccessory {
            MiniPlayer()
                .matchedTransitionSource(id: "nowPlaying", in: nowPlaying)
        }
        .tabBarMinimizeBehavior(.onScrollDown)
        // Full screen, growing out of the mini player; pull down to close.
        .fullScreenCover(isPresented: $ui.showNowPlaying) {
            NowPlayingView()
                .navigationTransition(.zoom(sourceID: "nowPlaying", in: nowPlaying))
        }
        .sheet(isPresented: Binding(has: $ui.addingToPlaylist)) {
            AddToPlaylistSheet(songs: ui.addingToPlaylist ?? [], except: ui.addingFrom)
        }
        .overlay(alignment: .bottom) { SnackView() }
        .sheet(isPresented: Binding(get: { CrashLog.lastCrash != nil }, set: { if !$0 { CrashLog.clear() } })) {
            CrashSheet()
        }
    }
}
