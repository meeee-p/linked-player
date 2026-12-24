import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking // Linux, where tools/dev/check.sh tests this file
#endif

/// One server song on its way to this iPhone. It's written to a file as it arrives, so it can play
/// while it loads ([SongLoader]), and it's kept whole at the end. Made for connections that come and go:
///  - a connection that drops, or goes quiet for [quiet] seconds, is made again and goes on where it was;
///  - it never gives up on the connection by itself: whoever needs the song decides how long to wait;
///  - a song the server converts as it goes has no known size and can't be picked up halfway until it's
///    ready: then it comes from the start again, over the same bytes.
/// Only an answer that says the song isn't there (or [maxRefusals] errors in a row) is a [failure].
/// Everything in here happens on [queue].
final class SongDownload: @unchecked Sendable {
    static let queue = DispatchQueue(label: "song-downloads")
    /// Seconds without data before a connection counts as lost.
    static var quiet: TimeInterval = 15
    private static let maxRefusals = 4
    private static let pauses: [Double] = [0.2, 0.5, 1, 2, 3]

    let url: URL
    /// Where the song goes once it's whole; until then it's in [part].
    let target: URL
    private let part: URL
    private var file: FileHandle?

    /// The bytes that are here, and how many there are in all (known once the server says, or at the end).
    private(set) var have = IndexSet()
    private(set) var total: Int?
    private(set) var done = false
    private(set) var failure: String?
    /// Told about every change (bytes, size, end, failure).
    var onChange: [() -> Void] = []
    /// For the debug log: what went wrong on the way.
    var log: (String) -> Void = { _ in }

    private var task: URLSessionDataTask?
    private var running = false
    /// Where the connection writes next, and where the player last asked for something that isn't here.
    private var cursor = 0
    private var wanted = 0
    /// Whether the connection asked for a part of the song.
    private var askedPart = false
    /// Whether the server can send a part of the song (nil: not known yet).
    private(set) var partial: Bool?
    private var lastData = Date()
    private var drops = 0
    private var refusals = 0
    /// An answer that isn't the song: its text, for the log.
    private var answer: Data?
    private var retry: DispatchWorkItem?

    init(url: URL, target: URL) {
        self.url = url
        self.target = target
        part = target.appendingPathExtension(UUID().uuidString.prefix(8) + ".part")
    }

    deinit { try? FileManager.default.removeItem(at: part) }

    // MARK: For whoever needs the song

    func start() {
        guard !running, !done, failure == nil else { return }
        running = true
        connect()
    }

    /// Lets another song go first. What's here stays.
    func pause() {
        running = false
        drops = 0
        disconnect()
    }

    /// The network changed: a connection that's quiet or waiting to be made again is made now.
    func hurry() {
        guard running, task == nil || Date().timeIntervalSince(lastData) > 2 else { return }
        disconnect()
        connect()
    }

    /// The player needs the byte at [offset]: loads from there first, if the server can.
    func want(_ offset: Int) {
        guard !done, !have.contains(offset) else { return }
        wanted = offset
        guard running, task != nil, partial == true, offset < cursor || offset - cursor > 512 << 10 else { return }
        disconnect()
        connect()
    }

    /// The bytes that are here from [offset] on, at most [max].
    func read(_ offset: Int, max: Int) -> Data? {
        guard let range = have.rangeView(of: offset..<(offset + max)).first, range.lowerBound == offset, let file else { return nil }
        do {
            try file.seek(toOffset: UInt64(offset))
            return try file.read(upToCount: range.count)
        } catch { return nil }
    }

    /// The first byte that isn't here, from [offset] on.
    func missing(from offset: Int) -> Int {
        guard have.contains(offset), let range = have.rangeView.first(where: { $0.contains(offset) }) else { return offset }
        return range.upperBound
    }

    // MARK: The connection

    fileprivate func owns(_ t: URLSessionTask) -> Bool { t === task }

    private func disconnect() {
        retry?.cancel()
        retry = nil
        let t = task
        task = nil // first, so its goodbye isn't taken for a drop
        t?.cancel()
    }

    private func connect() {
        retry?.cancel()
        retry = nil
        guard running, task == nil, !done, failure == nil else { return }
        if file == nil {
            _ = FileManager.default.createFile(atPath: part.path, contents: nil)
            file = try? FileHandle(forUpdating: part)
            guard file != nil else { fail("couldn't make a file for it"); return }
        }
        // From where the player waits, else the first hole.
        var from = missing(from: wanted)
        if let total, from >= total { from = missing(from: 0) }
        cursor = from
        answer = nil
        var r = URLRequest(url: url)
        r.setValue("identity", forHTTPHeaderField: "Accept-Encoding") // sizes and places count in the song's own bytes
        askedPart = from > 0
        if askedPart {
            let end = have.integerGreaterThan(from).map { String($0 - 1) } ?? ""
            r.setValue("bytes=\(from)-\(end)", forHTTPHeaderField: "Range")
        }
        lastData = Date()
        task = Connections.shared.open(r, for: self)
    }

