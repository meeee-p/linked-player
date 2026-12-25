import SwiftUI

struct AlbumsView: View {
    @Environment(AppModel.self) private var model
    @State private var favoritesOnly = false

    var body: some View {
        @Bindable var settings = model.settings
        let all = model.library.albums
        let list = settings.albumSort.sorted(model.library.playable(favoritesOnly ? all.filter { model.lists.isFavorite(album: $0) } : all))
        // Headers: the artist's letter, or the year.
        let runs = letterRuns(list) { album in
            switch settings.albumSort {
            case .artist: indexLetter(album.artist)
            case .newest, .oldest: album.year > 0 ? String(album.year) : "Unknown Year"
            case .recent: ""
            }
        }
        ScrollViewReader { proxy in
            ScrollView {
                LazyVGrid(columns: AlbumCell.columns, spacing: 18, pinnedViews: [.sectionHeaders]) {
                    ForEach(runs) { run in
                        Section {
                            ForEach(run.items, id: \.element.id) { _, album in AlbumCell(album: album) }
                        } header: {
                            if !run.letter.isEmpty {
                                LetterHeader(letter: run.letter)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding(.vertical, 6)
                                    .background(Color(.systemBackground))
                                    .id(run.id)
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 16)
            }
            .alphabetBar(runs, shown: settings.albumSort == .artist && list.count > 20, proxy)
        }
        .navigationTitle("Albums")
        .toolbar {
            Menu {
                Picker("Sort by", selection: $settings.albumSort) {
                    ForEach(AlbumSort.allCases) { Text($0.rawValue).tag($0) }
                }
                Toggle("Favorites Only", isOn: $favoritesOnly)
            } label: { Image(systemName: "line.3.horizontal.decrease") }
        }
    }
}

/// An album: its cover, title and artist.
struct AlbumTile: View {
    let album: Album
    var size: CGFloat
    /// On an artist's page: the year instead of the artist.
    var showYear = false
    @Environment(\.pageColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            ArtworkView(song: album.songs.first, size: size, corner: showYear ? 16 : 14)
            Text(album.title).font(.subheadline.weight(.medium)).lineLimit(1)
            Text(showYear ? (album.year > 0 ? String(album.year) : " ") : album.artist).font(.caption).foregroundStyle(colors.soft).lineLimit(1)
        }
        .frame(width: size)
    }
}

/// An album in a grid of two columns: tap to open it, hold for its menu.
struct AlbumCell: View {
    static let columns = [GridItem(.flexible(), spacing: 16), GridItem(.flexible(), spacing: 16)]

    let album: Album
    var showYear = false

    var body: some View {
        NavigationLink(value: Route.album(album.id)) { AlbumTile(album: album, size: (UIScreen.main.bounds.width - 48) / 2, showYear: showYear) }
            .buttonStyle(.plain)
            .contextMenu { AlbumMenu(album: album) }
    }
}
