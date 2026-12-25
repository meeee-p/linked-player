import Foundation

/// Where files live: Application Support/LinkedPlayer.
enum Files {
    static let dir: URL = {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("LinkedPlayer", isDirectory: true)
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        return base
    }()
    static func url(_ name: String) -> URL { dir.appendingPathComponent(name) }

    /// Writes one file at a time, in the order asked.
    private static let disk = DispatchQueue(label: "files", qos: .utility)
    private static let lock = NSLock()
    /// How often each file was asked to be saved: what's waiting and no longer the newest isn't written.
    private static var asked: [String: Int] = [:]

    private static func turn(_ name: String) -> Int {
        lock.withLock {
            asked[name, default: 0] += 1
            return asked[name] ?? 0
        }
    }

    /// Saves in the background, so the screen and the music don't wait for a big file.
    static func saveLater<T: Encodable>(_ value: T, _ name: String) {
        let mine = turn(name)
        disk.async {
            guard lock.withLock({ asked[name] == mine }), let data = try? JSONEncoder().encode(value) else { return }
            do { try data.write(to: url(name), options: .atomic) } catch {
                DebugLog.error("app", "Couldn't save \(name): \(error.localizedDescription)")
            }
        }
    }

    /// Saves now. Returns whether it reached the disk.
    @discardableResult
    static func save<T: Encodable>(_ value: T, _ name: String) -> Bool {
        guard let data = try? JSONEncoder().encode(value) else { return false }
        _ = turn(name)
        return disk.sync { (try? data.write(to: url(name), options: .atomic)) != nil }
    }

    /// Waits for what's still being saved (the app goes to the background, where iOS may stop it).
    static func finish() { disk.sync {} }

    static func delete(_ name: String) {
        _ = turn(name)
        disk.sync { try? FileManager.default.removeItem(at: url(name)) }
    }

    static func load<T: Decodable>(_ type: T.Type, _ name: String) -> T? {
        try? loadChecked(type, name)
    }

    /// Like `load`, but a file that exists and can't be read throws, after a copy of it is kept as
    /// `<name>.unreadable-<time>` (so nothing in it is lost for good). A missing file gives nil.
    static func loadChecked<T: Decodable>(_ type: T.Type, _ name: String) throws -> T? {
        guard let data = try? Data(contentsOf: url(name)) else { return nil }
        do {
            return try JSONDecoder().decode(type, from: data)
        } catch {
            let kept = url("\(name).unreadable-\(Int(Date().timeIntervalSince1970))")
            try? data.write(to: kept, options: .atomic)
            DebugLog.error("app", "Couldn't read \(name) (\(error.localizedDescription)); a copy was kept")
            throw error
        }
    }
}
