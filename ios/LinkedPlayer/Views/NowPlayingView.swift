import SwiftUI
import AVKit
import MediaPlayer
import LinkedCore

/// Now Playing, laid out like Apple Music: the cover fills the top, then title, progress (with the
/// quality badge and source pill between the times), controls, a low-key volume bar and AirPlay /
/// Up Next at the bottom. Up Next replaces the cover in place: the playing song shrinks into the
/// top row, the queue fills the middle, and History is above it (scroll up). It's shown full
/// screen over everything (no gap at the top) and closes by pulling it down.
struct NowPlayingView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui
    @State private var showQuality = false
    @State private var naming = false
    @State private var name = ""
    @Namespace private var space

    var body: some View {
        let song = player.current
        GeometryReader { geo in
            let artSize = max(120, min(geo.size.width - 56, geo.size.height * 0.44))
            VStack(spacing: 0) {
                Capsule().fill(.secondary.opacity(0.6)).frame(width: 38, height: 5)
                    .padding(.top, 8)
                    .padding(.bottom, 6)
                    .frame(maxWidth: .infinity, minHeight: 28)
                    .contentShape(Rectangle())
                    .onTapGesture { ui.showNowPlaying = false }
                    .gesture(DragGesture(minimumDistance: 10).onEnded { v in if v.translation.height > 60 { ui.showNowPlaying = false } })
                // Where the music plays from (a playlist), like the Windows app.
                if !ui.showUpNext, let from = playingFromName {
                    Text("Playing from \(from)").font(.caption.weight(.semibold)).foregroundStyle(.secondary).lineLimit(1)
                        .padding(.horizontal, 28)
                }
                if ui.showUpNext {
                    HStack(spacing: 14) {
                        ArtworkView(song: song, size: 64, corner: 8)
                            .matchedGeometryEffect(id: "art", in: space)
                            .onTapGesture { withAnimation(.spring(response: 0.45, dampingFraction: 0.85)) { ui.showUpNext = false } }
                        titleBlock(song, big: false)
                        songButtons(song)
                    }
                    .padding(.horizontal, 28)
                    .padding(.top, 8)
                    QueuePanel()
                        .transition(.opacity.combined(with: .move(edge: .bottom)))
                } else {
                    Spacer(minLength: 8)
                    ArtworkView(song: song, size: artSize, corner: 18)
                        .matchedGeometryEffect(id: "art", in: space)
                        .shadow(color: .black.opacity(0.35), radius: player.isPlaying ? 24 : 10, y: 12)
                        .scaleEffect(player.isPlaying ? 1 : 0.84)
                        .animation(.spring(response: 0.45, dampingFraction: 0.7), value: player.isPlaying)
                        .frame(maxWidth: .infinity)
                        .gesture(DragGesture(minimumDistance: 24).onEnded { v in
                            if v.translation.height < -60 { withAnimation(.spring(response: 0.45, dampingFraction: 0.85)) { ui.showUpNext = true } }
                            else if v.translation.height > 100 { ui.showNowPlaying = false }
                        })
                    Spacer(minLength: 8)
                    HStack(alignment: .center, spacing: 12) {
                        titleBlock(song, big: true)
                        songButtons(song)
                    }
                    .padding(.horizontal, 28)
                }

                ProgressBar(song: song, showQuality: $showQuality)
                    .padding(.horizontal, 28)
                    .padding(.top, 18)

                // Glass circles, play a little bigger (the owner's choice for the iPhone, Dec 2026).
                let short = geo.size.height < 700
                GlassEffectContainer(spacing: 8) {
                    HStack(spacing: 22) {
                        transport("backward.fill", icon: short ? 24 : 28, circle: short ? 52 : 60) { player.previous() }
                            .accessibilityLabel("Previous")
                        transport(player.isPlaying ? "pause.fill" : "play.fill", icon: short ? 32 : 38, circle: short ? 64 : 76) { player.toggle() }
                            .accessibilityLabel(player.isPlaying ? "Pause" : "Play")
                        transport("forward.fill", icon: short ? 24 : 28, circle: short ? 52 : 60) { player.next() }
                            .accessibilityLabel("Next")
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, short ? 7 : 14)

                HStack(spacing: 12) {
                    Image(systemName: "speaker.fill").font(.caption).foregroundStyle(.secondary)
                    VolumeBar()
                    Image(systemName: "speaker.wave.3.fill").font(.caption).foregroundStyle(.secondary)
                }
                .padding(.horizontal, 28)

                LinkedGroupStrip()
                    .padding(.horizontal, 28)
                    .padding(.top, 10)

                HStack {
                    Color.clear.frame(width: 44, height: 44)
                    Spacer()
                    AirPlayButton().frame(width: 44, height: 44).glassEffect(.regular, in: .circle)
                    Spacer()
                    Button {
                        Haptics.tap()
                        withAnimation(.spring(response: 0.45, dampingFraction: 0.85)) { ui.showUpNext.toggle() }
                    } label: {
                        Image(systemName: "list.bullet").font(.title3.weight(.semibold))
                            .frame(width: 44, height: 44)
                            .glassEffect(ui.showUpNext ? .regular.tint(.white.opacity(0.3)).interactive() : .regular.interactive(), in: .circle)
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 44)
                .padding(.top, 14)
                .padding(.bottom, max(8, geo.safeAreaInsets.bottom > 0 ? 0 : 12))
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { h in
                // Squashed into the top of the screen (a keyboard's room kept by mistake)?
                let screen = UIScreen.main.bounds.height
                if h > 0, h < screen * 0.7 { DebugLog.warn("app", "Now Playing laid out \(Int(h)) of \(Int(screen)) pt tall") }
            }
        }
        // Now Playing has no text fields: a keyboard left up behind it (from a search field, or
        // the Save Up Next name box) must not squash it into the top of the screen.
        .ignoresSafeArea(.keyboard)
        .foregroundStyle(.primary)
        .background { NowPlayingBackground(song: song) }
        .environment(\.colorScheme, .dark)
        .alert("Audio Quality", isPresented: $showQuality) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(song.map { s in
                let playing = player.playingFrom ?? s
                return qualityDetails(playing, player.streamQuality, model.deviceAudio[playing.id], betterCopy: playing.id != s.id)
            } ?? "")
        }
        .alert("Save Up Next as a Playlist", isPresented: $naming) {
            TextField("Name", text: $name)
            Button("Save") {
                let ids = ([player.current].compactMap { $0 } + player.upNext).map(\.id)
                model.createPlaylist(name: name.isEmpty ? "Up Next" : name, songIds: ids)
                name = ""
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The playing song and everything after it.")
        }
        .onDisappear { ui.showUpNext = false }
    }

    private var playingFromName: String? {
        guard let id = player.playlistId else { return nil }
        if id == FavoritesPlaylist.id { return "Favorite Songs" }
        return model.playlist(id)?.name
    }

    private func titleBlock(_ song: Song?, big: Bool) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(song?.title ?? "Not Playing").font(big ? .title3.bold() : .headline).lineLimit(1)
            if let song {
                Button { goToArtist(song) } label: {
                    Text(song.artist).font(big ? .title3 : .subheadline).foregroundStyle(.secondary).lineLimit(1)
                }
                .buttonStyle(.plain)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// The star and the ⋯ menu, as round buttons.
    @ViewBuilder
    private func songButtons(_ song: Song?) -> some View {
        if let song {
            Button { model.toggleFavorite(song) } label: {
                Image(systemName: model.isFavorite(song) ? "star.fill" : "star")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(model.isFavorite(song) ? model.accent.color : .primary)
                    .contentTransition(.symbolEffect(.replace))
                    .frame(width: 44, height: 44)
                    .glassEffect(.regular.interactive(), in: .circle)
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            Menu {
                SleepMenu()
                Button { player.setLoopPoint() } label: {
                    Label(player.loopA == nil ? "A–B Loop: Set A" : (player.loopB == nil ? "A–B Loop: Set B" : "Stop A–B Loop"), systemImage: "repeat")
                }
                Button { naming = true } label: { Label("Save Up Next as a Playlist…", systemImage: "text.badge.plus") }
                Divider()
                SongMenu(song: song, playlistId: player.playlistId)
            } label: {
                Image(systemName: "ellipsis")
                    .font(.body.weight(.semibold))
                    .frame(width: 44, height: 44)
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .glassEffect(.regular.interactive(), in: .circle)
            .overlay(alignment: .topTrailing) {
                if player.anyToolOn { Circle().fill(model.accent.color).frame(width: 9, height: 9).padding(2).allowsHitTesting(false) }
            }
        }
    }

    /// Previous, play and next: an icon on a glass circle.
    private func transport(_ name: String, icon: CGFloat, circle: CGFloat, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: name).font(.system(size: icon))
                .contentTransition(.symbolEffect(.replace))
                .frame(width: circle, height: circle)
                .glassEffect(.regular.interactive(), in: .circle)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
    }

    private func goToArtist(_ song: Song) {
        ui.showNowPlaying = false
        ui.tab = .library
        ui.libraryPath.append(.artist(song.libraryArtist))
    }
}

/// Buttons that shrink a little while pressed.
struct PressScale: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.86 : 1)
            .opacity(configuration.isPressed ? 0.7 : 1)
            .animation(.spring(response: 0.25, dampingFraction: 0.6), value: configuration.isPressed)
    }
}

/// The cover's colors filling the whole screen behind Now Playing (like Apple Music), dark enough
/// for its dimmed text on any cover (the shared CoverColors, as on Android).
struct NowPlayingBackground: View {
    let song: Song?
    @State private var image: UIImage? = nil

    var body: some View {
        ZStack {
            Color(white: 0.12)
            if let image {
                Image(uiImage: image).resizable().interpolation(.high)
                    .id(ObjectIdentifier(image))
                    .transition(.opacity)
            }
        }
        .clipped()
        .ignoresSafeArea()
        .animation(.easeInOut(duration: 0.6), value: image)
        .task(id: song?.id) {
            guard let song else { image = nil; return }
            guard let cover = await ArtworkLoader.shared.image(for: song, size: 200) else { image = nil; return }
            let made = await Task.detached(priority: .userInitiated) {
                CoverPixels.read(cover).flatMap { CoverPixels.picture(CoverColors.shared.nowPlaying(cover: $0)) }
            }.value
            if !Task.isCancelled { image = made }
        }
    }
}

/// A flat bar you drag: thin, thicker while dragging, no knob (Apple Music's progress and volume).
struct FlatBar: View {
    /// 0…1
    let value: Double
    var loaded: Double? = nil
    var onChange: (Double) -> Void
    var onEnd: (Double) -> Void
    @State private var dragging: Double? = nil

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let shown = dragging ?? value
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.2))
                if let loaded { Capsule().fill(.white.opacity(0.18)).frame(width: w * min(1, max(0, loaded))) }
                Capsule().fill(.white.opacity(dragging == nil ? 0.7 : 0.95)).frame(width: w * min(1, max(0, shown)))
            }
            .frame(height: dragging == nil ? 7 : 12)
            .frame(maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { v in
                    let f = min(max(0, v.location.x / w), 1)
                    dragging = f
                    onChange(f)
                }
                .onEnded { _ in
                    if let f = dragging { onEnd(f) }
                    dragging = nil
                })
            .animation(.spring(response: 0.25), value: dragging == nil)
        }
        .frame(height: 24)
    }
}

