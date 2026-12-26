//! Every change to what syncs between devices: favorites, links, playlists, plays and History.

use super::*;
use crate::core::linked;
use crate::core::shuffle::{linked_shuffle_ids, name_key};
use crate::core::sync::{distinct, SyncRemoval, FAVORITES_LIST, REMOVAL_DAYS};
use crate::debug_log;
use crate::runtime::{bg, later, snack};
use crate::youtube;

/// What a change touched: library edits sync in half a minute, plays and History in 15.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Change {
    Library,
    Listening,
}

/// Which linked group: its id, and the playlist it's in (None: everywhere).
#[derive(Clone, Debug, PartialEq)]
pub struct GroupAt {
    pub id: String,
    pub playlist: Option<String>,
}

/// The playlist whose own links count. Favorite Songs has none: there the ones made everywhere do.
fn own_links(playlist_id: Option<&str>) -> Option<&str> {
    playlist_id.filter(|p| *p != FAVORITES)
}

impl App {
    /// Every change goes through here: saved at once, synced a while later.
    pub fn change(&mut self, kind: Change, f: impl FnOnce(&mut LibraryState)) {
        let plays_before = self.state.plays.len();
        f(&mut self.state);
        self.state_rev += 1;
        self.index_state();
        if self.state.plays.len() != plays_before {
            self.recount_plays();
        }
        self.schedule_save();
        crate::sync::sync_soon(if kind == Change::Listening { 15 * 60_000 } else { 30_000 });
        notify(changed::STATE);
    }

    /// What server sync merged (no new sync for that). Returns library.json's new content, for the
    /// caller to save before it writes down that this PC is synced.
    pub fn replace_from_sync(&mut self, s: LibraryState) -> Option<(Vec<u8>, u64)> {
        if s != self.state {
            self.state = s;
            self.state_rev += 1;
            self.index_state();
            self.recount_plays();
            notify(changed::STATE);
        }
        self.snapshot()
    }

    /// library.json's content now, with the ticket that keeps an older one from being written over it.
    fn snapshot(&self) -> Option<(Vec<u8>, u64)> {
        serde_json::to_vec(&self.state).ok().map(|b| (b, store::ticket()))
    }

    fn schedule_save(&mut self) {
        if std::mem::replace(&mut self.save_scheduled, true) {
            return;
        }
        later(1500, || {
            // The ticket is taken with the snapshot, so a newer save (closing the app) wins even
            // if this one reaches the disk later.
            let snapshot = with_mut(|a| {
                a.save_scheduled = false;
                a.snapshot()
            });
            if let Some((bytes, ticket)) = snapshot {
                bg("save-library", move || {
                    if let Err(e) = store::write_in_order(&store::file("library.json"), &bytes, ticket) {
                        debug_log::warn("library", &format!("Couldn't save the library: {e}"));
                    }
                });
            }
        });
    }

    /// Writes library.json now (closing the app).
    pub fn save_now(&self) {
        if let Some((bytes, _)) = self.snapshot() {
            let _ = store::write_atomic(&store::file("library.json"), &bytes);
        }
    }

    pub(super) fn index_state(&mut self) {
        // Each song's group, by its place in the list.
        fn index(groups: &[LinkGroup]) -> HashMap<String, usize> {
            groups.iter().enumerate().flat_map(|(i, g)| g.song_ids.iter().map(move |id| (id.clone(), i))).collect()
        }
        self.favorite_ids = self.state.favorites.iter().cloned().collect();
        self.library_group_of = index(&self.state.groups);
        self.playlist_group_of = self.state.playlists.iter().filter(|p| !p.groups.is_empty()).map(|p| (p.id.clone(), index(&p.groups))).collect();
    }

    // ---------------- Favorites ----------------

    pub fn is_favorite(&self, id: &str) -> bool {
        self.favorite_ids.contains(id)
    }
    pub fn is_favorite_album(&self, id: &str) -> bool {
        self.state.favorite_albums.contains(id)
    }
    pub fn is_favorite_artist(&self, name: &str) -> bool {
        self.state.favorite_artists.contains(&name_key(name))
    }

    pub fn set_favorite(&mut self, list: &[SongRef], on: bool) {
        let changed: Vec<SongRef> = list.iter().filter(|s| !s.is_youtube() && self.is_favorite(&s.id) != on).cloned().collect();
        if changed.is_empty() {
            return;
        }
        let ids: Vec<String> = changed.iter().map(|s| s.id.clone()).collect();
        if !on {
            self.note_removed(FAVORITES_LIST, &ids);
        }
        self.change(Change::Library, |s| {
            if on {
                s.favorites.splice(0..0, ids);
            } else {
                s.favorites.retain(|id| !ids.contains(id));
            }
        });
        for s in &changed {
            crate::lastfm::love_if_wanted(s, on);
        }
        let what = if changed.len() == 1 { String::new() } else { format!("{} ", count(changed.len(), "song")) };
        snack(if on { format!("Added {what}to Favorite Songs") } else { format!("Removed {what}from Favorite Songs") });
    }

