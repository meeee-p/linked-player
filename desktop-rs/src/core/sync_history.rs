//! A copy of the sync data each day, a week kept (port of SyncHistory.kt).
use super::sync::{one_group_per_song, SyncData};
use std::collections::{BTreeMap, HashMap, HashSet};

pub const PREFIX: &str = "Linked Player sync history (";
pub const KEEP: usize = 7;

pub fn name_for(day: &str) -> String {
    format!("{PREFIX}{day})")
}

pub fn day_of(name: &str) -> Option<String> {
    if !name.starts_with(PREFIX) || !name.ends_with(')') {
        return None;
    }
    let day = &name[PREFIX.len()..name.len() - 1];
    let b = day.as_bytes();
    let ok = b.len() == 10 && b.iter().enumerate().all(|(i, c)| if i == 4 || i == 7 { *c == b'-' } else { c.is_ascii_digit() });
    ok.then(|| day.to_string())
}

/// Days on the server, newest first (playlist id, day).
pub fn days(by_name: &HashMap<String, String>) -> Vec<(String, String)> {
    let mut out: Vec<(String, String)> = by_name.iter().filter_map(|(n, id)| day_of(n).map(|d| (id.clone(), d))).collect();
    out.sort_by(|a, b| b.1.cmp(&a.1));
    out
}

pub fn outdated(by_name: &HashMap<String, String>) -> Vec<String> {
    days(by_name).into_iter().skip(KEEP).map(|d| d.0).collect()
}

#[derive(Clone, Debug, PartialEq)]
pub struct PlaylistThen {
    pub id: String,
    pub name: String,
    pub songs_then: usize,
    pub missing_now: usize,
    pub deleted: bool,
}

pub fn compare(now: &SyncData, then: &SyncData) -> Vec<PlaylistThen> {
    let mut out: Vec<PlaylistThen> = then
        .playlists
        .iter()
        .map(|p| {
            let c = now.playlists.iter().find(|x| x.id == p.id);
            let have: HashSet<&String> = c.map(|c| c.songs.iter().collect()).unwrap_or_default();
            PlaylistThen {
                id: p.id.clone(),
                name: c.map(|c| c.name.clone()).unwrap_or_else(|| p.name.clone()),
                songs_then: p.songs.len(),
                missing_now: p.songs.iter().filter(|s| !have.contains(s)).count(),
                deleted: c.is_none(),
            }
        })
        .collect();
    out.sort_by(|a, b| {
        let fa = a.missing_now > 0 || a.deleted;
        let fb = b.missing_now > 0 || b.deleted;
        fb.cmp(&fa).then(a.name.to_lowercase().cmp(&b.name.to_lowercase()))
    });
    out
}

pub fn missing_favorites(now: &SyncData, then: &SyncData) -> usize {
    let have: HashSet<&String> = now.favorites.iter().collect();
    then.favorites.iter().filter(|f| !have.contains(f)).count()
}

fn merged_paths(then: &SyncData, now: &SyncData) -> BTreeMap<String, String> {
    let mut p = then.paths.clone();
    p.extend(now.paths.iter().map(|(k, v)| (k.clone(), v.clone())));
    p
}

pub fn restore_playlist(now: &SyncData, then: &SyncData, id: &str) -> SyncData {
    let Some(old) = then.playlists.iter().find(|p| p.id == id) else { return now.clone() };
    let cur = now.playlists.iter().find(|p| p.id == id);
    let restored = match cur {
        None => old.clone(),
        Some(cur) => {
            let old_set: HashSet<&String> = old.songs.iter().collect();
            let mut songs = old.songs.clone();
            songs.extend(cur.songs.iter().filter(|s| !old_set.contains(s)).cloned());
            let taken: HashSet<&String> = old.groups.iter().flat_map(|g| g.songs.iter()).collect();
            let mut groups: Vec<_> = old.groups.iter().filter(|g| g.songs.iter().all(|s| songs.contains(s))).cloned().collect();
            groups.extend(cur.groups.iter().filter(|g| g.songs.iter().all(|s| !taken.contains(s))).cloned());
            let mut r = cur.clone();
            r.songs = songs;
            r.groups = one_group_per_song(groups);
            r
        }
    };
    let mut out = now.clone();
    if cur.is_none() {
        out.playlists.push(restored);
    } else {
        for p in out.playlists.iter_mut() {
            if p.id == id {
                *p = restored.clone();
            }
        }
    }
    out.paths = merged_paths(then, now);
    out
}