/// The song's progress; the lighter part is what has loaded. Between the times: the quality
/// badge and where the song plays from (tap the badge for details).
struct ProgressBar: View {
    let song: Song?
    @Binding var showQuality: Bool
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model
    @State private var dragging: Double? = nil

    var body: some View {
        let duration = max(player.duration, 1)
        let shown = dragging ?? player.position
        VStack(spacing: 4) {
            FlatBar(value: player.position / duration,
                    loaded: player.source == .streaming ? player.buffered / duration : nil,
                    onChange: { dragging = $0 * duration },
                    onEnd: { player.seek(to: $0 * duration); dragging = nil })
            ZStack {
                HStack {
                    Text(formatTime(shown)).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    Spacer()
                    Text("-" + formatTime(max(0, duration - shown))).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                }
                if let song {
                    let playing = player.playingFrom ?? song
                    HStack(spacing: 6) {
                        QualityBadge(song: playing, quality: player.streamQuality, details: model.deviceAudio[playing.id])
                            .onTapGesture { showQuality = true }
                        SourcePill(source: player.source)
                        // How many times you've played it (the usual play rule).
                        let n = model.playCount(song)
                        HStack(spacing: 3) {
                            Image(systemName: "headphones").accessibilityHidden(true)
                            Text(n == 0 ? "1st play" : n == 1 ? "Played once" : "Played \(n) times")
                        }
                            .font(.system(size: 10, weight: .semibold)).foregroundStyle(.secondary)
                            .padding(.horizontal, 7).padding(.vertical, 3)
                            .background(Capsule().fill(.black.opacity(0.3)))
                    }
                }
            }
        }
    }
}

