import SwiftUI

/// A playlist's songs that can't be found (deleted, moved or retagged): what each was, as far as
/// anything still says, with Remove, and Replace when the library has a song by that name. Same as
/// the Windows (2.2.0) and Android lists. Names come from a play here matched to the scrobble sent
/// for it (within 5 s), then the server for ids it still knows.
struct MissingSongsView: View {
    let playlistId: String
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var names: [String: (String, String, String)] = [:]
    @State private var looking = true

    private var ids: [String] {
        guard let p = model.lists.playlist(playlistId) else { return [] }
        var seen = Set<String>()
        return p.songIds.filter { seen.insert($0).inserted && model.library.song($0) == nil }
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(ids, id: \.self) { id in row(id) }
                } footer: {
                    Text(ids.isEmpty ? "Every song in this playlist can be found now."
                         : "Songs that were deleted, moved or retagged on your server or this iPhone. Their names come from the server (if it still remembers them) or your Last.fm history. Replace swaps in the library's copy; Remove takes them out of the playlist on every device.")
                }
                if looking && !ids.isEmpty {
                    HStack { ProgressView(); Text("Looking up names…").foregroundStyle(.secondary) }
                }
            }
            .navigationTitle("Can't Be Found")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
                if ids.count > 1 {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Remove All", role: .destructive) { model.lists.removeFromPlaylist(playlistId, Set(ids)); dismiss() }
                    }
                }
            }
            .task { await lookUp() }
        }
    }

    private func row(_ id: String) -> some View {
        let plays = model.lists.state.plays.filter { $0.song == id }
        let name = names[id]
        let replace = name.flatMap { n in
            model.library.songs.first { matchKey($0.title) == matchKey(n.0) && (matchKey($0.artist) == matchKey(n.1) || matchKey($0.albumArtist) == matchKey(n.1)) }
        }
        var sub = name.map { [$0.1, $0.2].filter { !$0.isEmpty }.joined(separator: " · ") } ?? "No longer on your server or this iPhone"
        if let last = plays.map(\.start).max() {
            let played = plays.count == 1 ? "played once" : "played \(plays.count) times"
            let date = Date(timeIntervalSince1970: TimeInterval(last)).formatted(date: .abbreviated, time: .omitted)
            sub += " · \(played), last \(date)"
        }
        if let r = replace { sub = "In your library: \(r.album) · " + sub }
        return HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(name?.0 ?? "Unknown song").lineLimit(1)
                Text(sub).font(.caption).foregroundStyle(.secondary).lineLimit(2)
            }
            Spacer()
            if let r = replace {
                Button("Replace") { model.lists.replaceInPlaylist(playlistId, id, with: r.id) }.buttonStyle(.borderless)
            }
            Button("Remove") { model.lists.removeFromPlaylist(playlistId, [id]) }.buttonStyle(.borderless).foregroundStyle(.red)
        }
    }

    private func lookUp() async {
        let wanted = ids
        let starts = Dictionary(grouping: model.lists.state.plays.filter { wanted.contains($0.song) }, by: \.song).mapValues { $0.map(\.start) }
        let history = await Task.detached { LastFmHistory.read().sorted { $0.time < $1.time } }.value
        var found: [String: (String, String, String)] = [:]
        for id in wanted {
            for t in starts[id] ?? [] {
                // The first scrobble at or after t - 5 s; it's this play's if within 5 s of it.
                var lo = 0, hi = history.count
                while lo < hi { let mid = (lo + hi) / 2; if history[mid].time < t - 5 { lo = mid + 1 } else { hi = mid } }
                if lo < history.count && history[lo].time <= t + 5 {
                    found[id] = (history[lo].title, history[lo].artist, history[lo].album)
                    break
                }
            }
        }
        if let c = model.server.config {
            for id in wanted.filter({ found[$0] == nil && !$0.hasPrefix("device") }).prefix(200) {
                if let n = await Subsonic.songName(c, id: id) { found[id] = n }
            }
        }
        names = found
        looking = false
    }
}