pub fn restore_favorites(now: &SyncData, then: &SyncData) -> SyncData {
    let have: HashSet<&String> = now.favorites.iter().collect();
    let back: Vec<String> = then.favorites.iter().filter(|f| !have.contains(f)).cloned().collect();
    if back.is_empty() {
        return now.clone();
    }
    let mut out = now.clone();
    out.favorites.extend(back);
    out.paths = merged_paths(then, now);
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::core::sync::{SyncGroup, SyncPlaylist};
    fn s(v: &[&str]) -> Vec<String> {
        v.iter().map(|x| x.to_string()).collect()
    }
    fn pl(id: &str, name: &str, songs: &[&str]) -> SyncPlaylist {
        SyncPlaylist { id: id.into(), name: name.into(), songs: s(songs), ..Default::default() }
    }
    #[test]
    fn names_and_days() {
        assert_eq!(name_for("2026-12-04"), "Linked Player sync history (2026-12-04)");
        assert_eq!(day_of("Linked Player sync history (2026-12-04)").as_deref(), Some("2026-12-04"));
        assert_eq!(day_of("Linked Player sync data (don't edit or delete)"), None);
        assert_eq!(day_of("Linked Player sync history (soon)"), None);
    }
    #[test]
    fn keeps_the_newest_week() {
        let mut names: HashMap<String, String> = (1..=9).map(|i| (name_for(&format!("2026-12-0{i}")), format!("id{i}"))).collect();
        names.insert("My playlist".into(), "x".into());
        assert_eq!(outdated(&names), s(&["id2", "id1"]));
        assert_eq!(days(&names)[0].0, "id9");
    }
    #[test]
    fn restoring_a_playlist_adds_back_what_was_lost() {
        let mut p = pl("p", "Road", &["a", "b", "c", "d"]);
        p.groups = vec![SyncGroup { id: "g".into(), songs: s(&["b", "c"]), color: None, name: None }];
        let then = SyncData { playlists: vec![p], ..Default::default() };
        let now = SyncData { playlists: vec![pl("p", "Road trip", &["a", "e"])], ..Default::default() };
        let r = restore_playlist(&now, &then, "p").playlists[0].clone();
        assert_eq!(r.songs, s(&["a", "b", "c", "d", "e"]));
        assert_eq!(r.name, "Road trip");
        assert_eq!(r.groups[0].songs, s(&["b", "c"]));
        assert_eq!(compare(&now, &then)[0].missing_now, 3);
    }
    #[test]
    fn deleted_playlist_comes_back_and_favorites() {
        let then = SyncData { playlists: vec![pl("p", "Gone", &["a"])], ..Default::default() };
        let r = restore_playlist(&SyncData::default(), &then, "p");
        assert_eq!(r.playlists[0].name, "Gone");
        assert!(compare(&SyncData::default(), &then)[0].deleted);
        let r = restore_favorites(&SyncData { favorites: s(&["x", "a"]), ..Default::default() }, &SyncData { favorites: s(&["a", "b", "c"]), ..Default::default() });
        assert_eq!(r.favorites, s(&["x", "a", "b", "c"]));
        assert_eq!(missing_favorites(&SyncData { favorites: s(&["a"]), ..Default::default() }, &SyncData { favorites: s(&["a", "b", "c"]), ..Default::default() }), 2);
    }
}
