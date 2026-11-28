import SwiftUI
import AVKit
import MediaPlayer

struct NowPlayingView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(UIState.self) private var ui
    @Environment(\.dismiss) private var dismiss
    @State private var showUpNext = false
    @State private var showQuality = false

    var body: some View {
        let song = player.current
        VStack(spacing: 0) {
            Capsule().fill(.secondary.opacity(0.5)).frame(width: 38, height: 5).padding(.top, 8)
            Spacer(minLength: 12)
            ArtworkView(song: song, size: 330, corner: 12)
                .shadow(color: .black.opacity(0.3), radius: player.isPlaying ? 24 : 8, y: 10)
                .scaleEffect(player.isPlaying ? 1 : 0.82)
                .animation(.spring(response: 0.45, dampingFraction: 0.7), value: player.isPlaying)
            Spacer(minLength: 16)
            HStack(alignment: .center) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(song?.title ?? "Not Playing").font(.title3.bold()).lineLimit(1)
                    Text(song?.artist ?? "").font(.title3).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer()
                if let song {
                    Button { model.toggleFavorite(song) } label: {
                        Image(systemName: model.isFavorite(song) ? "star.fill" : "star").font(.title3)
                            .foregroundStyle(model.isFavorite(song) ? model.accent.color : .secondary)
                    }
                    .buttonStyle(.plain)
                    .frame(width: 40, height: 40)
                    Menu {
                        Button { showUpNext = true } label: { Label("Up Next", systemImage: "list.bullet") }
                        SleepMenu()
                        Button { player.setLoopPoint() } label: {
                            Label(player.loopA == nil ? "A–B Loop: Set A" : (player.loopB == nil ? "A–B Loop: Set B" : "Stop A–B Loop"), systemImage: "repeat")
                        }
                        Button { Task { await Radio.start(from: song) } } label: { Label("Start Radio", systemImage: "dot.radiowaves.left.and.right") }
                        Divider()
                        SongMenu(song: song, playlistId: player.playlistId)
                    } label: {
                        Image(systemName: "ellipsis").font(.title3).frame(width: 40, height: 40)
                            .overlay(alignment: .topTrailing) {
                                if player.anyToolOn { Circle().fill(model.accent.color).frame(width: 7, height: 7).offset(x: -6, y: 8) }
                            }
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 28)

            ProgressBar().padding(.horizontal, 28).padding(.top, 14)

            HStack(spacing: 8) {
                if let song {
                    let playing = player.playingFrom ?? song
                    QualityBadge(song: playing, quality: player.streamQuality, details: model.deviceAudio[playing.id])
                        .onTapGesture { showQuality = true }
                    SourcePill(source: player.source)
                }
            }
            .padding(.top, 4)

            HStack(spacing: 52) {
                Button { player.previous() } label: { Image(systemName: "backward.fill").font(.system(size: 30)) }
                Button { player.toggle() } label: {
                    Image(systemName: player.isPlaying ? "pause.fill" : "play.fill").font(.system(size: 46))
                        .contentTransition(.symbolEffect(.replace))
                }
                .frame(width: 70)
                Button { player.next() } label: { Image(systemName: "forward.fill").font(.system(size: 30)) }
            }
            .buttonStyle(.plain)
            .padding(.vertical, 22)

            HStack(spacing: 10) {
                Image(systemName: "speaker.fill").font(.caption).foregroundStyle(.secondary)
                VolumeSlider().frame(height: 30)
                Image(systemName: "speaker.wave.3.fill").font(.caption).foregroundStyle(.secondary)
            }
            .padding(.horizontal, 28)

            HStack {
                Spacer()
                AirPlayButton().frame(width: 44, height: 44)
                Spacer()
                Button { showUpNext = true } label: { Image(systemName: "list.bullet").font(.title3) }
                    .buttonStyle(.plain)
                    .frame(width: 44, height: 44)
                Spacer()
            }
            .padding(.top, 8)
            .padding(.bottom, 12)
        }
        .background { NowPlayingBackground(song: song) }
        .gesture(DragGesture(minimumDistance: 30).onEnded { v in
            if v.translation.height < -80 { showUpNext = true }
        })
        .sheet(isPresented: $showUpNext) { UpNextView() }
        .alert("Audio Quality", isPresented: $showQuality) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(song.map { s in
                let playing = player.playingFrom ?? s
                return qualityDetails(playing, player.streamQuality, model.deviceAudio[playing.id], betterCopy: playing.id != s.id)
            } ?? "")
        }
    }
}

