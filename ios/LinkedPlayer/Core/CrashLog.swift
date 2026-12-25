import Foundation

/// Keeps a note when the app crashes (Objective-C exceptions), shown with Copy on the next start.
enum CrashLog {
    static var lastCrash: String? { UserDefaults.standard.string(forKey: "lastCrash") }
    static func clear() { UserDefaults.standard.removeObject(forKey: "lastCrash") }

    static func install() {
        NSSetUncaughtExceptionHandler { e in // (it can't use anything from around it)
            let text = "\(e.name.rawValue): \(e.reason ?? "")\n" + e.callStackSymbols.prefix(40).joined(separator: "\n")
            UserDefaults.standard.set(text, forKey: "lastCrash")
            UserDefaults.standard.synchronize()
        }
    }
}
