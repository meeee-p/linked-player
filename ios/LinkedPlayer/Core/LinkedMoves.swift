import Foundation

/// Linked groups start from the top: tapping the 2nd song of a group plays the group's earlier
/// songs (those in the same list) first. Same as Android's `LinkedStart`.
enum LinkedStart {
    static func arrange(_ songs: [Song], start: Int, group: (String) -> [String]?) -> ([Song], Int) {
        guard songs.indices.contains(start), let g = group(songs[start].id), let pos = g.firstIndex(of: songs[start].id), pos > 0 else { return (songs, start) }
        let ids = songs.map(\.id)
        let before = g[..<pos].filter { ids.contains($0) }
        guard !before.isEmpty else { return (songs, start) }
        if start >= before.count, Array(ids[(start - before.count)..<start]) == Array(before) { return (songs, start - before.count) }
        var out = songs
        var at = start
        var moved: [Song] = []
        for b in before {
            if let i = out.firstIndex(where: { $0.id == b }) {
                moved.append(out.remove(at: i))
                if i < at { at -= 1 }
            }
        }
        out.insert(contentsOf: moved, at: at)
        return (out, at)
    }
}

/// Moving songs in a playlist keeps linked songs together: songs next to each other in the same
/// group are one block, only its first song can be dragged, and blocks are passed whole.
enum LinkedMove {
    /// The block (index range) holding `index`.
    static func block(_ ids: [String], _ index: Int, groupOf: (String) -> String?) -> ClosedRange<Int> {
        guard let g = groupOf(ids[index]) else { return index...index }
        var s = index, e = index
        while s > 0, groupOf(ids[s - 1]) == g { s -= 1 }
        while e < ids.count - 1, groupOf(ids[e + 1]) == g { e += 1 }
        return s...e
    }

    /// Whether the song at `index` carries its block's drag handle.
    static func isBlockStart(_ ids: [String], _ index: Int, groupOf: (String) -> String?) -> Bool {
        block(ids, index, groupOf: groupOf).lowerBound == index
    }

    /// SwiftUI's onMove (`from` offsets, `to` offset) applied to the whole block, landing between blocks.
    static func move(_ ids: [String], from: IndexSet, to: Int, groupOf: (String) -> String?) -> [String] {
        guard let first = from.first, ids.indices.contains(first) else { return ids }
        let own = block(ids, first, groupOf: groupOf)
        var target = to
        if target > own.lowerBound && target <= own.upperBound + 1 { return ids }
        // Don't land inside another block: go to its far edge.
        if target < ids.count, target > 0 {
            let b = block(ids, target, groupOf: groupOf)
            if b.lowerBound < target { target = target > own.upperBound ? b.upperBound + 1 : b.lowerBound }
        }
        let moving = Array(ids[own])
        var rest = ids
        rest.removeSubrange(own)
        let insertAt = target > own.upperBound ? target - moving.count : target
        rest.insert(contentsOf: moving, at: max(0, min(insertAt, rest.count)))
        return rest
    }
}
