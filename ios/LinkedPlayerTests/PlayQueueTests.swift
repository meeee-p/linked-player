@testable import LinkedPlayer
import XCTest

/// The queue by itself: no player, no songs to hear.
@MainActor
final class PlayQueueTests: XCTestCase {
    private func songs(_ ids: String) -> [Song] { ids.map { Song(id: String($0), title: String($0), artist: "", album: "", albumId: "") } }
    private func ids(_ songs: [Song]) -> String { songs.map(\.id).joined() }
    private func queue(_ list: String, from i: Int = 0, _ mode: RepeatMode = .off) -> PlayQueue {
        PlayQueue(songs(list), from: i, playlistId: nil, repeatMode: mode)
    }

    func testWhatFollows() {
        XCTAssertEqual(queue("abc", from: 1).nextIndex, 2)
        XCTAssertNil(queue("abc", from: 2).nextIndex)
        XCTAssertEqual(queue("abc", from: 2, .all).nextIndex, 0)
        XCTAssertEqual(queue("abc", from: 1, .one).nextIndex, 1)
        XCTAssertEqual(queue("abc", from: 1, .one).following, 2) // skipping goes on
        XCTAssertNil(PlayQueue().nextIndex)
    }

    /// The queue as text: a capital is a song added by hand.
    private func shown(_ q: PlayQueue) -> String {
        let first = q.index + 1 + q.parts.lead
        return q.songs.enumerated().map { i, s in (first ..< first + q.parts.queued).contains(i) ? s.id.uppercased() : s.id }.joined()
    }

    func testChanges() {
        var q = queue("abcde", from: 1)
        q.add(songs("x"), next: true, group: [])
        q.add(songs("y"), next: false, group: [])
        q.add(songs("w"), next: true, group: [])
        XCTAssertEqual(shown(q), "abWXYcde")
        q.remove(IndexSet([2, 6]))
        XCTAssertEqual(shown(q), "abXYce")
        q.move(5, to: 4, byHand: false)
        XCTAssertEqual(shown(q), "abXYec")
        q.move(5, to: 2, byHand: true) // into the Queue
        XCTAssertEqual(shown(q), "abCXYe")
        q.move(2, to: 4, byHand: false) // and out of it
        XCTAssertEqual(shown(q), "abXYce")
        q.gather([5, 2]) // e, then x, where e was
        XCTAssertEqual(shown(q), "abYcex")
        q.clearQueue()
        XCTAssertEqual(shown(q), "abcex")
    }

    func testLinkedSongsFinishBeforeTheQueue() {
        var q = queue("abcd")
        q.add(songs("x"), next: false, group: ["a", "b"])
        XCTAssertEqual(shown(q), "abXcd")
        q.go(to: 3, group: ["c", "d"])
        XCTAssertEqual(shown(q), "abcdX")
        XCTAssertEqual(q.current?.id, "c")
        q.go(to: 0, group: ["a", "b"])
        XCTAssertEqual(shown(q), "abXcd")
        XCTAssertEqual(q.current?.id, "a")
    }

    func testTheQueuePlaysOnceAndStays() {
        var q = queue("ab", from: 1, .all)
        q.add(songs("x"), next: true, group: [])
        q.goOn(to: 2)
        XCTAssertEqual(q.following, 0)
        q.goOn(to: 0)
        XCTAssertEqual(ids(q.songs), "ab")
        XCTAssertEqual(q.index, 0)
        q.add(songs("xy"), next: true, group: [])
        var other = queue("cde", from: 1)
        other.keepQueue(of: q, group: [])
        XCTAssertEqual(shown(other), "cdXYe")
    }

    /// Picked in Up Next while "b" was still up next; it plays now.
    func testASongThatJustStartedStays() {
        var q = queue("abcd", from: 1)
        q.remove(IndexSet([1, 3]))
        XCTAssertEqual(ids(q.songs), "abc")
        q.remove(IndexSet(integer: 3)) // past the end
        q.move(1, to: 2, byHand: false)
        XCTAssertEqual(ids(q.songs), "abc")
        q = queue("abcd", from: 1)
        q.move(3, to: 1, byHand: false) // to where "b" was: right after it
        XCTAssertEqual(ids(q.songs), "abdc")
        q.gather([1, 3])
        XCTAssertEqual(ids(q.songs), "abdc")
        q.gather([3, 1, 2])
        XCTAssertEqual(ids(q.songs), "abcd")
    }

    func testShuffleAndBack() {
        var q = queue("abcdef", from: 1)
        q.add(songs("x"), next: true, group: ["a", "b", "e"])
        q.setShuffle(.shuffle, group: ["a", "b", "e"]) { $0.reversed() }
        XCTAssertEqual(shown(q), "beXfdc") // the rest of the linked group first, then the Queue as it was
        q.setShuffle(.off, group: []) { $0 }
        XCTAssertEqual(shown(q), "bXcdef")
        q.setShuffle(.shuffle, group: []) { $0.reversed() }
        q.goOn(to: 1) // x, from the Queue
        q.setShuffle(.off, group: []) { $0 }
        XCTAssertEqual(ids(q.songs), "xcdef") // goes on after b
    }

    /// It goes on from the song dragged out of the Queue, instead of ending there.
    func testShuffleOffAtASongDraggedOutOfTheQueue() {
        var q = queue("abcd")
        q.setShuffle(.shuffle, group: []) { $0.reversed() } // adcb
        q.add(songs("x"), next: true, group: [])
        q.move(1, to: 3, byHand: false) // adcxb
        q.go(to: 3, group: [])
        q.setShuffle(.off, group: []) { $0 }
        XCTAssertEqual(ids(q.songs), "xd")
    }

    func testPickingUpWhereItWas() throws {
        var before = queue("abcd", from: 2)
        before.add(songs("x"), next: true, group: [])
        let saved = before.saved(at: 61)
        let all = songs("abcdx").keyed(by: \.id)
        let same = try XCTUnwrap(PlayQueue.restore(saved) { $0 == "a" ? nil : all[$0] })
        XCTAssertEqual(shown(same.queue), "bcXd")
        XCTAssertEqual(same.queue.current?.id, "c")
        XCTAssertEqual(same.position, 61)
        let gone = try XCTUnwrap(PlayQueue.restore(saved) { $0 == "c" ? nil : all[$0] })
        XCTAssertEqual(gone.position, 0)
        XCTAssertNil(PlayQueue.restore(saved) { _ in nil })
    }
}
