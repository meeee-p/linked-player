import SwiftUI
import SafariServices
import UIKit
import LinkedCore

// MARK: Server tab

/// Server tab → Sync → Earlier Versions: the daily copies of the sync data (a week) and putting
/// songs back from one. Restoring only adds songs back, so nothing current is lost.
struct SyncHistoryView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var days: [SyncEngine.HistoryDay]? = nil
    @State private var error: String? = nil

    var body: some View {
        NavigationStack {
            List {
                if let error { Text(error).foregroundStyle(.red) }
                if let days {
                    if days.isEmpty {
                        Text("No copies yet. The first sync of each day saves one.").foregroundStyle(.secondary)
                    } else {
                        Section {
                            ForEach(days, id: \.id) { d in
                                NavigationLink(d.day) { SyncHistoryDayView(id: d.id, day: d.day, close: { dismiss() }) }
                            }
                        } footer: {
                            Text("A copy of your playlists, favorites and links from each day, the last 7 days.")
                        }
                    }
                } else if error == nil {
                    ProgressView()
                }
            }
            .navigationTitle("Earlier Versions")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .task {
                do { days = try await SyncEngine.shared.historyDays(model) } catch { self.error = error.localizedDescription }
            }
        }
    }
}

private struct SyncHistoryDayView: View {
    @Environment(AppModel.self) private var model
    let id: String
    let day: String
    let close: () -> Void
    @State private var then: SyncData? = nil
    @State private var error: String? = nil

    var body: some View {
        List {
            if let error { Text(error).foregroundStyle(.red) }
            if let then {
                let now = SyncEngine.shared.lastSyncedData(model)
                Section {
                    let missing = Int(SyncHistory.shared.missingFavorites(now: now, then: then))
                    row("Favorite Songs", "\(songCount(then.favorites.count)) then · " + (missing > 0 ? "\(missing) not favorites now" : "all still there"), missing > 0) {
                        SyncEngine.shared.restore(model, then: then, playlistId: nil)
                    }
                    ForEach(SyncHistory.shared.compare(now: now, then: then), id: \.id) { p in
                        let detail = songCount(Int(p.songsThen)) + " then · " + (p.deleted ? "deleted since" : p.missingNow > 0 ? "\(p.missingNow) not in it now" : "all still there")
                        row(p.name, detail, p.deleted || p.missingNow > 0) {
                            SyncEngine.shared.restore(model, then: then, playlistId: p.id)
                        }
                    }
                } footer: {
                    Text("Restoring puts back the songs a playlist had that day; songs added since stay.")
                }
            } else if error == nil {
                ProgressView()
            }
        }
        .navigationTitle(day)
        .task {
            do { then = try await SyncEngine.shared.historyDay(model, id: id) } catch { self.error = error.localizedDescription }
        }
    }

    private func row(_ name: String, _ detail: String, _ enabled: Bool, restore: @escaping () -> Void) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(name).lineLimit(1)
                Text(detail).font(.footnote).foregroundStyle(.secondary)
            }
            Spacer()
            Button("Restore") { restore(); close() }
                .buttonStyle(.borderless)
                .disabled(!enabled)
        }
    }
}

struct ServerView: View {
    @Environment(AppModel.self) private var model
    @State private var url = ""
    @State private var user = ""
    @State private var password = ""
    @State private var connecting = false