    pub fn toggle_favorite(&mut self, s: &SongRef) {
        let on = !self.is_favorite(&s.id);
        self.set_favorite(std::slice::from_ref(s), on);
    }

    pub fn toggle_favorite_album(&mut self, id: &str) {
        self.change(Change::Library, |s| {
            if !s.favorite_albums.remove(id) {
                s.favorite_albums.insert(id.to_string());
            }
        });
    }

    pub fn toggle_favorite_artist(&mut self, name: &str) {
        let key = name_key(name);
        self.change(Change::Library, |s| {
            if !s.favorite_artists.remove(&key) {
                s.favorite_artists.insert(key);
            }
        });
    }

    pub fn favorite_songs(&self) -> Vec<SongRef> {
        self.songs_for(&self.state.favorites)
    }

    /// Favorite Songs or a playlist in a new order (dragging; linked blocks already kept whole):
    /// [shown] first, then the ids the page doesn't show (songs not in the library right now).
    pub fn set_list_order(&mut self, playlist_id: &str, shown: Vec<String>) {
        let all = if playlist_id == FAVORITES { Some(&self.state.favorites) } else { self.playlist(playlist_id).map(|p| &p.song_ids) };
        let Some(all) = all else { return };
        let on_page: HashSet<&str> = shown.iter().map(String::as_str).collect();
        let rest: Vec<String> = all.iter().filter(|id| !on_page.contains(id.as_str()) && !on_page.contains(self.canonical(id))).cloned().collect();
        let order = [shown, rest].concat();
        if playlist_id == FAVORITES {
            self.change(Change::Library, |s| s.favorites = order);
        } else {
            self.change_playlist(playlist_id, |p| p.song_ids = order);
        }
    }

    // ---------------- Links ----------------

    /// The groups made in a playlist, or everywhere.
    pub fn groups_for(&self, playlist_id: Option<&str>) -> &[LinkGroup] {
        match own_links(playlist_id) {
            None => &self.state.groups,
            Some(id) => self.playlist(id).map_or(&[], |p| &p.groups),
        }
    }

    pub fn group_at(&self, at: &GroupAt) -> Option<&LinkGroup> {
        self.groups_for(at.playlist.as_deref()).iter().find(|g| g.id == at.id)
    }

    /// The group a song is in (a playlist's own links win).
    pub fn group(&self, song_id: &str, playlist_id: Option<&str>) -> Option<&LinkGroup> {
        let own = own_links(playlist_id).and_then(|pid| {
            let i = *self.playlist_group_of.get(pid)?.get(song_id)?;
            self.playlist(pid)?.groups.get(i)
        });
        own.or_else(|| self.state.groups.get(*self.library_group_of.get(song_id)?))
    }

    /// A group's name as shown: its own, else made from its songs' titles.
    pub fn group_name(&self, g: &LinkGroup) -> String {
        let songs = self.songs_for(&g.song_ids);
        let titles: Vec<&str> = songs.iter().map(|s| s.title.as_str()).collect();
        linked::shown_name(g.name.as_deref(), &titles)
    }

    fn change_groups(&mut self, playlist_id: Option<&str>, f: impl FnOnce(&mut Vec<LinkGroup>)) {
        self.change(Change::Library, |s| match own_links(playlist_id) {
            None => f(&mut s.groups),
            Some(id) => {
                if let Some(p) = s.playlists.iter_mut().find(|p| p.id == id) {
                    f(&mut p.groups)
                }
            }
        });
    }

    fn change_group(&mut self, at: &GroupAt, f: impl FnOnce(&mut LinkGroup)) {
        self.change_groups(at.playlist.as_deref(), |groups| {
            if let Some(g) = groups.iter_mut().find(|g| g.id == at.id) {
                f(g)
            }
        });
    }

