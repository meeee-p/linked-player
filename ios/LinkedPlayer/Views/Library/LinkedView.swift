import LinkedCore
import SwiftUI

/// Library → Linked: every linked group, everywhere and in each playlist.
struct LinkedView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    /// Sections folded away (Everywhere and playlists), remembered between launches.
    @AppStorage("linkedCollapsed") private var collapsedText = ""
    @State private var coloring: (LinkGroup, String?)? = nil
    @State private var renaming: (LinkGroup, String?)? = nil
    @State private var newName = ""
    /// The search box: group names, song titles and artists (every typed word must be there).
    @State private var query = ""

    private var searching: Bool { !query.trimmingCharacters(in: .whitespaces).isEmpty }
    private func matching(_ groups: [LinkGroup]) -> [LinkGroup] {
        guard searching else { return groups }
        return groups.filter { g in
            let songs = model.library.songs(g.songIds)
            return LinkedNames.shared.matches(query: query, name: g.name, titles: songs.map(\.title), artists: songs.map(\.artist))
        }
    }
    private func name(_ g: LinkGroup) -> String {
        LinkedNames.shared.shown(name: g.name, titles: model.library.songs(g.songIds).map(\.title))
    }
    private func isOpen(_ key: String) -> Bool { searching || !collapsed.contains(key) }

    private var collapsed: Set<String> { Set(collapsedText.split(separator: "\n").map(String.init)) }
    private func toggle(_ key: String) {
        var c = collapsed
        if c.contains(key) { c.remove(key) } else { c.insert(key) }
        withAnimation { collapsedText = c.sorted().joined(separator: "\n") }
        Haptics.tap()
    }

    var body: some View {
        let library = matching(model.lists.state.groups)
        let playlistsWithLinks = model.lists.sortedPlaylists.filter { !matching(model.lists.groups(for: $0.id)).isEmpty }
        List {
            if searching && library.isEmpty && playlistsWithLinks.isEmpty {
                Text("No linked groups match. The search looks at group names, song titles and artists.")
                    .foregroundStyle(.secondary)
            } else if model.lists.state.groups.isEmpty && playlistsWithLinks.isEmpty {
                Text("Link songs that belong together (an intro and the next track, a suite): on Songs or in a playlist, tap Select, pick them in order, then Link. Shuffle keeps them together and in order.")
                    .foregroundStyle(.secondary)
            }
            if !library.isEmpty {
                area("Everywhere", key: "everywhere", count: library.count)
                if isOpen("everywhere") {
                    ForEach(library) { g in groupSection(g, playlistId: nil) }
                }
            }
            ForEach(playlistsWithLinks) { p in
                let groups = matching(model.lists.groups(for: p.id))
                area("In \u{201C}\(p.name)\u{201D}", key: p.id, count: groups.count)
                if isOpen(p.id) {
                    ForEach(groups) { g in groupSection(g, playlistId: p.id) }
                }
            }
        }
        .navigationTitle("Linked")
        .searchable(text: $query, prompt: "Search groups and songs")
        .alert("Rename Linked Group", isPresented: Binding(has: $renaming)) {
            TextField(renaming.map { LinkedNames.shared.auto(titles: model.library.songs($0.0.songIds).map(\.title)) } ?? "", text: $newName)
            Button("Rename") { if let r = renaming { model.lists.renameGroup(groupId: r.0.id, name: newName, playlistId: r.1) } }
            if renaming?.0.name != nil {
                Button("Use Automatic Name") { if let r = renaming { model.lists.renameGroup(groupId: r.0.id, name: nil, playlistId: r.1) } }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Leave it empty to name the group after its songs.")
        }
        .environment(\.editMode, .constant(.active))
        .sheet(isPresented: Binding(has: $coloring)) {
            if let c = coloring { GroupColorSheet(group: c.0, playlistId: c.1) }
        }
    }

    private func startRename(_ g: LinkGroup, _ playlistId: String?) {
        newName = g.name ?? ""
        renaming = (g, playlistId)
    }

    /// A section title: tap to show or hide its groups.
    private func area(_ title: String, key: String, count: Int) -> some View {
        Section {
        } header: {
            Button { toggle(key) } label: {
                HStack {
                    Text(title).font(.title3.bold()).foregroundStyle(.primary).lineLimit(1)
                    Text(count == 1 ? "1 group" : "\(count) groups").font(.subheadline).foregroundStyle(.secondary)
                    Spacer()
                    Image(systemName: "chevron.right").foregroundStyle(.secondary)
                        .rotationEffect(.degrees(collapsed.contains(key) ? 0 : 90))
                }
                .textCase(nil)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }

    private func groupSection(_ g: LinkGroup, playlistId: String?) -> some View {
        Section {
            ForEach(model.library.songs(g.songIds)) { song in
                SongRow(song: song, playlistId: playlistId, grouped: true) {
                    player.play(model.library.songs(g.songIds), startAt: g.songIds.firstIndex(of: song.id) ?? 0, playlistId: playlistId)
                }
            }
            .onMove { from, to in model.lists.moveInGroup(groupId: g.id, from: from, to: to, playlistId: playlistId) }
        } header: {
            HStack {
                Button { coloring = (g, playlistId) } label: {
                    Circle().fill(groupColor(g, model)).frame(width: 14, height: 14)
                }
                .buttonStyle(.plain)
                Button { startRename(g, playlistId) } label: {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(name(g)).font(.subheadline.weight(.semibold)).foregroundStyle(.primary).lineLimit(1)
                        Text(songCount(g.songIds.count) + (g.color != nil ? " · custom color" : "")).font(.caption)
                    }
                    .textCase(nil)
                }
                .buttonStyle(.plain)
                Spacer()
                Menu {
                    Button { startRename(g, playlistId) } label: { Label("Rename…", systemImage: "pencil") }
                    Button { coloring = (g, playlistId) } label: { Label("Color…", systemImage: "paintpalette") }
                    Button(role: .destructive) { model.lists.unlink(groupId: g.id, playlistId: playlistId) } label: { Label("Unlink", systemImage: "scissors") }
                } label: { Image(systemName: "ellipsis.circle") }
            }
        }
    }
}
