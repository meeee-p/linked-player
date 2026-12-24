//! This PC's library ↔ the shared document ([to_sync], [from_sync]).

use crate::app::App;
use crate::core::sync::{self as core_sync, SyncData, SyncGroup, SyncHistoryEntry, SyncPlay, SyncPlaylist};
use crate::model::*;
use crate::store;
use std::cell::RefCell;
use std::collections::{BTreeSet, HashMap, HashSet};

/// Whether it's one of this PC's own songs or albums (their ids name files).
fn only_here(id: &str) -> bool {
    id.starts_with("file:") || id.starts_with("file-album:")
}

/// A song's name in the sync data now: the server's id. None if it isn't on the server.
pub fn key(a: &App, id: &str) -> Option<String> {
    if !only_here(id) {
        return Some(id.to_string());
    }
    a.server_copy_of_local.get(id).cloned().or_else(|| KNOWN_KEYS.with(|k| k.borrow().get(id).cloned()))
}

thread_local! {
    /// Every PC song's and favorite PC album's server name seen so far (`sync_keys.json`). One whose
    /// server copy isn't known right now (its drive unplugged, its folder renamed, "Hide copies" off)
    /// keeps the name it last had: otherwise the next sync would read it as taken out of every
    /// playlist and pass that on to the other devices.
    static KNOWN_KEYS: RefCell<HashMap<String, String>> =
        RefCell::new(store::load("sync_keys.json").unwrap_or_default());
}

/// Another server has its own names for the songs.
pub fn forget_names() {
    KNOWN_KEYS.with(|k| k.borrow_mut().clear());
    store::delete("sync_keys.json");
}

/// The server names of the PC's songs and albums for ONE sync, from reading the library to putting
/// the result in it. Songs can get their server copy while a sync runs (the server's song list comes
/// in): looked up anew then, a song that wasn't sent as "only on this PC" would look like one that
/// another device took out, and leave its playlist.
pub struct Names(HashMap<String, String>);

impl Names {
    /// The names now, kept for later too (saved when something is new).
    pub fn now(a: &App, s: &LibraryState) -> Names {
        let albums = s.favorite_albums.iter().filter(|id| id.starts_with("file-album:")).filter_map(|id| Some((id.clone(), album_copy(a, id)?)));
        let current: Vec<(String, String)> = a.server_copy_of_local.iter().map(|(id, k)| (id.clone(), k.clone())).chain(albums).collect();
        KNOWN_KEYS.with(|k| {
            let mut k = k.borrow_mut();
            let mut changed = false;
            for (id, key) in current {
                changed |= k.get(&id) != Some(&key);
                k.insert(id, key);
            }
            if changed {
                let (all, ticket) = (k.clone(), store::ticket());
                crate::runtime::bg("save-sync-keys", move || store::save_in_order(&all, "sync_keys.json", ticket));
            }
            Names(k.clone())
        })
    }

    /// A song's or album's name in the sync data, or None if it's only on this PC.
    fn of(&self, id: &str) -> Option<String> {
        if only_here(id) { self.0.get(id).cloned() } else { Some(id.to_string()) }
    }

    fn all(&self, ids: &[String]) -> Vec<String> {
        core_sync::distinct(ids.iter().filter_map(|id| self.of(id)))
    }
}

/// The groups that sync, and the ones that stay on this PC (`groups_only_here`).
fn split_groups<'a>(names: &Names, groups: &'a [LinkGroup]) -> (Vec<&'a LinkGroup>, Vec<&'a LinkGroup>) {
    let songs: Vec<&[String]> = groups.iter().map(|g| g.song_ids.as_slice()).collect();
    let here = core_sync::groups_only_here(&songs, |id| names.of(id));
    let (stay, sync): (Vec<_>, Vec<_>) = groups.iter().enumerate().partition(|(i, _)| here.contains(i));
    (sync.into_iter().map(|x| x.1).collect(), stay.into_iter().map(|x| x.1).collect())
}

fn sync_groups(names: &Names, groups: &[LinkGroup]) -> Vec<SyncGroup> {
    let to_sync = split_groups(names, groups).0;
    to_sync.into_iter().map(|g| SyncGroup { id: g.id.clone(), songs: g.song_ids.iter().filter_map(|id| names.of(id)).collect(), color: g.color, name: g.name.clone() }).collect()
}

/// A PC album's server id: the server album of one of its songs' copies.
fn album_copy(a: &App, album_id: &str) -> Option<String> {
    let album = a.albums_by_id.get(album_id)?;
    album.songs.iter().find_map(|s| a.server_copy_of_local.get(&s.id).and_then(|id| a.server_by_id.get(id)).map(|x| x.album_id.clone()))
}

fn album_id(a: &App, key: &str) -> String {
    if a.albums_by_id.contains_key(key) {
        return key.to_string();
    }
    let Some(song) = a.server_songs.iter().find(|s| s.album_id == key) else { return key.to_string() };
    a.local_copy_of_server.get(&song.id).and_then(|id| a.songs_by_id.get(id)).map(|s| s.album_id.clone()).unwrap_or_else(|| key.to_string())
}

