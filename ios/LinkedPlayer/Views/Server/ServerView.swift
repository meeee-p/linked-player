import SwiftUI

/// The Server tab: connecting, and a page for each part of it.
struct ServerView: View {
    @Environment(AppModel.self) private var model
    private let sync = SyncEngine.shared
    @State private var url = ""
    @State private var user = ""
    @State private var password = ""
    @State private var connecting = false

    var body: some View {
        @Bindable var settings = model.settings
        Form {
            if let c = model.server.config {
                Section {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Connected as \(c.user)").font(.headline)
                        Text(c.url).font(.subheadline).foregroundStyle(.secondary)
                        Text("\(songCount(model.library.serverSongs.count)) from the server").font(.subheadline).foregroundStyle(.secondary)
                    }
                    BusyButton("Sync Now", busy: model.server.syncing) { Task { await model.server.syncAll() } }
                        .disabled(model.server.syncing)
                    if let s = model.server.status { Note(s) }
                    Button("Disconnect", role: .destructive) { model.server.disconnect() }
                }
                Section {
                    Toggle("Offline mode", isOn: $settings.offline)
                    if model.library.noConnection { Note("On now: there's no connection.") } else if model.library.serverAway { Note("On now: your server can't be reached.") }
                } header: {
                    Text("Offline Mode")
                } footer: {
                    Text("Only shows and plays songs you have without a connection: the iPhone's own songs and songs saved in the song cache. Turns on by itself when there's no connection or your server can't be reached.")
                }
                // The details, each on its own page (like Settings).
                Section {
                    NavigationLink { ServerSyncView() } label: { LabeledContent("Sync", value: syncSummary) }
                    NavigationLink { StreamingView() } label: {
                        LabeledContent("Streaming", value: "Wi-Fi \(model.settings.wifiQuality.label) · mobile \(model.settings.mobileQuality.label)")
                    }
                    NavigationLink { SongCacheView() } label: { LabeledContent("Song Cache", value: "\(StreamCache.usedMB) MB") }
                    NavigationLink("iPhone Songs") { IPhoneSongsView() }
                    NavigationLink("Server Status") { ServerStatusView(config: c) }
                }
            } else {
                Section {
                    Text("Stream your own music from your Navidrome (or other Subsonic) server. Use its Tailscale address (https://…ts.net), and keep the Tailscale app switched on.")
                        .font(.subheadline).foregroundStyle(.secondary)
                    TextField("Server address", text: $url).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    TextField("Username", text: $user).textContentType(.username).textInputAutocapitalization(.never).autocorrectionDisabled()
                    SecureField("Password", text: $password).textContentType(.password)
                    BusyButton("Connect", busy: connecting) {
                        connecting = true
                        Task {
                            await model.server.connect(url: url, user: user, password: password)
                            password = ""
                            connecting = false
                        }
                    }
                    .disabled(connecting || url.isEmpty || user.isEmpty || password.isEmpty)
                    if let s = model.server.status { Note(s) }
                } footer: {
                    Text("Your password isn't saved; the app keeps a secure token instead.")
                }
            }
        }
        .navigationTitle("Server")
    }

    private var syncSummary: String {
        if !sync.enabled { return "Off" }
        if sync.syncing { return "Syncing…" }
        if sync.lastError != nil { return "Didn't sync" }
        return sync.lastSynced.map(agoText) ?? "Not synced yet"
    }
}

/// Server tab → Sync.
private struct ServerSyncView: View {
    @State private var sync = SyncEngine.shared
    @State private var showHistory = false

    var body: some View {
        Form {
            Section {
                Toggle("Keep in sync through the server", isOn: $sync.enabled)
                    .onChange(of: sync.enabled) { _, on in if on { syncNow() } }
                if sync.enabled {
                    BusyButton(busy: sync.syncing, action: syncNow) {
                        VStack(alignment: .leading) {
                            Text("Sync Now")
                            Text(status).font(.footnote).foregroundStyle(sync.lastError != nil && !sync.syncing ? Color.red : Color.secondary)
                        }
                    }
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

    private func syncNow() { Task { await sync.sync() } }

    private var status: String {
        if sync.syncing { return "Syncing…" }
        return sync.lastError ?? sync.lastSynced.map { "Last synced " + agoText($0) } ?? "Not synced yet"
    }
}

/// Server tab → Streaming.
private struct StreamingView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var settings = model.settings
        Form {
            Section("Streaming Quality on Wi-Fi") { qualities($settings.wifiQuality) }
            Section {
                qualities($settings.mobileQuality)
            } header: {
                Text("Streaming Quality on Mobile Data")
            } footer: {
                Text("If this iPhone can't play an original file, it plays as MP3 320 instead.")
            }
        }
        .navigationTitle("Streaming")
    }

    private func qualities(_ chosen: Binding<StreamQuality>) -> some View {
        Picker("Quality", selection: chosen) {
            ForEach(StreamQuality.allCases) { Text($0.label).tag($0) }
        }
        .pickerStyle(.inline).labelsHidden()
    }
}

/// Server tab → Song Cache.
private struct SongCacheView: View {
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
                Note(cacheNote)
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
private struct IPhoneSongsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var settings = model.settings
        Form {
            Section {
                Toggle("Hide server copies of iPhone songs", isOn: $settings.hideCopies)
                Toggle("Play the better copy", isOn: $settings.preferBetterCopy)
                if model.settings.hideCopies && model.library.hiddenCopies > 0 {
                    Note("\(model.library.hiddenCopies) server songs are also on this iPhone, so only the iPhone's copy is shown.")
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

/// Server tab → Server Status: is it up, what it is, how much music, when it last scanned.
struct ServerStatusView: View {
    let config: ServerConfig
    @State private var status: Subsonic.Status?
    @State private var error: String?
    @State private var checking = false
    @State private var note: String?

    var body: some View {
        Form {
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
                        } catch { note = error.localizedDescription }
                        try? await Task.sleep(nanoseconds: 3_000_000_000)
                        await check()
                    }
                }
                if let note { Note(note) }
            } header: {
                Text("Server Status")
            } footer: {
                Text("Scan for New Music asks the server to look for songs you've uploaded (admin users only). Then Sync Now brings them in.")
            }
        }
        .navigationTitle("Server Status")
        .task(id: config.url) { await check() }
    }

    private func check() async {
        if checking { return }
        checking = true
        do { status = try await Subsonic.status(config); error = nil }
        catch { self.error = error.localizedDescription }
        checking = false
    }
}
