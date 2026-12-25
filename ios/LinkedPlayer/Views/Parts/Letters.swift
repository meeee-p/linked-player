import SwiftUI

/// The letter a name files under in the A–Z bar ("The Beatles" under B, numbers under #).
func indexLetter(_ name: String) -> String {
    guard let c = nameKey(name).folding(options: [.diacriticInsensitive], locale: nil).uppercased().first else { return "#" }
    return c.isLetter && c.isASCII ? String(c) : "#"
}

/// Part of a sorted list: the items under one letter, each with its place in the whole list.
struct LetterRun<Item>: Identifiable {
    let letter: String
    var items: [(offset: Int, element: Item)]
    /// Where the A–Z bar scrolls to.
    var id: String { "letter-" + letter }
}

func letterRuns<Item>(_ items: [Item], _ letter: (Item) -> String) -> [LetterRun<Item>] {
    var out: [LetterRun<Item>] = []
    var slot: [String: Int] = [:]
    for (i, item) in items.enumerated() {
        let l = letter(item)
        if let at = slot[l] { out[at].items.append((i, item)) } else {
            slot[l] = out.count
            out.append(LetterRun(letter: l, items: [(i, item)]))
        }
    }
    return out
}

/// "A", "B"… above each run of a list, like Apple Music's.
struct LetterHeader: View {
    let letter: String
    var body: some View { Text(letter).font(.headline).foregroundStyle(.secondary) }
}

extension View {
    /// The A–Z bar down the right edge of a list whose sections have their run's id.
    func alphabetBar<Item>(_ runs: [LetterRun<Item>], shown: Bool, _ list: ScrollViewProxy) -> some View {
        overlay(alignment: .trailing) {
            if shown {
                AlphabetBar(letters: runs.map(\.letter)) { list.scrollTo("letter-" + $0, anchor: .top) }
                    .padding(.trailing, 2)
            }
        }
    }
}

/// Apple-style A–Z bar down the right edge: tap or slide to jump; a light tick at each new letter.
private struct AlphabetBar: View {
    let letters: [String]
    let jump: (String) -> Void
    @State private var last: String? = nil

    var body: some View {
        GeometryReader { geo in
            let rowHeight = geo.size.height / CGFloat(max(letters.count, 1))
            VStack(spacing: 0) {
                ForEach(letters, id: \.self) { l in
                    Text(l).font(.system(size: 11, weight: .semibold)).foregroundStyle(.tint)
                        .frame(maxWidth: .infinity, maxHeight: rowHeight)
                }
            }
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { v in
                    let i = min(max(0, Int(v.location.y / rowHeight)), letters.count - 1)
                    guard letters.indices.contains(i) else { return }
                    let l = letters[i]
                    if l != last {
                        last = l
                        UISelectionFeedbackGenerator().selectionChanged()
                        jump(l)
                    }
                }
                .onEnded { _ in last = nil })
        }
        .frame(width: 18)
        .frame(maxHeight: CGFloat(letters.count) * 16)
    }
}
