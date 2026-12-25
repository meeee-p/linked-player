import Foundation
import LinkedCore

/// Linked groups: library-wide (everywhere), or a playlist's own, which win there.
extension UserLists {
    /// Links that apply when shuffling: a playlist's own first, then library-wide ones.
    func shuffleGroups(playlistId: String?) -> [LinkGroup] {
        (playlistId.flatMap(playlist)?.groups ?? []) + state.groups
    }

    /// A playlist's own links, or (nil) the library-wide ones.
    func groups(for playlistId: String?) -> [LinkGroup] {
        playlistId.map { playlist($0)?.groups ?? [] } ?? state.groups
    }

    /// The group a song is in.
    func group(of songId: String, playlistId: String? = nil) -> LinkGroup? {
        playlistId.flatMap { playlistGroupOf[$0]?[songId] } ?? groupOf[songId]
    }

    private func setGroups(_ groups: [LinkGroup], for playlistId: String?) {
        if let playlistId { changePlaylist(playlistId) { $0.groups = groups } } else { change { $0.groups = groups } }
    }

    private func changeGroup(_ id: String, _ playlistId: String?, _ f: (inout LinkGroup) -> Void) {
        setGroups(groups(for: playlistId).map { $0.id == id ? with($0, f) : $0 }, for: playlistId)
    }

    /// Links songs in the given order; a song is in one group at most (per playlist).
    func link(_ ids: [String], playlistId: String? = nil) {
        let ids = ids.unique()
        guard ids.count >= 2 else { return }
        let others = groups(for: playlistId).map { g in with(g) { $0.songIds.removeAll(where: ids.contains) } }.filter { $0.songIds.count >= 2 }
        setGroups(others + [LinkGroup(id: UUID().uuidString.lowercased(), songIds: ids)], for: playlistId)
        Haptics.success()
        DebugLog.info("library", "Linked \(ids.count) songs" + (playlistId.map { " in playlist \"\(playlist($0)?.name ?? "?")\"" } ?? " (everywhere)"))
        Snack.show("Linked \(ids.count) songs" + (playlistId == nil ? "" : " in this playlist"))
    }

    func unlink(groupId: String, playlistId: String? = nil) {
        DebugLog.info("library", "Unlinked a group" + (playlistId == nil ? "" : " (in a playlist)"))
        setGroups(groups(for: playlistId).filter { $0.id != groupId }, for: playlistId)
        Snack.show("Songs unlinked")
    }

    func setGroupColor(groupId: String, color: Int?, playlistId: String? = nil) {
        changeGroup(groupId, playlistId) { $0.color = color }
    }

    /// Names a linked group by hand; nil or blank goes back to the automatic name (from its songs).
    func renameGroup(groupId: String, name: String?, playlistId: String? = nil) {
        let typed = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let name = typed.isEmpty ? nil : typed
        DebugLog.info("library", "Renamed a linked group to \(name.map { "\"\($0)\"" } ?? "its automatic name")")
        changeGroup(groupId, playlistId) { $0.name = name }
    }

    func moveInGroup(groupId: String, from: IndexSet, to: Int, playlistId: String? = nil) {
        changeGroup(groupId, playlistId) { $0.songIds.move(fromOffsets: from, toOffset: to) }
    }

    /// Whether the song at [i] is the first of the linked songs next to each other there (it has the handle that moves them all).
    func startsRun(_ songs: [Song], _ i: Int, playlistId: String? = nil) -> Bool {
        guard i > 0, let g = group(of: songs[i].id, playlistId: playlistId) else { return true }
        return group(of: songs[i - 1].id, playlistId: playlistId)?.id != g.id
    }

    // MARK: Playing linked songs together (the rules are :core's)

    /// A song with the rest of its linked group, in order.
    func withGroup(_ song: Song, playlistId: String? = nil) -> [Song] {
        group(of: song.id, playlistId: playlistId).map { library.songs($0.songIds) } ?? [song]
    }

    /// Several songs to queue, each with its whole linked group, where it was; a song brought in by
    /// an earlier one isn't added twice.
    func withGroups(_ ids: [String], playlistId: String? = nil) -> [Song] {
        library.songs(LinkedStart.shared.withGroups(ids: ids) { [self] id in group(of: id as! String, playlistId: playlistId)?.songIds } as! [String])
    }

    /// The list to play and where to start, for a tap on the song at [start]: its linked group plays from
    /// the top, so the group's earlier songs come first.
    func fromTheTop(_ songs: [Song], start: Int, playlistId: String?) -> ([Song], Int) {
        let made = LinkedStart.shared.arrange(ids: songs.map(\.id), start: Int32(start)) { [self] id in group(of: id as! String, playlistId: playlistId)?.songIds }
        let byId = songs.keyed(by: \.id)
        return ((made.first as! [String]).compactMap { byId[$0] }, made.second!.intValue)
    }

    /// Shuffles keeping linked songs together; [smart] also spreads artists out and favors songs you
    /// haven't heard in a while.
    func shuffled(_ list: [Song], smart: Bool, playlistId: String? = nil) -> [Song] {
        let order = LinkedShuffleCoreKt.linkedShuffleIds(
            ids: list.map(\.id), artists: list.map(\.libraryArtist),
            groups: shuffleGroups(playlistId: playlistId).map(\.songIds), smart: smart,
            lastPlayedSec: list.map { KotlinLong(value: lastPlayed[library.canonical($0.id)] ?? 0) }
        )
        let byId = list.keyed(by: \.id)
        return order.compactMap { byId[$0] }
    }
}