/// The phone's volume as a flat bar. iOS only lets apps change it through the system's volume
/// view, so one sits hidden on screen (which also keeps the system's volume pop-up away).
struct VolumeBar: View {
    @State private var volume = SystemVolume.shared

    var body: some View {
        FlatBar(value: Double(volume.value), onChange: { volume.set(Float($0)) }, onEnd: { volume.set(Float($0)) })
            .background(HiddenVolumeView().frame(width: 1, height: 1).opacity(0.01))
    }
}

@Observable
@MainActor
final class SystemVolume {
    static let shared = SystemVolume()
    var value: Float = AVAudioSession.sharedInstance().outputVolume
    @ObservationIgnored let view = MPVolumeView(frame: CGRect(x: 0, y: 0, width: 100, height: 30))
    @ObservationIgnored private var observer: NSKeyValueObservation?

    private init() {
        observer = AVAudioSession.sharedInstance().observe(\.outputVolume, options: [.new]) { [weak self] session, _ in
            let v = session.outputVolume
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.value = v } }
        }
    }

    func set(_ v: Float) {
        value = v
        guard let slider = Self.slider(in: view) else { return }
        slider.value = v
        slider.sendActions(for: .valueChanged)
    }

    private static func slider(in view: UIView) -> UISlider? {
        for sub in view.subviews {
            if let s = sub as? UISlider { return s }
            if let s = slider(in: sub) { return s }
        }
        return nil
    }
}