    var body: some View {
        @Bindable var model = model
        Form {
            if let c = model.server {
                Section {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Connected as \(c.user)").font(.headline)
                        Text(c.url).font(.subheadline).foregroundStyle(.secondary)
                        Text("\(songCount(model.serverSongs.count)) from the server").font(.subheadline).foregroundStyle(.secondary)
                    }
                    Button {
                        Task { await model.syncLibrary(); await SyncEngine.shared.sync(model) }
                    } label: {
                        HStack { Text("Sync Now"); Spacer(); if model.librarySyncing { ProgressView() } }
                    }
                    .disabled(model.librarySyncing)
                    if let s = model.libraryStatus { Text(s).font(.footnote).foregroundStyle(.secondary) }
                    Button("Disconnect", role: .destructive) { model.disconnect() }
                }
                Section {
                    Toggle("Offline mode", isOn: $model.offlineManual)
                    if model.noConnection { Text("On now: there's no connection.").font(.footnote).foregroundStyle(.secondary) }
                } header: {
                    Text("Offline Mode")
                } footer: {
                    Text("Only shows and plays songs you have without a connection: the iPhone's own songs and songs saved in the song cache. Turns on by itself when there's no connection.")
                }
                // The details, each on its own page (like Settings).
                Section {
                    NavigationLink { ServerSyncView() } label: { LabeledContent("Sync", value: syncSummary) }
                    NavigationLink { StreamingView() } label: {
                        LabeledContent("Streaming", value: "Wi-Fi \(model.wifiQuality.label) · mobile \(model.mobileQuality.label)")
                    }
                    NavigationLink { SongCacheView() } label: { LabeledContent("Song Cache", value: "\(StreamCache.usedMB) MB") }
                    NavigationLink { IPhoneSongsView() } label: { Text("iPhone Songs") }
                    NavigationLink {
                        Form { ServerStatusSection(config: c) }.navigationTitle("Server Status")
                    } label: { Text("Server Status") }
                }
            } else {
                Section {
                    Text("Stream your own music from your Navidrome (or other Subsonic) server. Use its Tailscale Funnel address (https://…ts.net), so it works without Tailscale on this iPhone.")
                        .font(.subheadline).foregroundStyle(.secondary)
                    TextField("Server address", text: $url).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    TextField("Username", text: $user).textInputAutocapitalization(.never).autocorrectionDisabled()
                    SecureField("Password", text: $password)
                    Button {
                        connecting = true
                        Task {
                            await model.connect(url: url, user: user, password: password)
                            password = ""
                            connecting = false
                        }
                    } label: {
                        HStack { Text("Connect"); Spacer(); if connecting { ProgressView() } }
                    }
                    .disabled(connecting || url.isEmpty || user.isEmpty || password.isEmpty)
                    if let s = model.libraryStatus { Text(s).font(.footnote).foregroundStyle(.secondary) }
                } footer: {
                    Text("Your password isn't saved; the app keeps a secure token instead.")
                }
            }
        }
        .navigationTitle("Server")
    }

    private var syncSummary: String {
        _ = model.syncTick
        if !SyncEngine.enabled { return "Off" }
        if SyncEngine.shared.syncing { return "Syncing…" }
        if SyncEngine.lastError != nil { return "Didn't sync" }
        if let d = SyncEngine.lastSynced { return agoText(d) }
        return "Not synced yet"
    }
}

/// Server tab → Sync.
struct ServerSyncView: View {
    @Environment(AppModel.self) private var model
    @State private var syncOn = SyncEngine.enabled
    @State private var showHistory = false

    var body: some View {
        Form {
            Section {
                Toggle("Keep in sync through the server", isOn: $syncOn)
                    .onChange(of: syncOn) { _, on in
                        SyncEngine.enabled = on
                        if on { Task { await SyncEngine.shared.sync(model) } }
                    }
                if syncOn {
                    Button {
                        Task { await SyncEngine.shared.sync(model) }
                    } label: {
                        HStack {
                            VStack(alignment: .leading) {
                                Text("Sync Now")
                                Text(syncStatus).font(.footnote).foregroundStyle(SyncEngine.lastError != nil && !SyncEngine.shared.syncing ? Color.red : Color.secondary)
                            }
                            Spacer()
                            if SyncEngine.shared.syncing { ProgressView() }
                        }
                    }
                    .id(model.syncTick)
                    Button("Earlier Versions…") { showHistory = true }
                }
            } header: {
                Text("Sync")
            } footer: {
                Text("Favorites, playlists, links, play counts and History stay the same as on your Android phone. They're kept on your server in a hidden playlist called \"\(Subsonic.syncPlaylist)\", with a copy each day for a week (Earlier Versions) to bring back a playlist or favorites that lost songs.")
            }
        }
        .navigationTitle("Sync")
        .sheet(isPresented: $showHistory) { SyncHistoryView() }
    }

    private var syncStatus: String {
        _ = model.syncTick
        if SyncEngine.shared.syncing { return "Syncing…" }
        if let e = SyncEngine.lastError { return e }
        if let d = SyncEngine.lastSynced { return "Last synced " + agoText(d) }
        return "Not synced yet"
    }
}

