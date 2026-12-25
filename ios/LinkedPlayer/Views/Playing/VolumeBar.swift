import AVKit
import MediaPlayer
import SwiftUI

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
private final class SystemVolume {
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

private struct HiddenVolumeView: UIViewRepresentable {
    func makeUIView(context: Context) -> UIView {
        let holder = UIView(frame: .zero)
        holder.clipsToBounds = true
        holder.addSubview(SystemVolume.shared.view)
        return holder
    }
    func updateUIView(_ uiView: UIView, context: Context) {}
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