    fileprivate func answered(_ http: HTTPURLResponse) {
        let type = (http.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
        let range = http.value(forHTTPHeaderField: "Content-Range") ?? "" // "bytes 5-9/10", "bytes */10"
        let size = range.split(separator: "/").last.flatMap { Int($0) }
        switch http.statusCode {
        case 200 where !type.hasPrefix("text/") && !type.contains("json") && !type.contains("xml"):
            partial = !askedPart && http.value(forHTTPHeaderField: "Accept-Ranges") != "none"
            cursor = 0 // all of it, whatever was asked
            sized(http.value(forHTTPHeaderField: "Content-Length").flatMap { Int($0) })
        case 206:
            let start = range.split(whereSeparator: { " -/".contains($0) }).dropFirst().first.flatMap { Int($0) }
            partial = true
            cursor = start ?? cursor
            sized(size)
        case 416 where size != nil && have.contains(integersIn: 0..<max(1, size!)):
            sized(size) // it was all here already
        default:
            answer = Data()
        }
    }

    /// The server says how big the song is. Another size than before is another file: start over.
    private func sized(_ size: Int?) {
        guard let size, size > 0, size != total else { return }
        if total != nil {
            log("changed on the server while it loaded")
            have = IndexSet()
        }
        total = size
        changed()
    }

    fileprivate func received(_ data: Data) {
        guard let file else { return }
        lastData = Date()
        if answer != nil {
            if answer!.count < 2000 { answer!.append(data) }
            return
        }
        do {
            try file.seek(toOffset: UInt64(cursor))
            try file.write(contentsOf: data)
        } catch {
            disconnect()
            fail("couldn't store it: \(error.localizedDescription)")
            return
        }
        have.insert(integersIn: cursor..<(cursor + data.count))
        cursor += data.count
        drops = 0
        refusals = 0
        changed()
    }

    fileprivate func ended(status: Int, _ error: Error?) {
        task = nil
        if let answer {
            refusals += 1
            let text = String(decoding: answer.prefix(300), as: UTF8.self)
            // "Not there" is final; a busy or broken server gets a few more chances.
            if refusals >= Self.maxRefusals || (200..<500).contains(status) && ![408, 416, 429].contains(status) {
                fail("the server answered \(status) \(text)")
            } else {
                if status == 416 { have = IndexSet(); total = nil; wanted = 0 }
                again("the server answered \(status)", after: 2)
            }
            return
        }
        // The end without a size known before: this is all of it.
        if error == nil, total == nil, cursor > 0 { total = cursor }
        if let total, have.contains(integersIn: 0..<total) { finish(); return }
        // The end of a part, with a hole left elsewhere.
        if error == nil, partial == true, have.contains(cursor - 1), cursor == total || have.contains(cursor) { connect(); return }
        again(error?.localizedDescription ?? "it ended early", after: Self.pauses[min(drops, Self.pauses.count - 1)])
        drops += 1
    }

    private func again(_ reason: String, after pause: Double) {
        if drops < 3 || drops % 20 == 0 {
            log("lost the connection at \(have.count >> 10) of \(total.map { "\($0 >> 10)" } ?? "?") KB (\(reason)), trying again")
        }
        let work = DispatchWorkItem { [weak self] in self?.connect() }
        retry = work
        Self.queue.asyncAfter(deadline: .now() + pause, execute: work)
    }

    private func finish() {
        try? FileManager.default.removeItem(at: target)
        do { try FileManager.default.moveItem(at: part, to: target) } catch { fail("couldn't store it: \(error.localizedDescription)"); return }
        done = true // [file] stays open: the player reads on from it
        running = false
        changed()
    }

    private func fail(_ why: String) {
        failure = why
        running = false
        changed()
    }

    private func changed() { onChange.forEach { $0() } }
}

/// The connections of all downloads: one session, so the next song goes over the connection the last one
/// left open. Passes everything on to the download it's for, unless that one has moved on.
private final class Connections: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    static let shared = Connections()
    private var owners: [Int: SongDownload] = [:]
    private lazy var session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = SongDownload.quiet
        c.timeoutIntervalForResource = 24 * 3600
        c.urlCache = nil
        let q = OperationQueue()
        q.underlyingQueue = SongDownload.queue
        q.maxConcurrentOperationCount = 1
        return URLSession(configuration: c, delegate: self, delegateQueue: q)
    }()

    func open(_ request: URLRequest, for download: SongDownload) -> URLSessionDataTask {
        let task = session.dataTask(with: request)
        owners[task.taskIdentifier] = download
        task.resume()
        return task
    }

    private func owner(_ task: URLSessionTask) -> SongDownload? {
        owners[task.taskIdentifier].flatMap { $0.owns(task) ? $0 : nil }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard let o = owner(dataTask), let http = response as? HTTPURLResponse else { completionHandler(.cancel); return }
        o.answered(http)
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        owner(dataTask)?.received(data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let o = owner(task)
        owners[task.taskIdentifier] = nil
        o?.ended(status: (task.response as? HTTPURLResponse)?.statusCode ?? 0, error)
    }
}