pub fn to_sync(a: &App, s: &LibraryState, names: &Names) -> SyncData {
    let mut fav_albums: Vec<String> = s.favorite_albums.iter().filter_map(|id| names.of(id)).collect();
    fav_albums.sort();
    fav_albums.dedup();
    SyncData {
        favorites: names.all(&s.favorites),
        favorite_albums: fav_albums,
        favorite_artists: s.favorite_artists.iter().cloned().collect(),
        groups: core_sync::one_group_per_song(sync_groups(names, &s.groups)),
        playlists: s
            .playlists
            .iter()
            .map(|p| SyncPlaylist {
                id: p.id.clone(),
                name: p.name.clone(),
                summary: p.description.clone(),
                favorite: p.favorite,
                songs: names.all(&p.song_ids),
                groups: core_sync::one_group_per_song(sync_groups(names, &p.groups)),
                art: p.art.clone(),
            })
            .collect(),
        plays: s.plays.iter().filter_map(|p| names.of(&p.song).map(|k| SyncPlay { song: k, start: p.start, length: p.length })).collect(),
        history: s.history.iter().filter(|h| h.at > s.history_cleared_at).filter_map(|h| names.of(&h.song).map(|k| SyncHistoryEntry { song: k, at: h.at })).collect(),
        history_cleared_at: s.history_cleared_at,
        paths: Default::default(),
        // Hand removals still out of their list (one added back again no longer counts).
        removed: a
            .removed
            .iter()
            .filter(|r| {
                let list = if r.list == core_sync::FAVORITES_LIST { Some(&s.favorites) } else { s.playlists.iter().find(|p| p.id == r.list).map(|p| &p.song_ids) };
                list.is_some_and(|l| !l.iter().any(|id| names.of(id).as_deref() == Some(r.song.as_str())))
            })
            .cloned()
            .collect(),
    }
}

