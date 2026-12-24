import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// Loads songs from server.py with everything that can go wrong on the way, all at once, and checks that
// every one arrives whole. Usage: download-test PORT

let base = "http://127.0.0.1:\(CommandLine.arguments.dropFirst().first ?? "8099")"
let folder = FileManager.default.temporaryDirectory.appendingPathComponent("songs-\(UUID().uuidString)")
try! FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
SongDownload.quiet = 2
let started = Date()
var waiting = 0, bad = 0

/// [query]: the faults. [error]: part of the failure that's expected (nil: it must arrive whole).
func song(_ name: String, _ query: String, error: String? = nil, _ with: (SongDownload) -> Void = { _ in }) {
    let id = name.replacingOccurrences(of: " ", with: "-")
    let d = SongDownload(url: URL(string: "\(base)/song?id=\(id)&\(query)")!, target: folder.appendingPathComponent(id + ".mp3"))
    waiting += 1
    var log: [String] = []
    var over = false
    d.log = { log.append($0) }
    d.onChange.append {
        guard !over, d.done || d.failure != nil else { return }
        over = true
        waiting -= 1
        var wrong: String? = nil
        if let e = d.failure { if error == nil || !e.contains(error!) { wrong = "failed: \(e)" } }
        else if error != nil { wrong = "should have failed" }
        else {
            // The server's own copy, now that it's ready.
            let whole = try! Data(contentsOf: URL(string: "\(base)/whole?id=\(id)")!)
            let mine = try! Data(contentsOf: d.target)
            if whole != mine { wrong = "has \(mine.count) bytes, not the server's \(whole.count) (or others)" }
            else if d.read(1000, max: 5000) != whole[1000..<6000] { wrong = "reads something else than it saved" }
        }
        if wrong != nil { bad += 1 }
        print(String(format: "%@ %4.1f s  %@  %@", wrong == nil ? "ok  " : "BAD ", Date().timeIntervalSince(started), name, wrong ?? ""))
        if wrong != nil { log.forEach { print("       \($0)") } }
        if waiting == 0 { exit(bad == 0 ? 0 : 1) }
    }
    with(d)
    d.start()
}

SongDownload.queue.async {
    let slow = "rate=400000"
    song("ready", "")
    song("being converted", "conv=2")
    song("cut once", "\(slow)&drop=300000")
    song("cut and the server gone", "\(slow)&drop=300000&down=3")
    song("converted and cut", "conv=2&drop=300000")
    song("converted, cut, ready after", "conv=2&drop=300000&down=2")
    song("goes quiet", "\(slow)&hang=300000")
    song("converted and goes quiet", "conv=2&hang=300000")
    song("server gone at first", "drop=-1&down=4")
    song("not there", "fail=404", error: "404")
    song("server broken", "fail=500", error: "500")
    song("an error as text", "json=1", error: "not found")
    song("end first", slow) { d in
        // As for an .m4a with its index at the end: the player asks for the end, then the start again.
        var asked = 0
        d.onChange.append {
            guard let total = d.total else { return }
            if asked == 0 { asked = 1; d.want(total - 50_000) }
            if asked == 1, d.have.contains(total - 1) {
                asked = 2
                if d.have.count > total / 2 { print("BAD   end first: it wasn't"); bad += 1 }
                d.want(100_000)
            }
        }
    }
    song("no parts and a jump ahead", "\(slow)&noparts=1") { d in
        d.onChange.append { if let total = d.total { d.want(total - 50_000) } } // as the player's loader, at every piece
    }
    song("paused and resumed", slow) { d in
        SongDownload.queue.asyncAfter(deadline: .now() + 0.5) { d.pause() }
        SongDownload.queue.asyncAfter(deadline: .now() + 2) { d.start() }
    }
}
DispatchQueue.main.asyncAfter(deadline: .now() + 45) { print("BAD   \(waiting) songs never finished"); exit(1) }
dispatchMain()