    /// Links songs in the given order; a song is in one group at most (per playlist).
    pub fn link(&mut self, ids: &[String], playlist_id: Option<&str>) {
        let ids = distinct(youtube::without(ids));
        let n = ids.len();
        if n < 2 {
            return;
        }
        let playlist = own_links(playlist_id).map(|id| self.playlist(id).map(|p| p.name.clone()).unwrap_or_default());
        self.change_groups(playlist_id, |groups| {
            for g in groups.iter_mut() {
                g.song_ids.retain(|id| !ids.contains(id));
            }
            groups.retain(|g| g.song_ids.len() >= 2);
            groups.push(LinkGroup { id: uuid::Uuid::new_v4().to_string(), song_ids: ids, color: None, name: None });
        });
        let place = playlist.as_ref().map_or(" (everywhere)".to_string(), |name| format!(" in playlist \"{name}\""));
        debug_log::info("library", &format!("Linked {n} songs{place}"));
        snack(format!("Linked {n} songs{}", if playlist.is_some() { " in this playlist" } else { "" }));
    }

    pub fn unlink(&mut self, at: &GroupAt) {
        debug_log::info("library", &format!("Unlinked a group{}", if at.playlist.is_none() { "" } else { " (in a playlist)" }));
        self.change_groups(at.playlist.as_deref(), |groups| groups.retain(|g| g.id != at.id));
        snack("Songs unlinked");
    }

    pub fn set_group_color(&mut self, at: &GroupAt, color: Option<i32>) {
        self.change_group(at, |g| g.color = color);
    }

    /// Names a linked group by hand; None (or only spaces) goes back to the automatic name.
    pub fn rename_group(&mut self, at: &GroupAt, name: Option<&str>) {
        let name = name.map(str::trim).filter(|n| !n.is_empty()).map(str::to_string);
        debug_log::info("library", &format!("Renamed a linked group to {}", name.as_deref().map_or("its automatic name".into(), |n| format!("\"{n}\""))));
        self.change_group(at, |g| g.name = name);
    }

    pub fn move_in_group(&mut self, at: &GroupAt, from: usize, to: usize) {
        self.change_group(at, |g| {
            if from < g.song_ids.len() && to < g.song_ids.len() {
                let x = g.song_ids.remove(from);
                g.song_ids.insert(to, x);
            }
        });
    }

    /// A song with the rest of its linked group, in order.
    pub fn with_group(&self, s: &SongRef, playlist_id: Option<&str>) -> Vec<SongRef> {
        match self.group(&s.id, playlist_id) {
            Some(g) => self.songs_for(&g.song_ids),
            None => vec![s.clone()],
        }
    }

    /// Several songs to queue, each with its whole linked group.
    pub fn with_groups(&self, songs: &[SongRef], playlist_id: Option<&str>) -> Vec<SongRef> {
        let ids: Vec<String> = songs.iter().map(|s| s.id.clone()).collect();
        self.songs_for(&linked::with_groups(&ids, |id| self.group(id, playlist_id).map(|g| g.song_ids.clone())))
    }

    /// Shuffles keeping linked songs together (a playlist's own links win over the ones made
    /// everywhere); smart also spreads artists out.
    pub fn linked_shuffle(&self, list: &[SongRef], smart: bool, playlist_id: Option<&str>) -> Vec<SongRef> {
        let ids: Vec<String> = list.iter().map(|s| s.id.clone()).collect();
        let artists: Vec<String> = list.iter().map(|s| s.library_artist().to_string()).collect();
        // When each last played, so Smart Shuffle can lean towards what you haven't heard in a while.
        let last: Vec<i64> = list.iter().map(|s| self.last_played.get(&s.id).copied().unwrap_or(0)).collect();
        let own = playlist_id.and_then(|id| self.playlist(id)).map_or(&[][..], |p| &p.groups);
        let groups: Vec<Vec<String>> = own.iter().chain(&self.state.groups).map(|g| g.song_ids.clone()).collect();
        let order = linked_shuffle_ids(&ids, &artists, &groups, smart, &last);
        let by_id: HashMap<&str, &SongRef> = list.iter().map(|s| (s.id.as_str(), s)).collect();
        order.iter().filter_map(|id| by_id.get(id.as_str()).map(|s| (*s).clone())).collect()
    }

    // ---------------- Playlists ----------------

    /// Favorite playlists first.
    pub fn sorted_playlists(&self) -> Vec<&Playlist> {
        let mut list: Vec<&Playlist> = self.state.playlists.iter().collect();
        list.sort_by_key(|p| !p.favorite);
        list
    }

    pub fn playlist(&self, id: &str) -> Option<&Playlist> {
        self.state.playlists.iter().find(|p| p.id == id)
    }

    /// "Favorite Songs", or a playlist's name.
    pub fn list_name(&self, id: &str) -> Option<&str> {
        if id == FAVORITES { Some("Favorite Songs") } else { self.playlist(id).map(|p| p.name.as_str()) }
    }