pub fn from_sync(a: &App, d: &SyncData, before: &LibraryState, names: &Names) -> LibraryState {
    let copy_of = |k: &str| a.local_copy_of_server.get(k).cloned();
    let ids = |keys: &[String], local: &[String]| {
        let here: Vec<String> = local.iter().filter(|id| a.songs_by_id.contains_key(*id)).cloned().collect();
        core_sync::songs_here(keys, &here, |id| names.of(id), copy_of)
    };
    // Puts this PC's unsynced songs back where they were.
    let with_unsynced = |synced: Vec<String>, local: &[String]| {
        let mut out = synced;
        for (i, id) in local.iter().enumerate() {
            if names.of(id).is_none() && !out.contains(id) {
                let at = i.min(out.len());
                out.insert(at, id.clone());
            }
        }
        out
    };
    let groups = |synced: &[SyncGroup], local: &[LinkGroup]| {
        let kept = split_groups(names, local).1;
        let taken: HashSet<&String> = kept.iter().flat_map(|g| g.song_ids.iter()).collect();
        let others: Vec<String> = local.iter().flat_map(|g| g.song_ids.iter()).filter(|id| !taken.contains(id)).cloned().collect();
        let from_server = synced
            .iter()
            .map(|g| LinkGroup { id: g.id.clone(), song_ids: ids(&g.songs, &others).into_iter().filter(|x| !taken.contains(x)).collect(), color: g.color, name: g.name.clone() })
            .filter(|g| g.song_ids.len() >= 2);
        // A second group of the same songs goes last, so the next sync sends the same one of the two.
        let (unsynced, doubles): (Vec<&LinkGroup>, Vec<&LinkGroup>) = kept.iter().partition(|g| g.song_ids.iter().any(|id| names.of(id).is_none()));
        let out: Vec<LinkGroup> = unsynced.into_iter().cloned().chain(from_server).chain(doubles.into_iter().cloned()).collect();
        out
    };
    let old: HashMap<&str, &Playlist> = before.playlists.iter().map(|p| (p.id.as_str(), p)).collect();
    let own_albums: Vec<String> = before.favorite_albums.iter().filter(|id| a.albums_by_id.contains_key(*id)).cloned().collect();
    let album_copy_of = |k: &str| Some(album_id(a, k)).filter(|id| id != k);
    let mut favorite_albums: BTreeSet<String> = core_sync::songs_here(&d.favorite_albums, &own_albums, |id| names.of(id), album_copy_of).into_iter().collect();
    favorite_albums.extend(before.favorite_albums.iter().filter(|id| names.of(id).is_none()).cloned());
    // Plays and History: under the name the song was played by here.
    let mut played: HashMap<String, &String> = HashMap::new();
    for id in before.plays.iter().map(|p| &p.song).chain(before.history.iter().map(|h| &h.song)) {
        if id.starts_with("file:") && a.songs_by_id.contains_key(id) {
            if let Some(k) = names.of(id) {
                played.entry(k).or_insert(id);
            }
        }
    }
    let one = |k: &String| copy_of(k).or_else(|| played.get(k).map(|id| id.to_string())).unwrap_or_else(|| k.clone());
    let mut plays: Vec<PlayRecord> = d.plays.iter().map(|p| PlayRecord { song: one(&p.song), start: p.start, length: p.length }).collect();
    plays.extend(before.plays.iter().filter(|p| names.of(&p.song).is_none()).cloned());
    plays.sort_by_key(|p| p.start);
    let mut history: Vec<HistoryEntry> = d.history.iter().map(|h| HistoryEntry { song: one(&h.song), at: h.at }).collect();
    history.extend(before.history.iter().filter(|h| names.of(&h.song).is_none() && h.at > d.history_cleared_at).cloned());
    history.sort_by_key(|h| h.at);
    LibraryState {
        favorites: with_unsynced(ids(&d.favorites, &before.favorites), &before.favorites),
        favorite_albums,
        favorite_artists: d.favorite_artists.iter().cloned().collect(),
        groups: groups(&d.groups, &before.groups),
        playlists: d
            .playlists
            .iter()
            .map(|sp| {
                let o = old.get(sp.id.as_str());
                let had = o.map(|p| p.song_ids.as_slice()).unwrap_or(&[]);
                Playlist {
                    id: sp.id.clone(),
                    name: sp.name.clone(),
                    description: sp.summary.clone(),
                    favorite: sp.favorite,
                    song_ids: with_unsynced(ids(&sp.songs, had), had),
                    groups: groups(&sp.groups, o.map(|p| p.groups.as_slice()).unwrap_or(&[])),
                    art: sp.art.clone(),
                }
            })
            .collect(),
        plays,
        history,
        history_cleared_at: d.history_cleared_at,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::Song;
    use std::sync::Arc;

    #[test]
    fn a_song_matched_during_a_sync_stays_in_its_playlist() {
        let song = |id: &str| Arc::new(Song { id: id.into(), title: "Honey".into(), artist: "Mira Sol".into(), album: "Salt".into(), duration: 180.0, ..Default::default() });
        let mut a = App::load();
        a.local_songs = vec![song("file:honey")];
        a.rebuild_library();
        let ids = vec!["file:honey".to_string()];
        let state = LibraryState {
            favorites: ids.clone(),
            playlists: vec![Playlist { id: "p".into(), song_ids: ids.clone(), ..Default::default() }],
            ..Default::default()
        };
        // Read: the song isn't matched yet, so it isn't sent.
        let names = Names::now(&a, &state);
        let sent = to_sync(&a, &state, &names);
        assert!(sent.favorites.is_empty() && sent.playlists[0].songs.is_empty());
        // The server's song list comes in, then the result.
        a.server_songs = vec![song("s1")];
        a.rebuild_library();
        assert_eq!(key(&a, "file:honey").as_deref(), Some("s1"));
        let after = from_sync(&a, &sent, &state, &names);
        assert_eq!(after.playlists[0].song_ids, ids);
        assert_eq!(after.favorites, ids);
        // The next sync sends it.
        assert_eq!(to_sync(&a, &after, &Names::now(&a, &after)).favorites, ["s1"]);
    }

    #[test]
    fn groups_of_both_copies_stay_apart() {
        // "Hide copies" off: your own copies are linked, and the server's copies of the same songs too.
        let song = |id: &str, title: &str| Arc::new(Song { id: id.into(), title: title.into(), artist: "Mira Sol".into(), album: "Salt".into(), duration: 180.0, ..Default::default() });
        let mut a = App::load();
        a.hide_copies = true;
        a.local_songs = vec![song("file:in", "Intro"), song("file:ho", "Honey")];
        a.server_songs = vec![song("s1", "Intro"), song("s2", "Honey")];
        a.rebuild_library();
        let group = |id: &str, songs: [&str; 2]| LinkGroup { id: id.into(), song_ids: songs.map(String::from).to_vec(), color: None, name: None };
        let state = LibraryState { groups: vec![group("mine", ["file:in", "file:ho"]), group("theirs", ["s1", "s2"])], ..Default::default() };
        let known = Names::now(&a, &state); // while they're matched
        a.hide_copies = false;
        a.rebuild_library();
        let mut sent = to_sync(&a, &state, &known);
        assert_eq!(sent.groups.iter().map(|g| g.id.as_str()).collect::<Vec<_>>(), ["mine"]);
        assert_eq!(from_sync(&a, &sent, &state, &known).groups, state.groups);
        // The first group is renamed on another device: the second one still stays as it is.
        sent.groups[0].name = Some("Suite".into());
        let after = from_sync(&a, &sent, &state, &known).groups;
        assert_eq!(after[0].name.as_deref(), Some("Suite"));
        assert_eq!((&after[0].song_ids, &after[1]), (&state.groups[0].song_ids, &state.groups[1]));
    }
}
