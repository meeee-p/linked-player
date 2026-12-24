import AVFoundation
import UIKit

/// Keeps the app running while the music waits for data with the screen off. iOS freezes an app a few
/// seconds after it goes quiet in the background, and a frozen app can't load the rest of the song: the
/// music would stay off even when the connection is back. So until it plays again, the app plays silence.
@MainActor
final class StayAwake {
    private var task = UIBackgroundTaskIdentifier.invalid
    private var later: Task<Void, Never>?
    private lazy var silence: AVAudioPlayer? = {
        let player = try? AVAudioPlayer(data: Self.wav)
        player?.numberOfLoops = -1
        return player
    }()

    var on = false {
        didSet {
            guard on != oldValue else { return }
            later?.cancel()
            if on {
                // iOS gives half a minute for the asking. The silence only comes in when that long may be needed.
                task = UIApplication.shared.beginBackgroundTask { [weak self] in
                    MainActor.assumeIsolated { self?.endTask() }
                }
                later = Task { [weak self] in
                    try? await Task.sleep(nanoseconds: 1_500_000_000)
                    if !Task.isCancelled { self?.silence?.play() }
                }
            } else {
                silence?.pause()
                endTask()
            }
        }
    }

    private func endTask() {
        guard task != .invalid else { return }
        UIApplication.shared.endBackgroundTask(task)
        task = .invalid
    }

    /// One second of nothing: 8000 samples of 16 bits.
    private static let wav: Data = {
        var d = Data()
        func text(_ s: String) { d.append(contentsOf: Array(s.utf8)) }
        func number<T: FixedWidthInteger>(_ n: T) { withUnsafeBytes(of: n.littleEndian) { d.append(contentsOf: $0) } }
        text("RIFF"); number(UInt32(36 + 16000)); text("WAVEfmt "); number(UInt32(16))
        number(UInt16(1)); number(UInt16(1)); number(UInt32(8000)); number(UInt32(16000)); number(UInt16(2)); number(UInt16(16))
        text("data"); number(UInt32(16000)); d.append(Data(count: 16000))
        return d
    }()
}
