import Foundation

/// "3.0.0 (build 57)"
let appVersion: String = {
    func info(_ key: String) -> String { Bundle.main.object(forInfoDictionaryKey: key) as? String ?? "" }
    return "\(info("CFBundleShortVersionString")) (build \(info("CFBundleVersion")))"
}()