struct HiddenVolumeView: UIViewRepresentable {
    func makeUIView(context: Context) -> UIView {
        let holder = UIView(frame: .zero)
        holder.clipsToBounds = true
        holder.addSubview(SystemVolume.shared.view)
        return holder
    }
    func updateUIView(_ uiView: UIView, context: Context) {}
}

// MARK: Up Next

/// The queue inside Now Playing: shuffle and repeat, "Continue Playing" with the songs after this
/// one (drag the handles to reorder, swipe to remove), and History above it, reached by scrolling up.
struct QueuePanel: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    /// Where "Continue Playing" (the start of the queue) sits in the panel; nil while off screen.
    @State private var anchorY: CGFloat? = nil
    @State private var anchorAtStart: CGFloat? = nil
    @State private var panelHeight: CGFloat = 600
    /// Where that row sits when the queue is scrolled to its start.
    @State private var restY: CGFloat = 0
    /// Linking from Up Next: the link button, then tap songs in the order they should play.
    @State private var picking = false
    @State private var picked: [Int] = []
    /// When a song was last dropped: a tap just after letting go isn't a tap (it would skip to it).
    @State private var movedAt = Date.distantPast
    /// Set once you scroll yourself, so the opening scroll to the queue stops trying.
    @State private var touched = false

    var body: some View {
        let history = Array(model.state.history.suffix(100))
        ScrollViewReader { proxy in
            List {
                if !history.isEmpty {
                    Section {
                        ForEach(history) { h in
                            if let s = model.song(h.song) {
                                QueueRow(song: s, detail: agoText(Date(timeIntervalSince1970: Double(h.at) / 1000)), dimmed: true) { player.playFromHistory(s) }
                                    .moveDisabled(true)
                                    .deleteDisabled(true)
                            }
                        }
                    } header: {
                        HStack {
                            Text("History").font(.title3.bold()).foregroundStyle(.primary)
                            Spacer()
                            Button("Clear") { model.clearHistory() }.font(.body).foregroundStyle(.secondary)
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
                        HStack {
                            VStack(alignment: .leading, spacing: 1) {
                                Text("Continue Playing").font(.title3.bold())
                                if let from = fromText { Text(from).font(.subheadline).foregroundStyle(.secondary) }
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
                            .disabled(player.upNext.count < 2)
                        }
                        if picking {
                            Text("Tap the songs to link, in the order they should play.").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    .padding(.top, 6)
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .moveDisabled(true)
                    .deleteDisabled(true)
                    .id("queueTop")
                    .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named("queuePanel")).minY } action: { anchorY = $0 }
                    .onDisappear { anchorY = nil }

                    // Rows keep their identity by song (and which copy of it), not by place: with
                    // places, every row after a dragged one changed identity and redrew in place,
                    // which made reordering flicker.
                    let up = player.upNext
                    ForEach(queueEntries(up), id: \.key) { entry in
                        let i = entry.offset
                        let s = entry.song
                        let g = model.group(of: s.id, playlistId: player.playlistId)
                        let gid = { (k: Int) in up.indices.contains(k) ? model.group(of: up[k].id, playlistId: player.playlistId)?.id : nil }
                        QueueRow(song: s, bar: g.map { groupColor($0, model) },
                                 barFirst: g != nil && gid(i - 1) != g?.id, barLast: g != nil && gid(i + 1) != g?.id,
                                 handle: !picking) {
                            if picking {
                                if let k = picked.firstIndex(of: i) { picked.remove(at: k) } else { picked.append(i) }
                                Haptics.tap()
                            } else if Date().timeIntervalSince(movedAt) > 0.6 {
                                player.jump(toUpNext: i)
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
                    .onMove { movedAt = Date(); player.moveInUpNext(from: $0, to: $1) }
                    .onDelete { player.removeFromUpNext($0) }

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

                    if player.upNext.isEmpty {
                        Text(player.repeatMode == .all ? "The queue starts again after this song." : "Nothing after this song.")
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
            .coordinateSpace(name: "queuePanel")
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { panelHeight = $0 }
            // Between History and the queue, it settles on the queue (the playing song is just
            // above it): when you scroll from History towards the queue and let go near it, or
            // pull a little History into view from the queue and let go.
            .onScrollPhaseChange { _, phase in
                if phase == .interacting { touched = true; anchorAtStart = anchorY; return }
                guard phase == .idle, let at = anchorY else { return }
                let y = at - restY
                let cameFromHistory = ((anchorAtStart ?? restY) - restY) > 2
                let snap = (y > 2 && y < panelHeight * 0.5) || (cameFromHistory && y < -2 && y > -panelHeight * 0.35)
                anchorAtStart = nil
                if snap {
                    withAnimation(.spring(response: 0.4, dampingFraction: 0.85)) { proxy.scrollTo("queueTop", anchor: .top) }
                    Haptics.tap()
                }
            }
            .onChange(of: player.upNext.map(\.id)) { _, _ in picked = [] }
            .task {
                // Start at the queue; History is above it. The panel is still sliding in, and a
                // List can ignore a scroll asked for that early (it opened at the top of History),
                // so ask again until the queue's top is at the top, for up to a second or until
                // you scroll yourself.
                var t = Transaction()
                t.disablesAnimations = true
                for _ in 0..<12 {
                    try? await Task.sleep(nanoseconds: 60_000_000)
                    if touched || Task.isCancelled { break }
                    withTransaction(t) { proxy.scrollTo("queueTop", anchor: .top) }
                    try? await Task.sleep(nanoseconds: 30_000_000)
                    if let y = anchorY, y < 40 { break }
                }
                restY = anchorY ?? 0
            }
        }
        .padding(.top, 8)
    }

    private var fromText: String? {
        if let id = player.playlistId, let p = model.playlist(id) { return "From \(p.name)" }
        if player.playlistId == FavoritesPlaylist.id { return "From Favorite Songs" }
        return nil
    }

    private var shuffleButton: some View {
        Menu {
            Button { player.setShuffle(.off) } label: { Label("Shuffle Off", systemImage: player.shuffle == .off ? "checkmark" : "") }
            Button { player.setShuffle(.shuffle) } label: { Label("Shuffle", systemImage: player.shuffle == .shuffle ? "checkmark" : "shuffle") }
            Button { player.setShuffle(.smart) } label: { Label("Smart Shuffle (artists spread out)", systemImage: player.shuffle == .smart ? "checkmark" : "sparkles") }
        } label: {
            QueueToggle(icon: player.shuffle == .smart ? "sparkles" : "shuffle", on: player.shuffle != .off)
        } primaryAction: {
            player.setShuffle(player.shuffle == .off ? (model.smartShuffle ? .smart : .shuffle) : .off)
        }
        .buttonStyle(.plain)
    }

    private var repeatButton: some View {
        Button { player.cycleRepeat() } label: {
            QueueToggle(icon: player.repeatMode == .one ? "repeat.1" : "repeat", on: player.repeatMode != .off)
        }
        .buttonStyle(.plain)
    }
}

/// Shuffle / repeat in the queue: a wide rounded button, light when on.
struct QueueToggle: View {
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

struct QueueRow: View {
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

/// "FLAC · 24/96" (or "MP3 · 320"), colored by quality: yellow lossless, green high, orange medium, red low.
struct QualityBadge: View {
    let song: Song
    let quality: StreamQuality?
    var details: AudioDetails? = nil

    var body: some View {
        let (text, color) = qualityLabel(song, quality, details)
        Text(text)
            .font(.system(size: 10, weight: .semibold))
            .padding(.horizontal, 7).padding(.vertical, 3)
            .foregroundStyle(color)
            .background(Capsule().fill(.black.opacity(0.3)))
    }
}


/// "16/44.1" from a bit depth and sample rate.
private func depthRate(_ bits: Int, _ rate: Int) -> String? {
    guard bits > 0, rate > 0 else { return nil }
    return "\(bits)/" + (rate % 1000 == 0 ? "\(rate / 1000)" : String(format: "%.1f", Double(rate) / 1000))
}

func qualityLabel(_ song: Song, _ quality: StreamQuality?, _ details: AudioDetails? = nil) -> (String, Color) {
    if let d = details {
        // An iPhone file, as it really is.
        if d.lossless { return ([d.codec, depthRate(d.bitDepth, d.sampleRate)].compactMap { $0 }.joined(separator: " · "), .yellow) }
        let color: Color = d.kbps >= 256 || d.kbps == 0 ? .green : (d.kbps >= 160 ? .orange : .red)
        return (d.kbps > 0 ? "\(d.codec) · \(d.kbps)" : d.codec, color)
    }
    if let q = quality, q != .original {
        let color: Color = q.kbps >= 256 ? .green : (q.kbps >= 160 ? .orange : .red)
        return ("MP3 · \(q.kbps)", color)
    }
    let format = AudioFormat.shared.codec(suffix: song.suffix, bitDepth: Int32(song.bitDepth), bitRate: Int32(song.bitRate))
    if AudioFormat.shared.isLossless(suffix: song.suffix, bitDepth: Int32(song.bitDepth), bitRate: Int32(song.bitRate)) {
        var text = format
        if song.bitDepth > 0 && song.sampleRate > 0 { text += " · \(song.bitDepth)/\(song.sampleRate % 1000 == 0 ? "\(song.sampleRate / 1000)" : String(format: "%.1f", Double(song.sampleRate) / 1000))" }
        return (text, .yellow)
    }
    let kbps = song.bitRate
    let color: Color = kbps >= 256 || kbps == 0 ? .green : (kbps >= 160 ? .orange : .red)
    return (kbps > 0 ? "\(format) · \(kbps)" : format, color)
}

func qualityDetails(_ song: Song, _ quality: StreamQuality?, _ details: AudioDetails? = nil, betterCopy: Bool = false) -> String {
    var lines: [String] = []
    if let d = details {
        lines.append(AudioFormat.shared.describe(codec: d.codec))
        if d.kbps > 0 { lines.append("Bit rate: \(d.kbps) kbps") }
        if d.sampleRate > 0 { lines.append("Sample rate: \(d.sampleRate) Hz") }
        if d.bitDepth > 0 { lines.append("Bit depth: \(d.bitDepth)-bit") }
    } else {
        lines.append(AudioFormat.shared.describe(codec: AudioFormat.shared.codec(suffix: song.suffix, bitDepth: Int32(song.bitDepth), bitRate: Int32(song.bitRate))))
        if song.bitRate > 0 { lines.append("Bit rate: \(song.bitRate) kbps") }
        if song.sampleRate > 0 { lines.append("Sample rate: \(song.sampleRate) Hz") }
        if song.bitDepth > 0 { lines.append("Bit depth: \(song.bitDepth)-bit") }
    }
    if betterCopy { lines.append("This iPhone's copy is compressed, so the server's lossless copy is playing.") }
    if let q = quality {
        lines.append(q == .original ? "Streaming the original file." : "Streaming as MP3 \(q.kbps) kbps (the server converts it).")
    } else {
        lines.append("Playing from this iPhone.")
    }
    return lines.joined(separator: "\n")
}

/// Where the song plays from: this iPhone or streaming from the server.
struct SourcePill: View {
    let source: SongSource
    var body: some View {
        Label(source == .device ? "iPhone" : (source == .saved ? "Saved" : "Streaming"),
              systemImage: source == .device ? "iphone" : (source == .saved ? "checkmark.icloud" : "icloud"))
            .font(.system(size: 10, weight: .semibold))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 7).padding(.vertical, 3)
            .background(Capsule().fill(.black.opacity(0.3)))
    }
}

struct SleepMenu: View {
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model
    var body: some View {
        Menu {
            if player.sleepAt != nil || player.sleepAtEndOfSong || player.sleepAtEndOfGroup != nil {
                Button("Turn Off Sleep Timer", role: .destructive) { player.cancelSleep() }
            }
            ForEach([15, 30, 45, 60, 90], id: \.self) { m in
                Button(m < 60 ? "\(m) minutes" : (m == 60 ? "1 hour" : "1½ hours")) { player.sleep(minutes: m) }
            }
            Button("End of Song") { player.sleepAtEndOfThisSong() }
            // A linked song: stop when its group is over.
            if let song = player.current, let group = model.group(of: song.id, playlistId: player.playlistId), group.songIds.count > 1 {
                Button("End of Linked Group") { player.sleepAtEndOfThisGroup(group.songIds) }
            }
        } label: {
            if let at = player.sleepAt {
                Label("Sleep Timer: \(formatTime(max(0, at.timeIntervalSinceNow)))", systemImage: "moon.fill")
            } else if player.sleepAtEndOfSong {
                Label("Sleep Timer: End of Song", systemImage: "moon.fill")
            } else if player.sleepAtEndOfGroup != nil {
                Label("Sleep Timer: End of Linked Group", systemImage: "moon.fill")
            } else {
                Label("Sleep Timer", systemImage: "moon")
            }
        }
    }
}

/// AirPlay and Bluetooth: where the sound goes.
struct AirPlayButton: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let v = AVRoutePickerView()
        v.prioritizesVideoDevices = false
        return v
    }
    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}


/// A linked song's group under the volume: one box per song, the playing one lit in the group's
/// color; tap another to play it (when it's in the queue near this one). Same as the Windows app.
struct LinkedGroupStrip: View {
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model

    var body: some View {
        if let song = player.current, let group = model.group(of: song.id, playlistId: player.playlistId), group.songIds.count > 1 {
            let color = groupColor(group, model)
            VStack(spacing: 6) {
            HStack(spacing: 4) {
                ForEach(group.songIds, id: \.self) { id in
                    let playing = id == song.id || model.song(id)?.id == song.id
                    Button {
                        // The group's songs sit next to the playing one in the queue.
                        let lo = max(0, player.index - group.songIds.count)
                        let hi = min(player.queue.count - 1, player.index + group.songIds.count)
                        if lo <= hi, let i = (lo...hi).first(where: { player.queue[$0].id == id || model.song(id)?.id == player.queue[$0].id }) {
                            player.jump(toIndex: i)
                        }
                    } label: {
                        Text(model.song(id)?.title ?? "Missing song")
                            .font(.caption.weight(playing ? .semibold : .regular)).lineLimit(1)
                            .foregroundStyle(playing ? .white : .white.opacity(0.7))
                            .padding(.horizontal, 6)
                            .frame(maxWidth: .infinity, minHeight: 30)
                            .background(RoundedRectangle(cornerRadius: 6).fill(playing ? color.opacity(0.85) : .white.opacity(0.09)))
                    }
                    .buttonStyle(.plain)
                    .disabled(playing)
                }
            }
            GroupProgressBar(group: group, color: color)
            }
        }
    }
}

/// The linked group's progress, under its songs: one piece per song (as long as the song), filled
/// as the group plays, with the group's name and its time played and left. It covers only the
/// group's songs queued together around the playing one, in the group's order ([queueRun], the
/// same rule as `GroupProgress.queueRun`), and hides when there aren't two; the queue keeps played
/// songs, so going back doesn't change it. Drag it (or tap it) to move through those songs.
struct GroupProgressBar: View {
    let group: LinkGroup
    let color: Color
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model
    @State private var dragging: Double? = nil

    var body: some View {
        let ids = group.songIds
        // The queue's songs named as the group names them (a song can show under another id).
        let named = player.queue.map { q in ids.contains(q.id) ? q.id : (ids.first { model.song($0)?.id == q.id } ?? q.id) }
        if let run = queueRun(named, player.index, ids) {
            bar(run: run, ids: ids)
        }
    }

    @ViewBuilder
    private func bar(run: ClosedRange<Int>, ids: [String]) -> some View {
        let at = player.index - run.lowerBound
        let lengths: [Int64] = run.enumerated().map { k, q in
            let secs = k == at && player.duration > 0 ? player.duration : player.queue[q].duration
            return Int64(secs * 1000)
        }
        let name = LinkedNames.shared.shown(name: group.name, titles: model.songs(ids).map(\.title))
        let boxed = lengths.map { KotlinLong(value: $0) }
        let total = Double(GroupProgress.shared.totalMs(lengths: boxed)) / 1000
        let fraction = dragging ?? GroupProgress.shared.fraction(lengths: boxed, playing: Int32(at), positionMs: Int64(player.position * 1000))
        VStack(spacing: 2) {
            GeometryReader { geo in
                let w = geo.size.width
                let gap: CGFloat = 3
                let usable = max(1, w - gap * CGFloat(max(0, lengths.count - 1)))
                let pieces = lengths.reduce(into: [(CGFloat, CGFloat)]()) { acc, len in
                    let x = (acc.last.map { $0.0 + $0.1 + gap }) ?? 0
                    acc.append((x, total > 0 ? usable * CGFloat(Double(len) / 1000 / total) : usable / CGFloat(lengths.count)))
                }
                let filled = CGFloat(fraction) * w
                ZStack(alignment: .leading) {
                    ForEach(Array(pieces.enumerated()), id: \.offset) { _, p in
                        Capsule().fill(.white.opacity(0.2)).frame(width: max(2, p.1)).offset(x: p.0)
                    }
                    ForEach(Array(pieces.enumerated()), id: \.offset) { _, p in
                        Capsule().fill(color.opacity(dragging == nil ? 0.9 : 1)).frame(width: max(2, p.1)).offset(x: p.0)
                    }
                    .mask(alignment: .leading) { Rectangle().frame(width: max(0, filled)) }
                }
                .frame(height: dragging == nil ? 5 : 9)
                .frame(maxHeight: .infinity)
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0)
                    .onChanged { v in dragging = min(max(0, v.location.x / w), 1) }
                    .onEnded { _ in
                        if let f = dragging { go(to: f, lengths: boxed, at: at, run: run) }
                        dragging = nil
                    })
                .animation(.spring(response: 0.25), value: dragging == nil)
            }
            .frame(height: 18)
            HStack {
                Text(formatTime(fraction * total))
                Spacer()
                Text(name).lineLimit(1).padding(.horizontal, 8)
                Spacer()
                Text("-" + formatTime(max(0, total - fraction * total)))
            }
            .font(.caption2.monospacedDigit())
            .foregroundStyle(.secondary)
        }
    }

    private func go(to fraction: Double, lengths: [KotlinLong], at: Int, run: ClosedRange<Int>) {
        let spot = GroupProgress.shared.spotAt(lengths: lengths, fraction: fraction)
        let i = Int(spot.index)
        let seconds = Double(spot.positionMs) / 1000
        if i == at { player.seek(to: seconds) } else { player.jump(toIndex: run.lowerBound + i, at: seconds) }
    }
}

/// The group's songs queued together around [current], in the group's order: the iPhone's copy of
/// `GroupProgress.queueRun` (:core). Nil when fewer than two are together.
func queueRun(_ queue: [String], _ current: Int, _ group: [String]) -> ClosedRange<Int>? {
    guard queue.indices.contains(current) else { return nil }
    let at = { (i: Int) in group.firstIndex(of: queue[i]) }
    guard at(current) != nil else { return nil }
    var from = current
    while from > 0, let a = at(from - 1), let b = at(from), a < b { from -= 1 }
    var to = current
    while to + 1 < queue.count, let a = at(to), let b = at(to + 1), b > a { to += 1 }
    return to > from ? from...to : nil
}

/// One Up Next row: the song, its place, and a key that stays with it when rows move (its id and
/// which copy of it, for a song queued more than once).
struct QueueEntry {
    let key: String
    let offset: Int
    let song: Song
}

func queueEntries(_ songs: [Song]) -> [QueueEntry] {
    var seen: [String: Int] = [:]
    return songs.enumerated().map { i, s in
        let n = seen[s.id, default: 0]
        seen[s.id] = n + 1
        return QueueEntry(key: "\(s.id)#\(n)", offset: i, song: s)
    }
}
