import LinkedCore
import SwiftUI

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
                if !ui.showUpNext, let from = model.lists.playlistName(player.queue.playlistId) {
                    Text("Playing from \(from)").font(.caption.weight(.semibold)).foregroundStyle(.secondary).lineLimit(1)
                        .padding(.horizontal, 28)
                }
                if ui.showUpNext {
                    HStack(spacing: 14) {
                        ArtworkView(song: song, size: 64, corner: 8)
                            .matchedGeometryEffect(id: "art", in: space)
                            .onTapGesture { showUpNext(false) }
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
                            if v.translation.height < -60 { showUpNext(true) }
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
                        showUpNext(!ui.showUpNext)
                    } label: {
                        Image(systemName: "list.bullet").font(.title3.weight(.semibold))
                            .glassCircle(44, ui.showUpNext ? .regular.tint(.white.opacity(0.3)).interactive() : .regular.interactive())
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
                let playing = player.playing?.copy.song ?? s
                return AudioQuality(playing, player.playing?.copy.quality, model.library.deviceAudio[playing.id]).details(betterCopy: playing.id != s.id)
            } ?? "")
        }
        .alert("Save Up Next as a Playlist", isPresented: $naming) {
            TextField("Name", text: $name)
            Button("Save") {
                let ids = ([player.current].compactMap { $0 } + player.queue.upNext).map(\.id)
                model.lists.createPlaylist(name: name.isEmpty ? "Up Next" : name, songIds: ids)
                name = ""
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The playing song and everything after it.")
        }
        .onDisappear { ui.showUpNext = false }
    }

    private func showUpNext(_ on: Bool) {
        withAnimation(.spring(response: 0.45, dampingFraction: 0.85)) { ui.showUpNext = on }
    }

    private func titleBlock(_ song: Song?, big: Bool) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(song?.title ?? "Not Playing").font(big ? .title3.bold() : .headline).lineLimit(1)
            if let song {
                Button { ui.open(.artist(song.libraryArtist)) } label: {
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
            Button { model.lists.toggleFavorite(song) } label: {
                Image(systemName: model.lists.isFavorite(song) ? "star.fill" : "star")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(model.lists.isFavorite(song) ? model.settings.accent.color : .primary)
                    .contentTransition(.symbolEffect(.replace))
                    .glassCircle(44)
            }
            .buttonStyle(.plain)
            Menu {
                SleepMenu()
                Button { player.setLoopPoint() } label: {
                    Label(player.loopA == nil ? "A–B Loop: Set A" : (player.loopB == nil ? "A–B Loop: Set B" : "Stop A–B Loop"), systemImage: "repeat")
                }
                Button { naming = true } label: { Label("Save Up Next as a Playlist…", systemImage: "text.badge.plus") }
                Divider()
                SongMenu(song: song, playlistId: player.queue.playlistId)
            } label: {
                Image(systemName: "ellipsis")
                    .font(.body.weight(.semibold))
                    .frame(width: 44, height: 44)
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .glassEffect(.regular.interactive(), in: .circle)
            .overlay(alignment: .topTrailing) {
                if player.toolOn { Circle().fill(model.settings.accent.color).frame(width: 9, height: 9).padding(2).allowsHitTesting(false) }
            }
        }
    }

    /// Previous, play and next: an icon on a glass circle.
    private func transport(_ name: String, icon: CGFloat, circle: CGFloat, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: name).font(.system(size: icon))
                .contentTransition(.symbolEffect(.replace))
                .glassCircle(circle)
        }
        .buttonStyle(.plain)
    }
}

/// The cover's colors filling the whole screen behind Now Playing (like Apple Music), dark enough
/// for its dimmed text on any cover (the shared CoverColors, as on Android).
private struct NowPlayingBackground: View {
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
