import Foundation
import UIKit
import LinkedCore

/// The debug log: errors and warnings, one line each, in Application Support/LinkedPlayer/debug.log,
/// kept for a week (3,000 lines at most), with passwords, tokens and server addresses taken out
/// (shared `DebugText`, the same as the Android and Windows apps). Settings → About → Copy Debug Log.
enum DebugLog {
    private static let queue = DispatchQueue(label: "debug-log", qos: .utility)
    private static var writes = 0
    private static var file: URL { Files.dir.appendingPathComponent("debug.log") }

    private static let stamp: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return f
    }()

    static func info(_ area: String, _ message: String) { add("I", area, message) }
    static func warn(_ area: String, _ message: String) { add("W", area, message) }
    static func error(_ area: String, _ message: String) { add("E", area, message) }

    private static func add(_ level: Character, _ area: String, _ message: String) {
        let time = stamp.string(from: Date())
        let code = unichar(level.utf16.first ?? 73)
        let line = DebugText.shared.line(timeText: time, level: code, area: area, message: message)
        queue.async {
            let data = Data((line + "\n").utf8)
            if let h = try? FileHandle(forWritingTo: file) {
                h.seekToEndOfFile()
                h.write(data)
                try? h.close()
            } else {
                try? data.write(to: file)
            }
            writes += 1
            if writes % 200 == 1 { trim() }
        }
    }

    private static func trim() {
        guard let text = try? String(contentsOf: file, encoding: .utf8) else { return }
        let lines = text.split(separator: "\n").map(String.init)
        let oldest = String(stamp.string(from: Date().addingTimeInterval(-Double(DebugText.shared.MAX_DAYS) * 86_400)).prefix(10))
        let kept = DebugText.shared.trim(lines: lines, oldestDate: oldest)
        if kept.count != lines.count { try? (kept.joined(separator: "\n") + "\n").write(to: file, atomically: true, encoding: .utf8) }
    }

    /// The whole log with a header naming the app and the phone.
    static func text() -> String {
        let version = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "") +
            " (build " + (Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "") + ")"
        let body = queue.sync { (try? String(contentsOf: file, encoding: .utf8)) ?? "" }
        return "== Linked Player for iPhone \(version) · \(UIDevice.current.model) · iOS \(UIDevice.current.systemVersion) ==\n" +
            (body.isEmpty ? "(nothing logged)\n" : body)
    }

    static func clear() { queue.async { try? Data().write(to: file) } }
}
