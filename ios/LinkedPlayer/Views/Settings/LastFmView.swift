import LinkedCore
import SafariServices
import SwiftUI

/// Settings → Last.fm.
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
                    Note("Your whole Last.fm history can be brought into the Stats tab, next to your plays in Linked Player.")
                }
            } else if !lastfm.isConfigured {
                Text("This build has no Last.fm key, so scrobbling is off.").foregroundStyle(.secondary)
            } else {
                Section {
                    Text("Scrobble what you play, love your favorites, and see all your listening in Listening Stats.").font(.subheadline).foregroundStyle(.secondary)
                    BusyButton("Sign in with Last.fm", busy: lastfm.busy) { Task { await lastfm.signIn() } }
                        .disabled(lastfm.busy)
                    if let s = lastfm.status { Note(s) }
                }
                Section {
                    DisclosureGroup("Use username and password instead", isExpanded: $usePassword) {
                        TextField("Username", text: $user).textContentType(.username).textInputAutocapitalization(.never).autocorrectionDisabled()
                        SecureField("Password", text: $password).textContentType(.password)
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

private struct SafariView: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> SFSafariViewController { SFSafariViewController(url: url) }
    func updateUIViewController(_ vc: SFSafariViewController, context: Context) {}
}
