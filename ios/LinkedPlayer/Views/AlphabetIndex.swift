import SwiftUI

/// The letter a name files under in the A–Z bar ("The Beatles" under B, numbers under #).
func indexLetter(_ name: String) -> String {
    guard let c = nameKey(name).folding(options: [.diacriticInsensitive], locale: nil).uppercased().first else { return "#" }
    return c.isLetter && c.isASCII ? String(c) : "#"
}

/// Apple-style A–Z bar down the right edge: tap or slide to jump; a light tick at each new letter.
struct AlphabetBar: View {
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