/// A blurred copy of the cover behind Now Playing, like Apple Music.
struct NowPlayingBackground: View {
    let song: Song?
    var body: some View {
        ZStack {
            Color(.systemBackground)
            ArtworkView(song: song, size: 600, corner: 0)
                .blur(radius: 60)
                .opacity(0.55)
                .scaleEffect(1.6)
        }
        .ignoresSafeArea()
    }
}

/// The flat progress bar: thicker while you drag it; the lighter part is what has loaded.
struct ProgressBar: View {
    @Environment(Player.self) private var player
    @Environment(AppModel.self) private var model
    @State private var dragging: Double? = nil

    var body: some View {
        let duration = max(player.duration, 1)
        let shown = dragging ?? player.position
        VStack(spacing: 6) {
            GeometryReader { geo in
                let w = geo.size.width
                ZStack(alignment: .leading) {
                    Capsule().fill(.secondary.opacity(0.25))
                    if player.source == .streaming {
                        Capsule().fill(.secondary.opacity(0.35)).frame(width: w * min(1, player.buffered / duration))
                    }
                    Capsule().fill(dragging == nil ? Color.primary.opacity(0.75) : model.accent.color).frame(width: w * min(1, max(0, shown / duration)))
                }
                .frame(height: dragging == nil ? 6 : 12)
                .frame(maxHeight: .infinity)
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0)
                    .onChanged { v in dragging = min(max(0, v.location.x / w), 1) * duration }
                    .onEnded { _ in
                        if let t = dragging { player.seek(to: t) }
                        dragging = nil
                    })
                .animation(.spring(response: 0.25), value: dragging == nil)
            }
            .frame(height: 20)
            HStack {
                Text(formatTime(shown)).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                Spacer()
                Text("-" + formatTime(max(0, duration - shown))).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            }
        }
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
            .font(.caption2.weight(.semibold))
            .padding(.horizontal, 8).padding(.vertical, 3)
            .foregroundStyle(color)
            .overlay(Capsule().stroke(color.opacity(0.7), lineWidth: 1))
    }
}

private let lossless: Set<String> = ["flac", "alac", "wav", "aiff", "aif", "ape", "wv"]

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
    let format = song.suffix.isEmpty ? "Audio" : song.suffix.uppercased()
    if lossless.contains(song.suffix.lowercased()) || (song.suffix.lowercased() == "m4a" && song.bitDepth > 0) {
        var text = format == "M4A" ? "ALAC" : format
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
        lines.append("Format: \(d.codec)\(d.lossless ? " (lossless)" : "")")
        if d.kbps > 0 { lines.append("Bit rate: \(d.kbps) kbps") }
        if d.sampleRate > 0 { lines.append("Sample rate: \(d.sampleRate) Hz") }
        if d.bitDepth > 0 { lines.append("Bit depth: \(d.bitDepth)-bit") }
    } else {
        lines.append("File: \(song.suffix.isEmpty ? "unknown" : song.suffix.uppercased())")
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
            .font(.caption2.weight(.semibold))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 8).padding(.vertical, 3)
            .overlay(Capsule().stroke(.secondary.opacity(0.5), lineWidth: 1))
    }
}

struct SleepMenu: View {
    @Environment(Player.self) private var player
    var body: some View {
        Menu {
            if player.sleepAt != nil || player.sleepAtEndOfSong {
                Button("Turn Off Sleep Timer", role: .destructive) { player.cancelSleep() }
            }
            ForEach([15, 30, 45, 60, 90], id: \.self) { m in
                Button(m < 60 ? "\(m) minutes" : (m == 60 ? "1 hour" : "1½ hours")) { player.sleep(minutes: m) }
            }
            Button("End of Song") { player.sleepAtEndOfThisSong() }
        } label: {
            if let at = player.sleepAt {
                Label("Sleep Timer: \(formatTime(max(0, at.timeIntervalSinceNow)))", systemImage: "moon.fill")
            } else if player.sleepAtEndOfSong {
                Label("Sleep Timer: End of Song", systemImage: "moon.fill")
            } else {
                Label("Sleep Timer", systemImage: "moon")
            }
        }
    }
}

