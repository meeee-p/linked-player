import XCTest

/// Counts how many seconds are really heard of each song, from looks at the player's own clock. Moving on
/// further than the time that passed is a jump, not music. The looks may come late (a busy Mac can be held
/// up for seconds): what played meanwhile still counts, also when the next song started in between.
struct Heard {
    let lengths: [Double]
    private(set) var seconds: [Double]
    private var last = (index: 0, place: 0.0, time: 0.0)
    /// How much more than the time that passed still counts as music.
    private static let leeway = 0.5

    init(_ lengths: [Double]) {
        self.lengths = lengths
        seconds = lengths.map { _ in 0 }
    }

    /// At [time], the player is at [place] of song [index].
    mutating func look(_ index: Int, _ place: Double, time: Double) {
        guard lengths.indices.contains(index) else { return }
        let passed = time - last.time + Self.leeway
        if index == last.index {
            let moved = place - last.place
            if moved > 0, moved < passed { seconds[index] += moved }
        } else {
            let rest = index == last.index + 1 ? max(0, lengths[last.index] - last.place) : 0
            if rest + place < passed { seconds[last.index] += rest }
            if place < passed { seconds[index] += place }
        }
        last = (index, place, time)
    }

    /// The queue ended at [time].
    mutating func ended(time: Double) {
        let rest = max(0, lengths[last.index] - last.place)
        if rest < time - last.time + Self.leeway { seconds[last.index] += rest }
    }
}

final class HeardTests: XCTestCase {
    /// Two songs of 12 s that play for [ends] seconds each, looked at ten times a second but not during [late].
    private func heard(ends: [Double] = [12, 12], late: ClosedRange<Double>? = nil, jump: Double = 0, silence: Double = 0) -> [Double] {
        var heard = Heard([12, 12])
        for step in 0... {
            let time = Double(step) / 10
            if let late, late.contains(time) { continue }
            let second = ends[0] + silence // when the second song starts
            if time >= second + ends[1] - jump { heard.ended(time: time); break }
            if time < second {
                heard.look(0, min(time, ends[0]), time: time)
            } else {
                let place = time - second
                heard.look(1, place > 5 ? place + jump : place, time: time)
            }
        }
        return heard.seconds
    }

    func testWholeSongs() {
        for s in heard() { XCTAssertEqual(s, 12, accuracy: 0.2) }
    }

    func testLateLooksLoseNothing() {
        for late in [4.0...7, 10...11.9, 11...14, 12...15, 21...30] {
            for s in heard(late: late) { XCTAssertEqual(s, 12, accuracy: 0.2, "Late at \(late)") }
        }
    }

    func testMissingMusicShows() {
        XCTAssertEqual(heard(ends: [9, 12])[0], 9, accuracy: 0.2) // cut short
        XCTAssertEqual(heard(ends: [9, 12], silence: 3)[0], 9, accuracy: 0.2) // … and silence until it would have ended
        XCTAssertEqual(heard(ends: [12, 8])[1], 8, accuracy: 0.2)
        XCTAssertEqual(heard(jump: 3)[1], 9, accuracy: 0.2)
    }
}
