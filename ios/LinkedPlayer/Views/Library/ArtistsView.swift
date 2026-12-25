import SwiftUI

struct ArtistsView: View {
    @Environment(AppModel.self) private var model
    @State private var favoritesOnly = false

    var body: some View {
        let all = model.library.artists
        let list = model.library.playable(favoritesOnly ? all.filter { model.lists.isFavorite(artist: $0) } : all)
        let runs = letterRuns(list) { indexLetter($0.name) }
        ScrollViewReader { proxy in
            List {
                ForEach(runs) { run in
                    Section {
                        ForEach(run.items, id: \.element.id) { _, artist in
                            NavigationLink(value: Route.artist(artist.name)) {
                                HStack(spacing: 12) {
                                    ArtworkView(song: artist.songs.first, size: 48, corner: 24)
                                    Text(artist.name).font(.body)
                                    if model.lists.isFavorite(artist: artist) { Image(systemName: "star.fill").font(.caption).foregroundStyle(model.settings.accent.color) }
                                }
                            }
                        }
                    } header: {
                        LetterHeader(letter: run.letter)
                    }
                    .id(run.id)
                }
            }
            .listStyle(.plain)
            .alphabetBar(runs, shown: list.count > 30, proxy)
        }
        .navigationTitle("Artists")
        .toolbar { Toggle(isOn: $favoritesOnly) { Image(systemName: "star") }.toggleStyle(.button) }
    }
}