/// The phone's volume (iOS only lets apps change it through the system slider).
struct VolumeSlider: UIViewRepresentable {
    func makeUIView(context: Context) -> MPVolumeView {
        let v = MPVolumeView(frame: .zero)
        v.showsVolumeSlider = true
        return v
    }
    func updateUIView(_ uiView: MPVolumeView, context: Context) {}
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

// MARK: Up Next

struct UpNextView: View {
    @Environment(AppModel.self) private var model
    @Environment(Player.self) private var player
    @Environment(\.dismiss) private var dismiss
    @State private var naming = false
    @State private var name = ""

    var body: some View {
        NavigationStack {
            List {
                let history = Array(model.state.history.suffix(100))
                if !history.isEmpty {
                    Section {
                        ForEach(history) { h in
                            if let s = model.song(h.song) {
                                Button { player.play([s]) } label: {
                                    HStack(spacing: 12) {
                                        ArtworkView(song: s, size: 40)
                                        VStack(alignment: .leading) {
                                            Text(s.title).lineLimit(1).foregroundStyle(.secondary)
                                            Text("\(s.artist) · \(agoText(Date(timeIntervalSince1970: Double(h.at) / 1000)))").font(.caption).foregroundStyle(.tertiary).lineLimit(1)
                                        }
                                    }
                                }
                                .buttonStyle(.plain)
                                .moveDisabled(true)
                                .deleteDisabled(true)
                            }
                        }
                    } header: {
                        HStack {
                            Text("History")
                            Spacer()
                            Button("Clear") { model.clearHistory() }.font(.caption)
                        }
                    }
                }
                if let current = player.current {
                    Section("Now Playing") {
                        HStack(spacing: 12) {
                            ArtworkView(song: current, size: 44)
                            VStack(alignment: .leading) {
                                Text(current.title).lineLimit(1)
                                Text(current.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                            }
                        }
                        .moveDisabled(true)
                        .deleteDisabled(true)
                    }
                }
                Section {
                    ForEach(Array(player.upNext.enumerated()), id: \.offset) { i, s in
                        Button { player.jump(toUpNext: i) } label: {
                            HStack(spacing: 12) {
                                ArtworkView(song: s, size: 44)
                                VStack(alignment: .leading) {
                                    Text(s.title).lineLimit(1)
                                    Text(s.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                        .listRowBackground(model.group(of: s.id, playlistId: player.playlistId).map {
                            LinkBarBackground(color: groupColor($0, model), grouped: true)
                        })
                    }
                    .onMove { player.moveInUpNext(from: $0, to: $1) }
                    .onDelete { player.removeFromUpNext($0) }
                } header: {
                    HStack {
                        Text("Up Next")
                        Spacer()
                        Menu {
                            Button { player.setShuffle(.off) } label: { Label("Shuffle Off", systemImage: player.shuffle == .off ? "checkmark" : "") }
                            Button { player.setShuffle(.shuffle) } label: { Label("Shuffle", systemImage: player.shuffle == .shuffle ? "checkmark" : "shuffle") }
                            Button { player.setShuffle(.smart) } label: { Label("Smart Shuffle", systemImage: player.shuffle == .smart ? "checkmark" : "sparkles") }
                        } label: {
                            Image(systemName: player.shuffle == .smart ? "sparkles" : "shuffle")
                                .foregroundStyle(player.shuffle == .off ? Color.secondary : model.accent.color)
                        }
                        Button { player.cycleRepeat() } label: {
                            Image(systemName: player.repeatMode == .one ? "repeat.1" : "repeat")
                                .foregroundStyle(player.repeatMode == .off ? Color.secondary : model.accent.color)
                        }
                        .padding(.leading, 12)
                    }
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("Up Next")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button { naming = true } label: { Image(systemName: "text.badge.plus") }
                        .disabled(player.current == nil)
                }
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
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
        }
    }
}
