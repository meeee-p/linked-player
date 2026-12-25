import SwiftUI

/// The Settings tab.
struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(LastFmClient.self) private var lastfm

    var body: some View {
        @Bindable var settings = model.settings
        Form {
            Section("Appearance") {
                Picker("Theme", selection: $settings.theme) {
                    ForEach(ThemeMode.allCases) { Text($0.rawValue).tag($0) }
                }
                LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 8), spacing: 8) {
                    ForEach(AccentChoice.allCases) { c in
                        Circle().fill(c.color).frame(width: 30, height: 30)
                            .overlay { if settings.accent == c { Image(systemName: "checkmark").font(.caption.bold()).foregroundStyle(.white) } }
                            .onTapGesture { settings.accent = c; Haptics.tap() }
                            .accessibilityLabel(c.rawValue)
                    }
                }
                .padding(.vertical, 4)
            }
            Section {
                Picker("Volume leveling", selection: $settings.leveling) {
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
                Toggle("Music on this iPhone", isOn: $settings.useDeviceLibrary)
                    .onChange(of: settings.useDeviceLibrary) { _, on in if on { Task { await model.library.loadDeviceSongs() } } }
                if settings.useDeviceLibrary {
                    Note(DeviceLibrary.authorized ? "\(songCount(model.library.deviceSongs.count)) on this iPhone" : "Allow access to your music when asked (or in the iPhone's Settings → Linked).")
                }
                Toggle(isOn: $settings.smartShuffle) {
                    Text("Smart shuffle")
                    Text("Spreads artists out and favors songs you haven't heard in a while.")
                }
                Toggle("Link colors from album art", isOn: $settings.artColors)
                Picker("Sort songs by", selection: $settings.songSort) { ForEach(SongSort.allCases) { Text($0.rawValue).tag($0) } }
                Picker("Sort albums by", selection: $settings.albumSort) { ForEach(AlbumSort.allCases) { Text($0.rawValue).tag($0) } }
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
                LabeledContent("Version", value: appVersion)
                Note("Linked Player: shuffle that keeps your linked songs together and in order.")
            }
            DebugLogSection()
        }
        .navigationTitle("Settings")
    }
}

/// Settings → Debug log: copy the last week's errors and warnings to paste to Claude.
private struct DebugLogSection: View {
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
