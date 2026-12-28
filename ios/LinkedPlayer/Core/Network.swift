import Foundation
import Network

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
            let changed = kind != self?.lastKind
            if changed { self?.lastKind = kind; DebugLog.info("network", "On \(kind)") }
            let none = path.status != .satisfied
            Task { @MainActor in
                AppModel.shared.library.noConnection = none
                if !none { StreamCache.hurry() }
                // Another network (left home, say): the server may be gone, or back.
                if changed { AppModel.shared.server.checkAgain() }
            }
        }
        monitor.start(queue: DispatchQueue(label: "network"))
    }
}

extension URLRequest {
    /// Sends [fields] as a form, for values too long for an address.
    mutating func setForm(_ fields: [String: String]) {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        func coded(_ text: String) -> String { text.addingPercentEncoding(withAllowedCharacters: allowed) ?? "" }
        httpMethod = "POST"
        setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        httpBody = Data(fields.map { coded($0.key) + "=" + coded($0.value) }.joined(separator: "&").utf8)
    }
}