/// Server tab → Streaming.
struct StreamingView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        Form {
            Section("Streaming Quality on Wi-Fi") {
                Picker("Wi-Fi", selection: $model.wifiQuality) {
                    ForEach(StreamQuality.allCases) { Text($0.label).tag($0) }
                }
                .pickerStyle(.inline).labelsHidden()
            }
            Section {
                Picker("Mobile Data", selection: $model.mobileQuality) {
                    ForEach(StreamQuality.allCases) { Text($0.label).tag($0) }
                }
                .pickerStyle(.inline).labelsHidden()
            } header: {
                Text("Streaming Quality on Mobile Data")
            } footer: {
                Text("If this iPhone can't play an original file, it plays as MP3 320 instead.")
            }
        }
        .navigationTitle("Streaming")
    }
}

/// Server tab → Song Cache.
struct SongCacheView: View {
    @State private var cacheMB = StreamCache.limitMB
    @State private var cacheNote = ""

    var body: some View {
        Form {
            Section {
                Picker("Cache size", selection: $cacheMB) {
                    ForEach([500, 1024, 2048, 5120, 0], id: \.self) { mb in Text(mb == 0 ? "No limit" : mb < 1024 ? "\(mb) MB" : "\(mb / 1024) GB").tag(mb) }
                }
                .onChange(of: cacheMB) { _, mb in StreamCache.limitMB = mb; cacheNote = cacheText() }
                Button("Clear Cache", role: .destructive) { StreamCache.clear(); cacheNote = cacheText() }
                Text(cacheNote).font(.footnote).foregroundStyle(.secondary)
            } header: {
                Text("Song Cache")
            } footer: {
                Text("The next songs in Up Next are saved ahead of time, so they start at once and play again without using data. The oldest go first when it's full (with No limit: when the iPhone has less than 2 GB free).")
            }
        }
        .navigationTitle("Song Cache")
        .onAppear { cacheNote = cacheText() }
    }

    private func cacheText() -> String {
        "\(songCount(StreamCache.count)) saved · \(StreamCache.usedMB) MB"
    }
}

/// Server tab → iPhone Songs: hiding server copies, playing the better copy.
struct IPhoneSongsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        Form {
            Section {
                Toggle("Hide server copies of iPhone songs", isOn: $model.hideCopies)
                Toggle("Play the better copy", isOn: $model.preferBetterCopy)
                if model.hideCopies && model.hiddenCopies > 0 {
                    Text("\(model.hiddenCopies) server songs are also on this iPhone, so only the iPhone's copy is shown.").font(.footnote).foregroundStyle(.secondary)
                }
            } header: {
                Text("Library")
            } footer: {
                Text("Play the better copy: when this iPhone's copy is compressed (AAC or MP3) and your server has the song lossless (FLAC, ALAC…), the server's copy plays instead, while streaming quality is Original.")
            }
        }
        .navigationTitle("iPhone Songs")
    }
}

// MARK: Last.fm (in Settings)

/// Server tab → Server Status: is it up, what it is, how much music, when it last scanned.
struct ServerStatusSection: View {
    let config: ServerConfig
    @State private var status: Subsonic.Status?
    @State private var error: String?
    @State private var checking = false
    @State private var note: String?

    var body: some View {
        Section {
            HStack {
                Circle().fill(error != nil ? Color.red : (status != nil ? Color.green : Color.secondary)).frame(width: 10, height: 10)
                Text(error != nil ? "Not reachable" : status.map { "Online · answers in \($0.pingMs) ms" } ?? "Checking…")
                Spacer()
                if checking { ProgressView() }
            }
            if let error { Text(error).font(.footnote).foregroundStyle(.red) }
            if let st = status {
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(st.software) \(st.version)")
                    if st.songs > 0 { Text("\(songCount(st.songs)) on the server" + (st.folders > 0 ? " in \(st.folders) folders" : "")) }
                    if st.scanning { Text("Scanning for new music now…") }
                    else if let d = st.lastScan { Text("Last scanned " + agoText(d)) }
                }
                .font(.footnote).foregroundStyle(.secondary)
            }
            Button("Check Again") { Task { await check() } }
            Button("Scan for New Music") {
                Task {
                    do {
                        try await Subsonic.startScan(config)
                        DebugLog.info("server", "Asked the server to scan")
                        note = "Scanning the server's music…"
                    } catch { note = (error as? SubsonicError)?.message ?? error.localizedDescription }
                    try? await Task.sleep(nanoseconds: 3_000_000_000)
                    await check()
                }
            }
            if let note { Text(note).font(.footnote).foregroundStyle(.secondary) }
        } header: {
            Text("Server Status")
        } footer: {
            Text("Scan for New Music asks the server to look for songs you've uploaded (admin users only). Then Sync Now brings them in.")
        }
        .task(id: config.url) { await check() }
    }

    private func check() async {
        if checking { return }
        checking = true
        do { status = try await Subsonic.status(config); error = nil }
        catch { self.error = (error as? SubsonicError)?.message ?? error.localizedDescription }
        checking = false
    }
}

