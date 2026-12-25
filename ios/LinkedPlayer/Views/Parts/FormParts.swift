import SwiftUI

/// Small gray text under something in a list or a form.
struct Note: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View { Text(text).font(.footnote).foregroundStyle(.secondary) }
}

/// A row's button with a spinner at its end while it's busy.
struct BusyButton<Label: View>: View {
    let busy: Bool
    let action: () -> Void
    @ViewBuilder let label: Label

    var body: some View {
        Button(action: action) {
            HStack {
                label
                Spacer()
                if busy { ProgressView() }
            }
        }
    }
}

extension BusyButton where Label == Text {
    init(_ title: String, busy: Bool, action: @escaping () -> Void) {
        self.init(busy: busy, action: action) { Text(title) }
    }
}

/// A big title above a section, as in Apple Music.
struct SectionTitle: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View { Text(text).font(.title3.bold()).foregroundStyle(.primary).textCase(nil) }
}

/// A spinner in the middle of a row.
struct LoadingRow: View {
    var body: some View { HStack { Spacer(); ProgressView(); Spacer() } }
}

extension Binding where Value == Bool {
    /// Whether there's something in [item]; false empties it.
    init<Item>(has item: Binding<Item?>) {
        self.init(get: { item.wrappedValue != nil }, set: { if !$0 { item.wrappedValue = nil } })
    }
}
