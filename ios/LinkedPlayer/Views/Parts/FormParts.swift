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
