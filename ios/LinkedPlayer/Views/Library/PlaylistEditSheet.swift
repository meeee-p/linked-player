import PhotosUI
import SwiftUI

/// Name, description and image of a playlist.
struct PlaylistEditSheet: View {
    let playlist: Playlist
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var description = ""
    @State private var pick: PhotosPickerItem? = nil
    @State private var newArt: Data? = nil
    @State private var removeArt = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack {
                        Spacer()
                        VStack(spacing: 10) {
                            if let newArt, let ui = UIImage(data: newArt) {
                                Image(uiImage: ui).resizable().scaledToFill().frame(width: 160, height: 160).clipShape(RoundedRectangle(cornerRadius: 10))
                            } else {
                                PlaylistArtView(playlist: removeArt ? Playlist(id: playlist.id, name: playlist.name, songIds: playlist.songIds) : playlist, size: 160)
                            }
                            PhotosPicker("Choose Image", selection: $pick, matching: .images)
                            if playlist.art != nil || newArt != nil {
                                Button("Use First Song's Cover", role: .destructive) { newArt = nil; removeArt = true }
                            }
                        }
                        Spacer()
                    }
                }
                Section {
                    TextField("Name", text: $name)
                    TextField("Description", text: $description, axis: .vertical)
                }
            }
            .navigationTitle("Edit Playlist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        model.lists.editPlaylist(playlist.id, name: name, description: description, art: newArt, removeArt: removeArt)
                        dismiss()
                    }
                }
            }
            .onAppear { name = playlist.name; description = playlist.description }
            .onChange(of: pick) { _, item in
                Task {
                    if let data = try? await item?.loadTransferable(type: Data.self) {
                        newArt = smallJPEG(data)
                        removeArt = false
                    }
                }
            }
        }
    }
}

/// A playlist image made small (600 px JPEG), as server sync sends it.
private func smallJPEG(_ data: Data, maxSide: CGFloat = 600) -> Data? {
    guard let image = UIImage(data: data) else { return nil }
    let scale = min(1, maxSide / max(image.size.width, image.size.height))
    let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
    let renderer = UIGraphicsImageRenderer(size: size)
    return renderer.jpegData(withCompressionQuality: 0.85) { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
}
