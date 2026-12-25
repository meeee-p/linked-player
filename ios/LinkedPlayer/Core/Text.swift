import Foundation

/// Sort key that ignores case and a leading "The ", like the Android app.
func nameKey(_ s: String) -> String {
    let t = s.trimmingCharacters(in: .whitespaces).lowercased()
    if t.hasPrefix("the "), t.count > 4 { return String(t.dropFirst(4)) }
    return t
}

/// A name for matching across devices: "The" dropped, case, accents, spaces and punctuation ignored
/// (the Android app's Dedup.matchKey).
func matchKey(_ s: String) -> String {
    let folded = nameKey(s).folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil)
    return String(folded.unicodeScalars.filter { CharacterSet.alphanumerics.contains($0) }.map(Character.init))
}

/// What's typed in a search box: every word has to be somewhere in the text, in any case (as on Android).
struct SearchText {
    private let words: [String]
    init(_ typed: String) { words = typed.lowercased().split(whereSeparator: \.isWhitespace).map(String.init) }

    var isEmpty: Bool { words.isEmpty }

    func finds(_ text: String...) -> Bool {
        let all = text.joined(separator: " ").lowercased()
        return words.allSatisfy { all.contains($0) }
    }
}

func songCount(_ n: Int) -> String { n == 1 ? "1 song" : "\(n) songs" }
func playCount(_ n: Int) -> String { n == 1 ? "1 play" : "\(n) plays" }

/// "3:07" or "1:02:03".
func formatTime(_ seconds: Double) -> String {
    guard seconds.isFinite, seconds >= 0 else { return "0:00" }
    let s = Int(seconds)
    if s >= 3600 { return String(format: "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60) }
    return String(format: "%d:%02d", s / 60, s % 60)
}

/// "12 songs, 48 minutes".
func lengthText(_ songs: [Song]) -> String {
    let minutes = Int(songs.reduce(0) { $0 + $1.duration } / 60)
    let time = minutes >= 60 ? "\(minutes / 60) hr \(minutes % 60) min" : "\(minutes) minutes"
    return "\(songCount(songs.count)), \(time)"
}

/// "just now", "5 min ago", "2 hr ago", "yesterday", "3 days ago".
func agoText(_ date: Date) -> String {
    let min = Int(Date().timeIntervalSince(date) / 60)
    switch min {
    case ..<1: return "just now"
    case ..<60: return "\(min) min ago"
    case ..<(24 * 60): return "\(min / 60) hr ago"
    case ..<(48 * 60): return "yesterday"
    default: return "\(min / (24 * 60)) days ago"
    }
}

/// "2026-12-25", by this iPhone's clock.
func dayText(_ date: Date) -> String { dayFormat.string(from: date) }
private let dayFormat: DateFormatter = {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.dateFormat = "yyyy-MM-dd"
    return f
}()
