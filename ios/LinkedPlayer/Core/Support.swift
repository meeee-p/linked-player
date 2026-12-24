import Foundation
import MediaPlayer
import AVFoundation
import CoreMedia
import AudioToolbox
import Network
import UIKit

/// Haptic taps, as in the Android app.
enum Haptics {
    static func tap() { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
    static func success() { UINotificationFeedbackGenerator().notificationOccurred(.success) }
}

/// Whether the iPhone is on mobile data (or another expensive network), for the streaming quality.
final class NetworkState: @unchecked Sendable {
    static let shared = NetworkState()
    private let monitor = NWPathMonitor()
    private(set) var isExpensive = false
    private var lastKind = ""

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            self?.isExpensive = path.isExpensive
            let kind = path.status != .satisfied ? "no connection"
                : path.usesInterfaceType(.wifi) ? "Wi-Fi" : path.usesInterfaceType(.cellular) ? "mobile data" : "other"
            if kind != self?.lastKind { self?.lastKind = kind; DebugLog.info("network", "On \(kind)") }
            let none = path.status != .satisfied
            Task { @MainActor in
                AppModel.shared.noConnection = none
                if !none { StreamCache.hurry() }
            }
        }
        monitor.start(queue: DispatchQueue(label: "network"))
    }
}

/// The iPhone's own music library (synced from iTunes or Finder). Read-only: iOS doesn't let apps
/// change it. Songs from Apple Music (copy-protected) have no file and are left out.
enum DeviceLibrary {
    static var authorized: Bool { MPMediaLibrary.authorizationStatus() == .authorized }

    static func requestAccess() async -> Bool {
        if authorized { return true }
        return await withCheckedContinuation { cont in
            MPMediaLibrary.requestAuthorization { status in cont.resume(returning: status == .authorized) }
        }
    }

    static func songs() async -> [Song] {
        guard await requestAccess() else { return [] }
        return await Task.detached(priority: .userInitiated) { () -> [Song] in
            let items = MPMediaQuery.songs().items ?? []
            return items.compactMap { item -> Song? in
                guard let url = item.assetURL, !item.hasProtectedAsset, item.mediaType.contains(.music) else { return nil }
                let artist = item.artist ?? "Unknown artist"
                var albumArtist = item.albumArtist ?? ""
                if albumArtist == artist { albumArtist = "" }
                let year = Calendar.current.component(.year, from: item.releaseDate ?? .distantPast)
                return Song(
                    id: "device:\(item.persistentID)",
                    title: item.title ?? "Unknown title",
                    artist: artist,
                    album: item.albumTitle ?? "Unknown album",
                    albumArtist: albumArtist,
                    albumId: "device-album:\(item.albumPersistentID)",
                    duration: item.playbackDuration,
                    track: item.albumTrackNumber,
                    disc: item.discNumber,
                    year: year > 1 ? year : 0,
                    genre: item.genre ?? "",
                    created: item.dateAdded,
                    coverArt: nil,
                    suffix: url.pathExtension.lowercased(),
                    assetURL: url.absoluteString
                )
            }
        }.value
    }

    /// The cover of an iPhone song.
    static func artwork(_ song: Song, size: CGFloat) -> UIImage? {
        guard song.isDevice, let pid = UInt64(song.id.dropFirst("device:".count)) else { return nil }
        let q = MPMediaQuery.songs()
        q.addFilterPredicate(MPMediaPropertyPredicate(value: NSNumber(value: pid), forProperty: MPMediaItemPropertyPersistentID))
        return q.items?.first?.artwork?.image(at: CGSize(width: size, height: size))
    }
}

/// What an audio file really is (the iPhone's own songs say only "m4a"): codec, lossless or not,
/// bit rate, sample rate, bit depth.
struct AudioDetails: Sendable, Equatable {
    var codec: String
    var lossless: Bool
    var kbps: Int
    var sampleRate: Int
    var bitDepth: Int
}

enum AudioProbe {
    static func probe(_ url: URL) async -> AudioDetails? {
        let asset = AVURLAsset(url: url)
        guard let track = try? await asset.loadTracks(withMediaType: .audio).first,
              let desc = (try? await track.load(.formatDescriptions))?.first else { return nil }
        let rate = (try? await track.load(.estimatedDataRate)) ?? 0
        let kbps = Int(rate / 1000)
        let asbd = CMAudioFormatDescriptionGetStreamBasicDescription(desc)?.pointee
        let sampleRate = Int(asbd?.mSampleRate ?? 0)
        var bits = Int(asbd?.mBitsPerChannel ?? 0)
        switch CMFormatDescriptionGetMediaSubType(desc) {
        case kAudioFormatAppleLossless:
            // ALAC keeps its source bit depth in the format flags.
            switch asbd?.mFormatFlags ?? 0 {
            case 1: bits = 16
            case 2: bits = 20
            case 3: bits = 24
            case 4: bits = 32
            default: break
            }
            return AudioDetails(codec: "ALAC", lossless: true, kbps: kbps, sampleRate: sampleRate, bitDepth: bits)
        case kAudioFormatFLAC:
            return AudioDetails(codec: "FLAC", lossless: true, kbps: kbps, sampleRate: sampleRate, bitDepth: bits)
        case kAudioFormatLinearPCM:
            return AudioDetails(codec: "PCM", lossless: true, kbps: kbps, sampleRate: sampleRate, bitDepth: bits)
        case kAudioFormatMPEGLayer3:
            return AudioDetails(codec: "MP3", lossless: false, kbps: kbps, sampleRate: sampleRate, bitDepth: 0)
        default:
            return AudioDetails(codec: "AAC", lossless: false, kbps: kbps, sampleRate: sampleRate, bitDepth: 0)
        }
    }
}
