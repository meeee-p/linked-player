import SwiftUI

extension View {
    /// Asks for a name while [asking], and makes a playlist with it ([songs] in it).
    func newPlaylist(_ asking: Binding<Bool>, songs: [Song] = [], made: @escaping () -> Void = {}) -> some View {
        modifier(NewPlaylist(asking: asking, songs: songs, made: made))
    }
}

private struct NewPlaylist: ViewModifier {
    @Binding var asking: Bool
    let songs: [Song]
    let made: () -> Void
    @Environment(AppModel.self) private var model
    @State private var name = ""

    func body(content: Content) -> some View {
        content.alert("New Playlist", isPresented: $asking) {
            TextField("Name", text: $name)
            Button("Create") {
                model.lists.createPlaylist(name: name, songIds: songs.map(\.id))
                name = ""
                made()
            }
            Button("Cancel", role: .cancel) { name = "" }
        }
    }
}

/// "Add to Playlist…": pick a playlist, or make a new one with these songs.
struct AddToPlaylistSheet: View {
    let songs: [Song]
    var except: String?
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var naming = false

    var body: some View {
        NavigationStack {
            List {
                Button { naming = true } label: { Label("New Playlist…", systemImage: "plus") }
                ForEach(model.lists.sortedPlaylists.filter { $0.id != except }) { p in
                    Button {
                        model.lists.addToPlaylist(p.id, songs.map(\.id))
                        dismiss()
                    } label: {
                        HStack(spacing: 12) {
                            PlaylistArtView(playlist: p, size: 44)
                            VStack(alignment: .leading) {
                                Text(p.name).foregroundStyle(.primary)
                                Text(songCount(p.songIds.count)).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
            .navigationTitle(songs.count == 1 ? "Add to Playlist" : "Add \(songs.count) Songs")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .newPlaylist($naming, songs: songs) { dismiss() }
        }
        .presentationDetents([.medium, .large])
    }
}
