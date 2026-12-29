import SwiftUI
import Observation

enum ThemeMode: String, CaseIterable, Identifiable {
    case system = "Match iPhone", light = "Light", dark = "Dark"
    var id: String { rawValue }
    var scheme: ColorScheme? {
        switch self {
        case .system: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }
}

/// The accent colors (the same choices as the Android app). Purple is the app icon's, and the default.
enum AccentChoice: String, CaseIterable, Identifiable {
    case red = "Red", pink = "Pink", orange = "Orange", green = "Green", teal = "Teal", blue = "Blue", indigo = "Indigo", purple = "Purple"
    var id: String { rawValue }
    var color: Color {
        switch self {
        case .red: return Color(red: 1.0, green: 0.231, blue: 0.188)
        case .pink: return Color(red: 1.0, green: 0.176, blue: 0.333)
        case .orange: return Color(red: 1.0, green: 0.584, blue: 0.0)
        case .green: return Color(red: 0.204, green: 0.78, blue: 0.349)
        case .teal: return Color(red: 0.188, green: 0.69, blue: 0.78)
        case .blue: return Color(red: 0.0, green: 0.478, blue: 1.0)
        case .indigo: return Color(red: 0.345, green: 0.337, blue: 0.839)
        case .purple: return Color(red: 0.686, green: 0.322, blue: 0.871)
        }
    }
}

/// The settings of this iPhone (not synced), saved the moment they change. What a change sets off is
/// here too: reading a setting at start sets nothing off.
@Observable
@MainActor
final class Settings {
    var accent: AccentChoice = saved("accent", .purple) { didSet { save("accent", accent) } }
    var theme: ThemeMode = saved("theme", .system) { didSet { save("theme", theme) } }
    /// The kind of shuffle last chosen: smart (artists spread out) or plain.
    var smartShuffle: Bool = saved("smartShuffle", true) { didSet { save("smartShuffle", smartShuffle) } }
    /// Volume leveling: "Off", "Track" (by song) or "Album" (as :core's `VolumeLeveling`).
    var leveling: String = saved("leveling", "Off") { didSet { save("leveling", leveling); Player.shared.applyLeveling() } }
    var songSort: SongSort = saved("songSort", .artist) { didSet { save("songSort", songSort) } }
    var albumSort: AlbumSort = saved("albumSort", .artist) { didSet { save("albumSort", albumSort) } }
    var wifiQuality: StreamQuality = saved("wifiQuality", .original) { didSet { save("wifiQuality", wifiQuality) } }
    var mobileQuality: StreamQuality = saved("mobileQuality", .high) { didSet { save("mobileQuality", mobileQuality) } }
    /// Show the iPhone's own music (synced from iTunes / Finder).
    var useDeviceLibrary: Bool = saved("useDeviceLibrary", true) { didSet { save("useDeviceLibrary", useDeviceLibrary); library.rebuild() } }
    /// Hide server songs that are also on the iPhone.
    var hideCopies: Bool = saved("hideCopies", true) { didSet { save("hideCopies", hideCopies); library.rebuild() } }
    var artColors: Bool = saved("artColors", true) { didSet { save("artColors", artColors) } }
    /// Stream the server's lossless copy instead of the iPhone's compressed one (at Original quality).
    var preferBetterCopy: Bool = saved("preferBetterCopy", true) { didSet { save("preferBetterCopy", preferBetterCopy) } }
    /// Offline mode (as on Android): only songs that can play without a connection are shown and
    /// queued. It's also on by itself without a connection or when the server can't be reached (`Library.offline`).
    var offline: Bool = saved("offline", false) { didSet { save("offline", offline); library.refreshSaved() } }
    /// Offline, playlists show only the songs that can play now.
    var onlyPlayable: Bool = saved("onlyPlayable", false) { didSet { save("onlyPlayable", onlyPlayable) } }

    /// The streaming quality for the current network.
    var quality: StreamQuality { NetworkState.shared.isExpensive ? mobileQuality : wifiQuality }

    private var library: Library { AppModel.shared.library }

}

private func saved<T>(_ key: String, _ usual: T) -> T { UserDefaults.standard.object(forKey: key) as? T ?? usual }
private func saved<T: RawRepresentable<String>>(_ key: String, _ usual: T) -> T { UserDefaults.standard.string(forKey: key).flatMap(T.init(rawValue:)) ?? usual }
private func save(_ key: String, _ value: Any) { UserDefaults.standard.set(value, forKey: key) }
private func save(_ key: String, _ value: some RawRepresentable<String>) { UserDefaults.standard.set(value.rawValue, forKey: key) }
