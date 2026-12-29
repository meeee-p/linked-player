import SwiftUI

/// Up Next inside Now Playing: shuffle and repeat, then the songs after this one (drag the handles to reorder,
/// swipe to remove): the Queue, added by hand, and "Continue Playing". History is above, reached by scrolling up.
struct QueuePanel: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    /// Where "Continue Playing" (the start of the queue) and the panel are on the screen. The row keeps its
    /// last place when it scrolls away, which still says on which side of it you are.
    @State private var rowTop: CGFloat? = nil
    @State private var rowShown = false
    @State private var panel = CGRect(x: 0, y: 0, width: 0, height: 600)
    /// You were in History when this scroll began.
    @State private var fromHistory = false
    /// From when the list rests at the queue, after opening or snapping there; nil once you touch it.
    @State private var settled: Date? = nil
    /// Where that row sits when the queue is scrolled to its start (a long enough queue).
    @State private var startY: CGFloat = 15
    /// Linking from Up Next: the link button, then tap songs in the order they should play.
    @State private var picking = false
    @State private var picked: [Int] = []
    /// When a song was last dropped: a tap just after letting go isn't a tap (it would skip to it).
    @State private var movedAt = Date.distantPast
    /// Set once you scroll yourself, so the opening scroll to the queue stops trying.
    @State private var touched = false

    /// Where that row sits in the panel; nil while off screen.
    private var anchorY: CGFloat? { rowShown ? rowTop.map { $0 - panel.minY } : nil }

    /// How far below its start the queue is: above 0 with History in view, below 0 further down the queue.
    /// A short queue can't go all the way up, so what's left to scroll counts too.
    private func belowStart(_ y: CGFloat, _ list: ScrollGeometry) -> CGFloat {
        min(y - startY, list.contentSize.height + list.contentInsets.bottom - list.bounds.height - list.contentOffset.y)
    }

    var body: some View {
        let history = Array(model.lists.state.history.suffix(100))
        let parts = player.queue.parts
        ScrollViewReader { proxy in
            List {
                if !history.isEmpty {
                    Section {
                        ForEach(history) { h in
                            if let s = model.library.song(h.song) {
                                QueueRow(song: s, detail: agoText(Date(timeIntervalSince1970: Double(h.at) / 1000)), dimmed: true) { player.playFromHistory(s) }
                                    .moveDisabled(true)
                                    .deleteDisabled(true)
                            }
                        }
                    } header: {
                        HStack {
                            Text("History").font(.title3.bold()).foregroundStyle(.primary)
                            Spacer()
                            Button("Clear") { model.lists.clearHistory() }.font(.body).foregroundStyle(.secondary)
                        }
                        .textCase(nil)
                    }
                }
                Section {
                    VStack(alignment: .leading, spacing: 14) {
                        HStack(spacing: 10) {
                            shuffleButton
                            repeatButton
                        }
                        if parts.queued == 0 { continueTitle } else if parts.lead == 0 { queueTitle } else { linkedTitle }
                        if picking {
                            Note("Tap the songs to link, in the order they should play.")
                        }
                    }
                    .padding(.top, 6)
                    // (A List's rows don't know the coordinate spaces around it, so this goes by the screen.)
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: {
                        rowTop = $0.minY
                        // Not only by onAppear: the List can say an old copy of the row went after the new one came.
                        rowShown = $0.maxY > panel.minY && $0.minY < panel.maxY
                    }
                    .onAppear { rowShown = true }
                    .onDisappear {
                        // A row that scrolls away was last seen at an edge. Last seen in the upper half, it's still there: that was the
                        // old copy going, and believing it would stop the list from snapping back.
                        if let rowTop, rowTop >= panel.minY, rowTop < panel.midY {
                            DebugLog.info("ui", "Up Next: the list said its first row went, but it's in view")
                        } else {
                            rowShown = false
                        }
                    }
                    // What the List itself reads comes last: above the modifiers before this, it isn't seen. The
                    // row got a black background, and scrollTo did nothing.
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .moveDisabled(true)
                    .deleteDisabled(true)
                    .id("queueTop")

                    // Rows keep their identity by song (and which copy of it), not by place: with
                    // places, every row after a dragged one changed identity and redrew in place,
                    // which made reordering flicker.
                    let up = player.queue.upNext
                    let rows = queueRows(up, lead: parts.lead, queued: parts.queued)
                    ForEach(rows, id: \.key) { row in
                        switch row {
                        case .title(let queue):
                            Group { if queue { queueTitle } else { continueTitle } }
                                .padding(.top, 10)
                                .listRowBackground(Color.clear)
                                .listRowSeparator(.hidden)
                                .moveDisabled(true)
                                .deleteDisabled(true)
                        case .song(_, let i, let s):
                            let g = model.lists.group(of: s.id, playlistId: player.queue.playlistId)
                            // The bar doesn't run on past a title.
                            let part = { (k: Int) in k < parts.lead ? 0 : k < parts.lead + parts.queued ? 1 : 2 }
                            let gid = { (k: Int) in up.indices.contains(k) && part(k) == part(i) ? model.lists.group(of: up[k].id, playlistId: player.queue.playlistId)?.id : nil }
                            QueueRow(song: s, bar: g.map { groupColor($0, model) },
                                     barFirst: g != nil && gid(i - 1) != g?.id, barLast: g != nil && gid(i + 1) != g?.id,
                                     handle: !picking) {
                                if picking {
                                    if let k = picked.firstIndex(of: i) { picked.remove(at: k) } else { picked.append(i) }
                                    Haptics.tap()
                                } else if Date().timeIntervalSince(movedAt) > 0.6 {
                                    player.jump(to: player.queue.index + 1 + i)
                                }
                            }
                            .overlay(alignment: .trailing) {
                                if let k = picked.firstIndex(of: i) {
                                    Text("\(k + 1)").font(.caption.bold()).foregroundStyle(.white)
                                        .frame(width: 22, height: 22).background(Circle().fill(Color.accentColor))
                                        .padding(.trailing, 8)
                                }
                            }
                        }
                    }
                    .onMove { from, to in
                        movedAt = Date()
                        guard let at = from.first, case .song(_, let i, _) = rows[at] else { return }
                        // The first title is above these rows, with Shuffle and Repeat.
                        let above = parts.queued > 0 && parts.lead == 0 ? 1 : 0
                        player.moveInUpNext(i, toRow: (to > at ? to - 1 : to) + above)
                    }
                    .onDelete { offsets in
                        player.removeFromUpNext(IndexSet(offsets.compactMap { if case .song(_, let i, _) = rows[$0] { i } else { nil } }))
                    }

                    if picking {
                        HStack {
                            Button("Cancel") { picking = false; picked = [] }
                            Spacer()
                            Button {
                                player.linkInUpNext(picked)
                                picked = []; picking = false
                                Haptics.success()
                            } label: { Label(picked.count >= 2 ? "Link \(picked.count) Songs" : "Link", systemImage: "link") }
                            .buttonStyle(.borderedProminent)
                            .disabled(picked.count < 2)
                        }
                        .buttonStyle(.borderless)
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                        .moveDisabled(true)
                        .deleteDisabled(true)
                    }

                    if up.count == parts.lead + parts.queued {
                        Text(player.queue.repeatMode == .all ? "Then it starts again from the top." : "Nothing after this.")
                            .foregroundStyle(.secondary)
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .environment(\.defaultMinListRowHeight, 10)
            .mask(LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.04),
                                         .init(color: .black, location: 0.94), .init(color: .clear, location: 1)],
                                 startPoint: .top, endPoint: .bottom))
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { panel = $0 }
            // Between History and the queue, it settles on the queue (the playing song is just
            // above it): when you scroll from History towards the queue and let go near it, or
            // pull a little History into view from the queue and let go.
            .onScrollPhaseChange { _, phase, context in
                if phase == .tracking || phase == .interacting {
                    // It was at rest there, and could scroll further: so this is the start, and not just the end of a
                    // short queue. (A tap can also stop it halfway back: then it goes on when you let go.)
                    if let settled, settled <= Date(), let at = anchorY, at < 40, belowStart(.infinity, context.geometry) > 4 { startY = at }
                    settled = nil
                }
                if phase == .interacting {
                    touched = true
                    fromHistory = rowTop.map { belowStart($0 - panel.minY, context.geometry) > 4 } ?? true
                    return
                }
                guard phase == .idle, touched, settled == nil, let at = anchorY else { return }
                let y = belowStart(at, context.geometry)
                if (y > 4 && y < panel.height * 0.5) || (fromHistory && y < -4 && y > -panel.height * 0.35) {
                    settled = Date().addingTimeInterval(0.8)
                    withAnimation(.spring(response: 0.4, dampingFraction: 0.85)) { proxy.scrollTo("queueTop", anchor: .top) }
                    Haptics.tap()
                }
            }
            .onChange(of: player.queue.upNext.map(\.id)) { _, _ in picked = [] }
            .task {
                // Start at the queue; History is above it. The panel is still sliding in, and a
                // List can ignore a scroll asked for that early (it opened at the top of History),
                // so ask again until the queue's top is at the top, for up to a second or until
                // you scroll yourself.
                var t = Transaction()
                t.disablesAnimations = true
                var last: CGFloat? = nil
                for _ in 0..<12 {
                    try? await Task.sleep(nanoseconds: 60_000_000)
                    if touched || Task.isCancelled { break }
                    withTransaction(t) { proxy.scrollTo("queueTop", anchor: .top) }
                    try? await Task.sleep(nanoseconds: 30_000_000)
                    if touched || Task.isCancelled { break }
                    if let y = anchorY, y < 40, y == last { settled = Date(); break } // there, and the panel has stopped moving
                    last = anchorY
                }
                if !touched, !Task.isCancelled, anchorY == nil { DebugLog.warn("ui", "Up Next didn't open at the queue (\(history.count) songs in History)") }
            }
        }
        .padding(.top, 8)
    }

    /// What's left of the linked songs that play.
    private var linkedTitle: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text("Linked Songs").font(.title3.bold())
            Text("They finish before your queue").font(.subheadline).foregroundStyle(.secondary)
        }
    }

    private var queueTitle: some View {
        HStack {
            Text("Queue").font(.title3.bold())
            Spacer()
            Button("Clear") { player.clearQueue() }.buttonStyle(.borderless).font(.body).foregroundStyle(.secondary)
                .frame(minHeight: 44)
        }
    }

    private var continueTitle: some View {
        HStack {
            VStack(alignment: .leading, spacing: 1) {
                Text("Continue Playing").font(.title3.bold())
                if let from = model.lists.playlistName(player.queue.playlistId) { Text("From \(from)").font(.subheadline).foregroundStyle(.secondary) }
            }
            Spacer()
            Button {
                picking.toggle(); picked = []
                Haptics.tap()
            } label: {
                Image(systemName: "link").font(.body.weight(.semibold))
                    .foregroundStyle(picking ? Color.black.opacity(0.75) : Color.primary)
                    .frame(width: 44, height: 44)
                    .drawnGlass(Circle(), strength: picking ? 0.75 : 0.14)
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .disabled(player.queue.upNext.count < 2)
        }
    }

    private var shuffleButton: some View {
        Menu {
            Button { player.setShuffle(.off) } label: { Label("Shuffle Off", systemImage: player.queue.shuffle == .off ? "checkmark" : "") }
            Button { player.setShuffle(.shuffle) } label: { Label("Shuffle", systemImage: player.queue.shuffle == .shuffle ? "checkmark" : "shuffle") }
            Button { player.setShuffle(.smart) } label: { Label("Smart Shuffle (artists spread out)", systemImage: player.queue.shuffle == .smart ? "checkmark" : "sparkles") }
        } label: {
            QueueToggle(icon: player.queue.shuffle == .smart ? "sparkles" : "shuffle", on: player.queue.shuffle != .off)
        } primaryAction: {
            player.setShuffle(player.queue.shuffle == .off ? (model.settings.smartShuffle ? .smart : .shuffle) : .off)
        }
        .buttonStyle(.plain)
    }

    private var repeatButton: some View {
        Button { player.cycleRepeat() } label: {
            QueueToggle(icon: player.queue.repeatMode == .one ? "repeat.1" : "repeat", on: player.queue.repeatMode != .off)
        }
        .buttonStyle(.plain)
    }
}