    pub fn create_playlist(&mut self, name: &str, song_ids: &[String]) -> String {
        let name = if name.trim().is_empty() { "New Playlist" } else { name.trim() };
        let p = Playlist { id: uuid::Uuid::new_v4().to_string(), name: name.into(), song_ids: distinct(youtube::without(song_ids)), ..Default::default() };
        let (id, n) = (p.id.clone(), p.song_ids.len());
        self.change(Change::Library, |s| s.playlists.push(p));
        debug_log::info("library", &format!("Created playlist \"{name}\" with {n} songs"));
        snack(format!("Created {name}"));
        id
    }

    pub fn delete_playlist(&mut self, id: &str) {
        let name = self.list_name(id).unwrap_or("playlist").to_string();
        self.change(Change::Library, |s| s.playlists.retain(|p| p.id != id));
        debug_log::info("library", &format!("Deleted playlist \"{name}\""));
        snack(format!("Deleted \"{name}\""));
    }

    fn change_playlist(&mut self, id: &str, f: impl FnOnce(&mut Playlist)) {
        self.change(Change::Library, |s| {
            if let Some(p) = s.playlists.iter_mut().find(|p| p.id == id) {
                f(p)
            }
        });
    }

    pub fn add_to_playlist(&mut self, id: &str, ids: &[String]) {
        let Some(p) = self.playlist(id) else { return };
        let ids = youtube::without(ids);
        let name = p.name.clone();
        let had: HashSet<&String> = p.song_ids.iter().collect();
        let new = distinct(ids.iter().filter(|x| !had.contains(x)).cloned());
        let (n, already) = (new.len(), ids.len() - new.len());
        if n > 0 {
            self.change_playlist(id, |p| p.song_ids.extend(new));
        }
        // Songs already in the playlist aren't added twice; say so, so none seem lost.
        let added = format!("Added {} to “{name}”", count(n, "song"));
        snack(match (n, already) {
            (0, _) => format!("Already in “{name}”"),
            (_, 0) => added,
            (_, 1) => format!("{added} (1 was already there)"),
            _ => format!("{added} ({already} were already there)"),
        });
    }

    /// Remembers songs taken out of a list by hand, so a sync lets the removal through even when
    /// it's many songs at once (see `SyncMerge`'s safety net).
    fn note_removed(&mut self, list: &str, ids: &[String]) {
        let now = now_ms();
        let keys: Vec<String> = ids.iter().filter_map(|id| crate::sync::key(self, id)).collect();
        let keep_from = now - REMOVAL_DAYS * 24 * 3600 * 1000;
        self.removed.retain(|r| r.at >= keep_from && !(r.list == list && keys.contains(&r.song)));
        self.removed.extend(keys.into_iter().map(|song| SyncRemoval { list: list.to_string(), song, at: now }));
        let (removed, ticket) = (self.removed.clone(), store::ticket());
        bg("save-removed", move || store::save_in_order(&removed, "sync_removed.json", ticket));
    }

    pub fn remove_from_playlist(&mut self, id: &str, ids: &HashSet<String>) {
        self.note_removed(id, &ids.iter().cloned().collect::<Vec<_>>());
        debug_log::info("library", &format!("Removed {} songs from playlist \"{}\"", ids.len(), self.list_name(id).unwrap_or("")));
        self.change_playlist(id, |p| p.song_ids.retain(|s| !ids.contains(s)));
    }

    /// Puts song [new] where [old] was in a playlist (a song that can't be found any more, swapped
    /// for the library's copy). If [new] is already in it, [old] just goes.
    pub fn replace_in_playlist(&mut self, id: &str, old: &str, new: &str) {
        self.note_removed(id, &[old.to_string()]);
        debug_log::info("library", &format!("Replaced a missing song in playlist \"{}\"", self.list_name(id).unwrap_or("")));
        self.change_playlist(id, |p| {
            if p.song_ids.iter().any(|s| s == new) {
                p.song_ids.retain(|s| s != old);
            } else {
                p.song_ids = distinct(p.song_ids.drain(..).map(|s| if s == old { new.to_string() } else { s }));
            }
        });
    }

    /// The playlist editor: [art] None keeps the image it has, Some(None) goes back to the first song's cover.
    pub fn edit_playlist(&mut self, id: &str, name: &str, description: &str, art: Option<Option<String>>) {
        self.change_playlist(id, |p| {
            if !name.trim().is_empty() {
                p.name = name.trim().to_string();
            }
            p.description = description.trim().to_string();
            if let Some(art) = art {
                p.art = art;
            }
        });
    }

    pub fn toggle_favorite_playlist(&mut self, id: &str) {
        self.change_playlist(id, |p| p.favorite = !p.favorite);
    }

