import SwiftUI
import UIKit

/// "#RRGGBB" text to and from group colors (signed 32-bit ARGB, like Android).
enum HexColor {
    static func parse(_ text: String) -> Int? {
        var t = text.trimmingCharacters(in: .whitespaces)
        if t.hasPrefix("#") { t.removeFirst() }
        if t.count == 3 { t = t.map { "\($0)\($0)" }.joined() }
        if t.count == 8 { t = String(t.dropFirst(2)) }
        guard t.count == 6, let v = Int(t, radix: 16) else { return nil }
        let full = 0xFF00_0000 | v
        return full >= 0x8000_0000 ? full - 0x1_0000_0000 : full
    }

    static func format(_ argb: Int) -> String { String(format: "#%06X", argb & 0xFFFFFF) }
}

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
                        get: { chosen.map(colorOf) ?? .accentColor },
                        set: { pick(argb($0)) }
                    ), supportsOpacity: false)
                    HStack {
                        Circle().fill(chosen.map(colorOf) ?? .clear).overlay(Circle().stroke(.secondary.opacity(0.4)))
                            .frame(width: 28, height: 28)
                        TextField("Hex code, like #FF9500", text: $hex)
                            .font(.body.monospaced())
                            .textInputAutocapitalization(.characters)
                            .autocorrectionDisabled()
                            .onChange(of: hex) { _, text in if let v = HexColor.parse(text) { chosen = v } }
                        Button {
                            if let text = UIPasteboard.general.string, let v = HexColor.parse(text) { pick(v) }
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
                if let c = group.color { hex = HexColor.format(c) }
                fromArt = await GroupColors.suggestions(for: model.library.songs(group.songIds))
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func pick(_ v: Int) {
        chosen = v
        hex = HexColor.format(v)
    }

    private func colorOf(_ c: Int) -> Color {
        Color(red: Double((c >> 16) & 0xFF) / 255, green: Double((c >> 8) & 0xFF) / 255, blue: Double(c & 0xFF) / 255)
    }

    private func swatches(_ colors: [Color]) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 12) {
                ForEach(Array(colors.enumerated()), id: \.offset) { _, c in
                    let v = argb(c)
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
