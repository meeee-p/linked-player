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

    func testChanges() {
        var q = queue("abcde", from: 1)
        q.insertNext(songs("x"))
        q.append(songs("y"))
        XCTAssertEqual(ids(q.songs), "abxcdey")
        q.remove(IndexSet([2, 6]))
        XCTAssertEqual(ids(q.upNext), "cde")
        q.move(from: IndexSet(integer: 2), to: 5)
        XCTAssertEqual(ids(q.upNext), "dec")
        q.gather([4, 2]) // c, then d, where c was
        XCTAssertEqual(ids(q.songs), "abecd")
    }

    /// Picked in Up Next while "b" was still up next; it plays now.
    func testASongThatJustStartedStays() {
        var q = queue("abcd", from: 1)
        q.remove(IndexSet([1, 3]))
        XCTAssertEqual(ids(q.songs), "abc")
        q.remove(IndexSet(integer: 3)) // past the end
        q.move(from: IndexSet(integer: 1), to: 3)
        XCTAssertEqual(ids(q.songs), "abc")
        q = queue("abcd", from: 1)
        q.move(from: IndexSet(integer: 3), to: 1) // to where "b" was: right after it
        XCTAssertEqual(ids(q.songs), "abdc")
        q.gather([1, 3])
        XCTAssertEqual(ids(q.songs), "abdc")
        q.gather([3, 1, 2])
        XCTAssertEqual(ids(q.songs), "abcd")
    }

    func testShuffleAndBack() {
        var q = queue("abcdef", from: 1)
        q.setShuffle(.shuffle, group: ["a", "b", "e"]) { $0.reversed() }
        XCTAssertEqual(ids(q.songs), "befdc") // the rest of the linked group stays right after the playing song
        q.append(songs("c"))
        q.remove(IndexSet(integer: 4)) // one of the two c's
        q.setShuffle(.off, group: []) { $0 }
        XCTAssertEqual(ids(q.songs), "bdefc")
    }

    func testPickingUpWhereItWas() throws {
        let saved = queue("abcd", from: 2).saved(at: 61)
        let all = songs("abcd").keyed(by: \.id)
        let same = try XCTUnwrap(PlayQueue.restore(saved) { $0 == "a" ? nil : all[$0] })
        XCTAssertEqual(ids(same.queue.songs), "bcd")
        XCTAssertEqual(same.queue.current?.id, "c")
        XCTAssertEqual(same.position, 61)
        let gone = try XCTUnwrap(PlayQueue.restore(saved) { $0 == "c" ? nil : all[$0] })
        XCTAssertEqual(gone.position, 0)
        XCTAssertNil(PlayQueue.restore(saved) { _ in nil })
    }
}
