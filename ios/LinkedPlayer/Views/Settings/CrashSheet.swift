import SwiftUI

/// What went wrong when the app closed by itself last time.
struct CrashSheet: View {
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            ScrollView {
                Text(CrashLog.lastCrash ?? "").font(.caption.monospaced()).padding()
            }
            .navigationTitle("Linked Player Crashed")
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("Copy") { UIPasteboard.general.string = CrashLog.lastCrash } }
                ToolbarItem(placement: .confirmationAction) { Button("Close") { CrashLog.clear(); dismiss() } }
            }
        }
    }
}