/// Shuffle / repeat in the queue: a wide rounded button, light when on.
private struct QueueToggle: View {
    let icon: String
    let on: Bool
    var body: some View {
        Image(systemName: icon)
            .font(.body.weight(.semibold))
            .foregroundStyle(on ? Color.black.opacity(0.75) : .primary)
            .frame(maxWidth: .infinity)
            .frame(height: 44)
            .drawnGlass(Capsule(), strength: on ? 0.75 : 0.14)
            .contentShape(Capsule())
            .contentTransition(.symbolEffect(.replace))
            .animation(.spring(response: 0.3), value: on)
    }
}

private struct QueueRow: View {
    let song: Song
    var detail: String? = nil
    var bar: Color? = nil
    /// The bar stops short at its group's first and last song (see [LinkBar]).
    var barFirst = false
    var barLast = false
    var handle = false
    var dimmed = false
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                ArtworkView(song: song, size: 48, corner: 6)
                VStack(alignment: .leading, spacing: 1) {
                    Text(song.title).lineLimit(1).foregroundStyle(dimmed ? .secondary : .primary)
                    Text(detail.map { "\(song.artist) · \($0)" } ?? song.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 4)
                if handle { Image(systemName: "line.3.horizontal").foregroundStyle(.tertiary) }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(
            HStack(spacing: 0) {
                if let bar { LinkBar(color: bar, width: 3, first: barFirst, last: barLast).padding(.leading, 18) }
                Spacer()
            }
        )
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 5, leading: 28, bottom: 5, trailing: 28))
    }
}

/// One Up Next row: a song, with its place and a key that stays with it when rows move (its id and which copy
/// of it, for a song queued more than once), or the title of a part (the Queue's, or Continue Playing's).
private enum UpNextRow {
    case song(key: String, place: Int, Song)
    case title(queue: Bool)

    var key: String {
        switch self {
        case .song(let key, _, _): key
        case .title(let queue): queue ? "title-queue" : "title-continue"
        }
    }
}

/// The rows for [songs]: [lead] songs of the playing linked group, the Queue's [queued], and Continue Playing. The first
/// part's title isn't one of them: it's above, with Shuffle and Repeat.
private func queueRows(_ songs: [Song], lead: Int, queued: Int) -> [UpNextRow] {
    var seen: [String: Int] = [:]
    var rows = songs.enumerated().map { i, s in
        let n = seen[s.id, default: 0]
        seen[s.id] = n + 1
        return UpNextRow.song(key: "\(s.id)#\(n)", place: i, s)
    }
    guard queued > 0 else { return rows }
    rows.insert(.title(queue: false), at: lead + queued)
    if lead > 0 { rows.insert(.title(queue: true), at: lead) }
    return rows
}
