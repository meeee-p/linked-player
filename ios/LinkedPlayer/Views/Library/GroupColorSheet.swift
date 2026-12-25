import SwiftUI

/// Pick a linked group's color: automatic (album art), colors from the group's covers, presets,
/// any color (the system color picker: wheel, spectrum and sliders), or a typed or pasted hex code.
struct GroupColorSheet: View {
    let group: LinkGroup
    var playlistId: String? = nil
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var chosen: Int?
    @State private var hex = ""
    @State private var fromArt: [Color] = []

    private var presets: [Color] { AccentChoice.allCases.map(\.color) + [Color.yellow, Color.cyan, Color.brown, GroupColors.gray] }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Button {
                        model.lists.setGroupColor(groupId: group.id, color: nil, playlistId: playlistId)
                        dismiss()
                    } label: {
                        HStack {
                            Label("Automatic (from album art)", systemImage: "sparkles")
                            Spacer()
                            if group.color == nil && chosen == nil { Image(systemName: "checkmark") }
                        }
                    }
                }
                if !fromArt.isEmpty {
                    Section("From the album cover") { swatches(fromArt) }
                }
                Section("Colors") { swatches(presets) }
                Section("Any color") {
                    ColorPicker("Color wheel", selection: Binding(
                        get: { chosen.map(GroupColor.color) ?? .accentColor },
                        set: { pick(GroupColor.argb($0)) }
                    ), supportsOpacity: false)
                    HStack {
                        Circle().fill(chosen.map(GroupColor.color) ?? .clear).overlay(Circle().stroke(.secondary.opacity(0.4)))
                            .frame(width: 28, height: 28)
                        TextField("Hex code, like #FF9500", text: $hex)
                            .font(.body.monospaced())
                            .textInputAutocapitalization(.characters)
                            .autocorrectionDisabled()
                            .onChange(of: hex) { _, text in if let v = GroupColor.parse(text) { chosen = v } }
                        Button {
                            if let text = UIPasteboard.general.string, let v = GroupColor.parse(text) { pick(v) }
                        } label: { Image(systemName: "doc.on.clipboard") }
                            .buttonStyle(.borderless)
                    }
                }
            }
            .navigationTitle("Group Color")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        if let chosen, chosen != group.color { model.lists.setGroupColor(groupId: group.id, color: chosen, playlistId: playlistId) }
                        dismiss()
                    }
                }
            }
            .task {
                chosen = group.color
                if let c = group.color { hex = GroupColor.hex(c) }
                fromArt = await GroupColors.suggestions(for: model.library.songs(group.songIds))
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func pick(_ v: Int) {
        chosen = v
        hex = GroupColor.hex(v)
    }

    private func swatches(_ colors: [Color]) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 12) {
                ForEach(Array(colors.enumerated()), id: \.offset) { _, c in
                    let v = GroupColor.argb(c)
                    Button { pick(v) } label: {
                        Circle().fill(c).frame(width: 34, height: 34)
                            .overlay { if chosen == v { Image(systemName: "checkmark").font(.caption.bold()).foregroundStyle(.white) } }
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.vertical, 4)
        }
    }
}
