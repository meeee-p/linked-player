import SwiftUI

/// A short message at the bottom, gone after a couple of seconds.
struct SnackView: View {
    private let snack = Snack.shared

    var body: some View {
        if let text = snack.text {
            Text(text)
                .font(.subheadline.weight(.medium))
                .padding(.horizontal, 18).padding(.vertical, 12)
                .glassEffect(.regular, in: .capsule)
                .padding(.bottom, 120)
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .task(id: text) {
                    try? await Task.sleep(nanoseconds: 2_200_000_000)
                    withAnimation { snack.text = nil }
                }
                .onTapGesture { withAnimation { snack.text = nil } }
                .animation(.spring, value: snack.text)
        }
    }
}