    // ---------------- Plays and History ----------------

    pub fn record_play(&mut self, s: &Song, started_at_sec: i64, length: f64) {
        if s.is_youtube() {
            return;
        }
        let rec = PlayRecord { song: s.id.clone(), start: started_at_sec, length: length as i64 };
        self.change(Change::Listening, |st| st.plays.push(rec));
    }

    pub fn add_history(&mut self, s: &Song) {
        if s.is_youtube() {
            return;
        }
        let e = HistoryEntry { song: s.id.clone(), at: now_ms() };
        self.change(Change::Listening, |st| {
            st.history.push(e);
            let extra = st.history.len().saturating_sub(500);
            st.history.drain(..extra);
        });
    }

    pub fn clear_history(&mut self) {
        self.change(Change::Listening, |st| {
            st.history.clear();
            st.history_cleared_at = now_ms();
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ids(list: &[&str]) -> Vec<String> {
        list.iter().map(|x| x.to_string()).collect()
    }

    fn app() -> App {
        let mut a = App::default();
        a.state.playlists = vec![Playlist { id: "p".into(), name: "P".into(), song_ids: ids(&["1", "2", "3", "gone"]), ..Default::default() }];
        a.server_songs = ["1", "2", "3"].map(|id| Arc::new(Song { id: id.into(), title: id.into(), ..Default::default() })).to_vec();
        a.rebuild_library();
        a
    }

    #[test]
    fn links_in_a_playlist_and_everywhere() {
        let mut a = app();
        a.link(&ids(&["2", "1"]), None);
        a.link(&ids(&["3", "2"]), Some("p"));
        // Favorite Songs has no links of its own.
        a.link(&ids(&["1", "3"]), Some(FAVORITES));
        assert_eq!(a.group("1", Some(FAVORITES)).unwrap().song_ids, ["1", "3"]);
        // A song is in one group at most, and a group of one isn't a group.
        assert_eq!(a.state.groups.len(), 1);
        // The playlist's own links win there; the rest follows the ones made everywhere.
        assert_eq!(a.group("3", Some("p")).unwrap().song_ids, ["3", "2"]);
        assert_eq!(a.group("1", Some("p")).unwrap().song_ids, ["1", "3"]);
        assert!(a.group("2", None).is_none());

        let at = GroupAt { id: a.group("3", Some("p")).unwrap().id.clone(), playlist: Some("p".into()) };
        a.rename_group(&at, Some("  Suite "));
        a.set_group_color(&at, Some(7));
        a.move_in_group(&at, 0, 1);
        let g = a.group_at(&at).unwrap();
        assert_eq!((g.name.as_deref(), g.color, g.song_ids.clone()), (Some("Suite"), Some(7), ids(&["2", "3"])));
        a.rename_group(&at, Some(" "));
        assert_eq!(a.group_name(a.group_at(&at).unwrap()), "2 → 3");
        a.unlink(&at);
        assert!(a.group_at(&at).is_none() && a.group("3", None).is_some());
    }

    #[test]
    fn playlist_edits_keep_songs_that_are_missing_now() {
        let mut a = app();
        a.set_list_order("p", ids(&["3", "1", "2"]));
        assert_eq!(a.playlist("p").unwrap().song_ids, ["3", "1", "2", "gone"]);
        a.replace_in_playlist("p", "gone", "4");
        a.replace_in_playlist("p", "1", "4");
        a.add_to_playlist("p", &ids(&["2", "5", "5"]));
        assert_eq!(a.playlist("p").unwrap().song_ids, ["3", "2", "4", "5"]);
        a.remove_from_playlist("p", &HashSet::from(["2".to_string()]));
        a.edit_playlist("p", " ", "Words", Some(Some("art".into())));
        let p = a.playlist("p").unwrap();
        assert_eq!((p.song_ids.clone(), p.name.as_str(), p.description.as_str(), p.art.as_deref()), (ids(&["3", "4", "5"]), "P", "Words", Some("art")));
    }

    #[test]
    fn favorites_newest_first() {
        let mut a = app();
        let songs = a.songs.clone();
        a.set_favorite(&songs[..1], true);
        a.set_favorite(&songs[..], true);
        assert_eq!(a.state.favorites, ["2", "3", "1"]);
        a.toggle_favorite(&songs[2]);
        assert_eq!(a.state.favorites, ["2", "1"]);
        a.toggle_favorite_album("x");
        a.toggle_favorite_artist("The Cure");
        assert!(a.is_favorite_album("x") && a.is_favorite_artist("cure"));
        a.toggle_favorite_album("x");
        assert!(!a.is_favorite_album("x"));
    }
}
