import SwiftUI

/// What's open on screen, shared by every view.
@Observable
@MainActor
final class UIState {
    var showNowPlaying = false
    /// Now Playing shows Up Next (the queue) in place of the big cover.
    var showUpNext = false
    /// Songs waiting for "Add to playlist…" to pick a playlist.
    var addToPlaylist: [Song]? = nil
    var addToPlaylistExcept: String? = nil
    /// A Library page to open from elsewhere (Now Playing → album, artist).
    var libraryPath: [Route] = []
    /// Pages open in the Stats tab (a song's, an artist's, a period's).
    var statsPath: [StatsRoute] = []
    var tab: AppTab = .library
}

enum AppTab: Hashable { case library, stats, server, settings, search }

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
                .tint(model.accent.color)
                .preferredColorScheme(model.theme.scheme)
                .task {
                    CrashLog.install()
                    DebugLog.info("app", "Started: server " + (model.server == nil ? "not set up" : "connected") +
                        ", Wi-Fi quality \(model.wifiQuality.rawValue), mobile quality \(model.mobileQuality.rawValue)" +
                        ", Last.fm " + (lastfm.isSignedIn ? "signed in" : "signed out"))
                    await model.loadDeviceLibrary()
                    player.restore()
                    if model.server != nil {
                        await model.syncLibrary(quiet: true)
                        await SyncEngine.shared.sync(model)
                    }
                    await lastfm.flush()
                    await lastfm.refreshIfDue()
                }
        }
        .onChange(of: phase) { _, now in
            if now == .background { DebugLog.info("app", "Went to the background") }
            if now == .active { DebugLog.info("app", "Opened") }
            if now == .background {
                // Leaving the app: send plays and changes to the server now.
                Task { await SyncEngine.shared.sync(model) }
            } else if now == .active {
                if let last = SyncEngine.lastSynced, Date().timeIntervalSince(last) > 60 {
                    Task { await SyncEngine.shared.sync(model) }
                }
                Task { await lastfm.refreshIfDue() }
            }
        }
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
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
        .sheet(isPresented: Binding(get: { ui.addToPlaylist != nil }, set: { if !$0 { ui.addToPlaylist = nil } })) {
            AddToPlaylistSheet(songs: ui.addToPlaylist ?? [], except: ui.addToPlaylistExcept)
        }
        .overlay(alignment: .bottom) { SnackView() }
        .sheet(isPresented: Binding(get: { CrashLog.lastCrash != nil }, set: { if !$0 { CrashLog.clear() } })) {
            CrashSheet()
        }
    }
}

/// A short message at the bottom, gone after a couple of seconds.
struct SnackView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let text = model.snack {
            Text(text)
                .font(.subheadline.weight(.medium))
                .padding(.horizontal, 18).padding(.vertical, 12)
                .glassEffect(.regular, in: .capsule)
                .padding(.bottom, 120)
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .task(id: text) {
                    try? await Task.sleep(nanoseconds: 2_200_000_000)
                    withAnimation { model.snack = nil }
                }
                .onTapGesture { withAnimation { model.snack = nil } }
                .animation(.spring, value: model.snack)
        }
    }
}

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
