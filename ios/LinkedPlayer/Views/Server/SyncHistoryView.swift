import LinkedCore
import SwiftUI

/// Server tab → Sync → Earlier Versions: the daily copies of the sync data (a week) and putting
/// songs back from one. Restoring only adds songs back, so nothing current is lost.
struct SyncHistoryView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var days: [SyncEngine.HistoryDay]? = nil
    @State private var error: String? = nil

    var body: some View {
        NavigationStack {
            List {
                if let error { Text(error).foregroundStyle(.red) }
                if let days {
                    if days.isEmpty {
                        Text("No copies yet. The first sync of each day saves one.").foregroundStyle(.secondary)
                    } else {
                        Section {
                            ForEach(days, id: \.id) { d in
                                NavigationLink(d.day) { SyncHistoryDayView(id: d.id, day: d.day, close: { dismiss() }) }
                            }
                        } footer: {
                            Text("A copy of your playlists, favorites and links from each day, the last 7 days.")
                        }
                    }
                } else if error == nil {
                    ProgressView()
                }
            }
            .navigationTitle("Earlier Versions")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .task {
                do { days = try await SyncEngine.shared.historyDays() } catch { self.error = error.localizedDescription }
            }
        }
    }
}

private struct SyncHistoryDayView: View {
    let id: String
    let day: String
    let close: () -> Void
    @State private var then: SyncData? = nil
    @State private var error: String? = nil

    var body: some View {
        List {
            if let error { Text(error).foregroundStyle(.red) }
            if let then {
                let now = SyncEngine.shared.lastSyncedData()
                Section {
                    let missing = Int(SyncHistory.shared.missingFavorites(now: now, then: then))
                    row("Favorite Songs", "\(songCount(then.favorites.count)) then · " + (missing > 0 ? "\(missing) not favorites now" : "all still there"), missing > 0) {
                        SyncEngine.shared.restore(then: then, playlistId: nil)
                    }
                    ForEach(SyncHistory.shared.compare(now: now, then: then), id: \.id) { p in
                        let detail = songCount(Int(p.songsThen)) + " then · " + (p.deleted ? "deleted since" : p.missingNow > 0 ? "\(p.missingNow) not in it now" : "all still there")
                        row(p.name, detail, p.deleted || p.missingNow > 0) {
                            SyncEngine.shared.restore(then: then, playlistId: p.id)
                        }
                    }
                } footer: {
                    Text("Restoring puts back the songs a playlist had that day; songs added since stay.")
                }
            } else if error == nil {
                ProgressView()
            }
        }
        .navigationTitle(day)
        .task {
            do { then = try await SyncEngine.shared.historyDay(id: id) } catch { self.error = error.localizedDescription }
        }
    }

    private func row(_ name: String, _ detail: String, _ enabled: Bool, restore: @escaping () -> Void) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(name).lineLimit(1)
                Note(detail)
            }
            Spacer()
            Button("Restore") { restore(); close() }
                .buttonStyle(.borderless)
                .disabled(!enabled)
        }
    }
}
