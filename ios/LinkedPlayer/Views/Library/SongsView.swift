import SwiftUI

/// Where songs come from, for the Songs filter.
private enum SongWhere: String, CaseIterable, Identifiable {
    case everything = "Everything", device = "On This iPhone", streaming = "Streaming Only"
    var id: String { rawValue }
}

struct SongsView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @State private var selection = Set<String>()
    @State private var editing = false
    @State private var favoritesOnly = false
    @State private var place: SongWhere = .everything
    /// Only this artist's songs (as on Android), or nil for everyone.
    @State private var artistFilter: String? = nil
    @State private var pickingArtist = false

    var body: some View {
        @Bindable var settings = model.settings
        let base = model.library.playable(favoritesOnly ? settings.songSort.sorted(model.lists.favoriteSongs) : model.library.sorted(settings.songSort))
        let placed: [Song] = {
            switch place {
            case .everything: return base
            case .device: return base.filter(\.isDevice)
            case .streaming: return base.filter { !$0.isDevice }
            }
        }()
        let list: [Song] = artistFilter.map { name in
            let key = nameKey(name)
            return placed.filter { nameKey($0.libraryArtist) == key || nameKey($0.artist) == key }
        } ?? placed
        let byLetter = settings.songSort != .recent
        let runs = letterRuns(list) { indexLetter(settings.songSort == .title ? $0.title : $0.libraryArtist) }
        ScrollViewReader { proxy in
            List(selection: $selection) {
                if let name = artistFilter {
                    HStack {
                        Label(name, systemImage: "music.microphone").font(.subheadline)
                        Spacer()
                        Button { artistFilter = nil } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                            .buttonStyle(.plain)
                    }
                    .listRowSeparator(.hidden).selectionDisabled()
                }
                if !editing {
                    PlayShuffleButtons(songs: list).listRowSeparator(.hidden)
                } else {
                    Note("Tap songs in the order you want them linked, then Link.")
                        .listRowSeparator(.hidden).selectionDisabled()
                }
                if byLetter {
                    ForEach(runs) { run in
                        Section {
                            ForEach(run.items, id: \.element.id) { i, song in
                                SongRow(song: song, around: neighbors(list, i)) { player.play(list, startAt: i) }
                                    .tag(song.id)
                            }
                        } header: {
                            LetterHeader(letter: run.letter)
                        }
                        .id(run.id)
                    }
                } else {
                    ForEach(Array(list.enumerated()), id: \.element.id) { i, song in
                        SongRow(song: song, around: neighbors(list, i)) { player.play(list, startAt: i) }
                            .tag(song.id)
                    }
                }
            }
            .listStyle(.plain)
            .alphabetBar(runs, shown: byLetter && !editing && list.count > 30, proxy)
        }
        .navigationTitle("Songs")
        .environment(\.editMode, .constant(editing ? .active : .inactive))
        .safeAreaInset(edge: .bottom) {
            if editing {
                SelectionBar(ids: list.map(\.id).filter { selection.contains($0) }) { editing = false; selection = [] }
            }
        }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Picker("Sort by", selection: $settings.songSort) {
                        ForEach(SongSort.allCases) { Text($0.rawValue).tag($0) }
                    }
                    Toggle("Favorites Only", isOn: $favoritesOnly)
                    Button { pickingArtist = true } label: {
                        Label(artistFilter.map { "Artist: \($0)" } ?? "One Artist…", systemImage: "music.microphone")
                    }
                    if artistFilter != nil { Button("All Artists") { artistFilter = nil } }
                    if !model.library.deviceSongs.isEmpty && model.server.config != nil {
                        Picker("Where", selection: $place) {
                            ForEach(SongWhere.allCases) { Text($0.rawValue).tag($0) }
                        }
                    }
                } label: { Image(systemName: "line.3.horizontal.decrease") }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button(editing ? "Done" : "Select") { withAnimation { editing.toggle(); selection = [] } }
            }
        }
        .sheet(isPresented: $pickingArtist) {
            ArtistPickerSheet { name in artistFilter = name; pickingArtist = false }
        }
    }
}

/// Picks one artist (Songs → filter), with a search field.
private struct ArtistPickerSheet: View {
    var pick: (String) -> Void
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    var body: some View {
        let search = SearchText(query)
        let names = model.library.artists.map(\.name).filter { search.finds($0) }
        NavigationStack {
            List(names, id: \.self) { name in
                Button(name) { pick(name) }.foregroundStyle(.primary)
            }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always))
            .navigationTitle("Artist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
}