struct LastFmView: View {
    @Environment(LastFmClient.self) private var lastfm
    @State private var user = ""
    @State private var password = ""
    @State private var usePassword = false

    var body: some View {
        @Bindable var lastfm = lastfm
        Form {
            if let name = lastfm.user, lastfm.isSignedIn {
                Section {
                    Text("Signed in as \(name)").font(.headline)
                    if lastfm.pendingCount > 0 {
                        Button("Send \(lastfm.pendingCount) Waiting Scrobbles") { Task { await lastfm.flush() } }
                    } else {
                        Text("All scrobbles sent").foregroundStyle(.secondary)
                    }
                    Button("Sign Out", role: .destructive) { lastfm.signOut() }
                }
                Section {
                    Picker("After playing", selection: $lastfm.scrobblePercent) {
                        ForEach([25, 50, 75, 90], id: \.self) { Text("\($0)%").tag($0) }
                    }
                    Picker("…or after", selection: $lastfm.scrobbleMinutes) {
                        ForEach([1, 2, 4, 0], id: \.self) { Text($0 == 0 ? "No limit" : "\($0) min").tag($0) }
                    }
                    Picker("Skip songs this short or shorter", selection: $lastfm.scrobbleShortest) {
                        ForEach([30, 60, 120], id: \.self) { Text($0 % 60 == 0 ? "\($0 / 60) min" : "\($0) s").tag($0) }
                    }
                } header: {
                    Text("When to scrobble")
                } footer: {
                    Text(ScrobbleChoices.shared.describe(percent: Int32(lastfm.scrobblePercent), minutes: Int32(lastfm.scrobbleMinutes), shortestSec: Int32(lastfm.scrobbleShortest)))
                }
                Section {
                    Toggle("Love favorites on Last.fm", isOn: $lastfm.loveFavorites)
                } footer: {
                    Text("Favoriting a song also marks it as loved on your Last.fm profile.")
                }
                Section {
                    Text("Your whole Last.fm history can be brought into the Stats tab, next to your plays in Linked Player.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            } else if !lastfm.isConfigured {
                Text("This build has no Last.fm key, so scrobbling is off.").foregroundStyle(.secondary)
            } else {
                Section {
                    Text("Scrobble what you play, love your favorites, and see all your listening in Listening Stats.").font(.subheadline).foregroundStyle(.secondary)
                    Button {
                        Task { await lastfm.signIn() }
                    } label: {
                        HStack { Text("Sign in with Last.fm"); Spacer(); if lastfm.busy { ProgressView() } }
                    }
                    .disabled(lastfm.busy)
                    if let s = lastfm.status { Text(s).font(.footnote).foregroundStyle(.secondary) }
                }
                Section {
                    DisclosureGroup("Use username and password instead", isExpanded: $usePassword) {
                        TextField("Username", text: $user).textInputAutocapitalization(.never).autocorrectionDisabled()
                        SecureField("Password", text: $password)
                        Button("Sign In") { Task { await lastfm.signIn(user: user, password: password); password = "" } }
                            .disabled(user.isEmpty || password.isEmpty || lastfm.busy)
                    }
                }
            }
        }
        .navigationTitle("Last.fm")
        .sheet(isPresented: Binding(get: { lastfm.signInURL != nil }, set: { if !$0 { lastfm.signInURL = nil } })) {
            if let url = lastfm.signInURL { SafariView(url: url).ignoresSafeArea() }
        }
    }
}

struct SafariView: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> SFSafariViewController { SFSafariViewController(url: url) }
    func updateUIViewController(_ vc: SFSafariViewController, context: Context) {}
}

// MARK: Settings tab

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(LastFmClient.self) private var lastfm

    var body: some View {
        @Bindable var model = model
        Form {
            Section("Appearance") {
                Picker("Theme", selection: $model.theme) {
                    ForEach(ThemeMode.allCases) { Text($0.rawValue).tag($0) }
                }
                LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 8), spacing: 8) {
                    ForEach(AccentChoice.allCases) { c in
                        Circle().fill(c.color).frame(width: 30, height: 30)
                            .overlay { if model.accent == c { Image(systemName: "checkmark").font(.caption.bold()).foregroundStyle(.white) } }
                            .onTapGesture { model.accent = c; Haptics.tap() }
                            .accessibilityLabel(c.rawValue)
                    }
                }
                .padding(.vertical, 4)
            }
            Section {
                Picker("Volume leveling", selection: $model.leveling) {
                    Text("Off").tag("Off")
                    Text("By song").tag("Track")
                    Text("By album").tag("Album")
                }
            } header: {
                Text("Sound")
            } footer: {
                Text("Evens out loud and quiet songs, using the ReplayGain numbers your server read from your files' tags. It can only turn loud songs down. Songs without those tags play as they are.")
            }
            Section {
                Toggle("Music on this iPhone", isOn: $model.useDeviceLibrary)
                    .onChange(of: model.useDeviceLibrary) { _, on in if on { Task { await model.loadDeviceLibrary() } } }
                if model.useDeviceLibrary {
                    Text(DeviceLibrary.authorized ? "\(songCount(model.deviceSongs.count)) on this iPhone" : "Allow access to your music when asked (or in the iPhone's Settings → Linked).")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Toggle(isOn: $model.smartShuffle) {
                    Text("Smart shuffle")
                    Text("Spreads artists out and favors songs you haven't heard in a while.")
                }
                Toggle("Link colors from album art", isOn: $model.artColors)
                Picker("Sort songs by", selection: $model.songSort) { ForEach(SongSort.allCases) { Text($0.rawValue).tag($0) } }
                Picker("Sort albums by", selection: $model.albumSort) { ForEach(AlbumSort.allCases) { Text($0.rawValue).tag($0) } }
            } header: {
                Text("Library")
            } footer: {
                Text("Songs synced from iTunes or Finder play here too. Songs from an Apple Music subscription can't be played by other apps.")
            }
            Section {
                NavigationLink { LastFmView() } label: {
                    HStack {
                        Label("Last.fm", systemImage: "dot.radiowaves.left.and.right")
                        Spacer()
                        Text(lastfm.isSignedIn ? (lastfm.user ?? "") : "Not signed in").foregroundStyle(.secondary)
                    }
                }
            } footer: {
                Text("Scrobble what you play and love your favorites.")
            }
            Section("About") {
                LabeledContent("Version", value: "\(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "") (build \(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""))")
                Text("Linked Player: shuffle that keeps your linked songs together and in order.").font(.footnote).foregroundStyle(.secondary)
            }
            DebugLogSection()
        }
        .navigationTitle("Settings")
    }
}

// MARK: Crash reports

/// Keeps a note when the app crashes (Objective-C exceptions), shown with Copy on the next start.
enum CrashLog {
    private static let key = "lastCrash"
    static var lastCrash: String? { UserDefaults.standard.string(forKey: key) }
    static func clear() { UserDefaults.standard.removeObject(forKey: key) }

    static func install() {
        NSSetUncaughtExceptionHandler { e in
            let text = "\(e.name.rawValue): \(e.reason ?? "")\n" + e.callStackSymbols.prefix(40).joined(separator: "\n")
            UserDefaults.standard.set(text, forKey: "lastCrash")
            UserDefaults.standard.synchronize()
        }
    }
}

struct CrashSheet: View {
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            ScrollView {
                Text(CrashLog.lastCrash ?? "").font(.caption.monospaced()).padding()
            }
            .navigationTitle("Linked Player Crashed")
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("Copy") { UIPasteboard.general.string = CrashLog.lastCrash } }
                ToolbarItem(placement: .confirmationAction) { Button("Close") { CrashLog.clear(); dismiss() } }
            }
        }
    }
}


/// Settings → Debug log: copy the last week's errors and warnings to paste to Claude.
struct DebugLogSection: View {
    @State private var note: String? = nil
    @State private var confirmClear = false

    var body: some View {
        Section {
            Button("Copy Debug Log") {
                let text = DebugLog.text()
                UIPasteboard.general.string = text
                note = "Copied \(text.split(separator: "\n").count) lines. Paste them to Claude."
                Haptics.tap()
            }
            Button("Clear Debug Log", role: .destructive) { confirmClear = true }
        } header: {
            Text("Debug Log")
        } footer: {
            Text(note ?? "Errors and warnings from the last week (playback, server, sync, Last.fm), for when something goes wrong. Passwords, tokens and server addresses are left out.")
        }
        .confirmationDialog("Clear the debug log?", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("Clear", role: .destructive) { DebugLog.clear(); note = "Cleared." }
        }
    }
}
