//! The server sync document and its three-way merge: a port of :core `LibrarySync.kt`, kept
//! byte-for-byte compatible in JSON with the phones (kotlinx with `encodeDefaults = false` and
//! `explicitNulls = false`: default values and nulls are left out).

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

fn is_zero_i64(v: &i64) -> bool {
    *v == 0
}
fn is_false(v: &bool) -> bool {
    !*v
}
fn is_one(v: &i32) -> bool {
    *v == 1
}
fn one() -> i32 {
    1
}

/// A linked group: songs (server ids) in play order, and an optional custom bar color (ARGB, signed like Kotlin's Int).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SyncGroup {
    pub id: String,
    #[serde(default)]
    pub songs: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub color: Option<i32>,
    /// A name given by hand (none = the automatic one, `linked::auto_name`).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SyncPlaylist {
    pub id: String,
    pub name: String,
    #[serde(rename = "description", default, skip_serializing_if = "String::is_empty")]
    pub summary: String,
    #[serde(default, skip_serializing_if = "is_false")]
    pub favorite: bool,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub songs: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub groups: Vec<SyncGroup>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub art: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SyncPlay {
    pub song: String,
    pub start: i64,
    #[serde(default, skip_serializing_if = "is_zero_i64")]
    pub length: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SyncHistoryEntry {
    pub song: String,
    pub at: i64,
}

pub const HISTORY_MAX: usize = 500;
/// [SyncRemoval::list] for Favorite Songs.
pub const FAVORITES_LIST: &str = "favorites";
pub const REMOVAL_DAYS: i64 = 30;

/// A song taken out of a list by hand (`list`: [FAVORITES_LIST] or a playlist id), at `at` ms.
/// It lets a big removal through the merge's safety net on every device; kept [REMOVAL_DAYS] days.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SyncRemoval {
    pub list: String,
    pub song: String,
    pub at: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SyncData {
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub favorites: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub favorite_albums: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub favorite_artists: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub groups: Vec<SyncGroup>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub playlists: Vec<SyncPlaylist>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub plays: Vec<SyncPlay>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub history: Vec<SyncHistoryEntry>,
    #[serde(default, skip_serializing_if = "is_zero_i64")]
    pub history_cleared_at: i64,
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub paths: BTreeMap<String, String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub removed: Vec<SyncRemoval>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SyncEnvelope {
    #[serde(default = "one", skip_serializing_if = "is_one")]
    pub format: i32,
    #[serde(default, skip_serializing_if = "is_zero_i64")]
    pub rev: i64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub writer: String,
    #[serde(default, skip_serializing_if = "is_default_data")]
    pub data: SyncData,
}

fn is_default_data(d: &SyncData) -> bool {
    *d == SyncData::default()
}

impl Default for SyncEnvelope {
    fn default() -> Self {
        SyncEnvelope { format: 1, rev: 0, writer: String::new(), data: SyncData::default() }
    }
}

pub mod sync_json {
    use super::*;
    pub fn encode(e: &SyncEnvelope) -> String {
        serde_json::to_string(e).unwrap_or_default()
    }
    pub fn decode(text: &str) -> Result<SyncEnvelope, String> {
        serde_json::from_str(text).map_err(|e| e.to_string())
    }
    pub fn encode_data(d: &SyncData) -> String {
        serde_json::to_string(d).unwrap_or_default()
    }
    pub fn decode_data(text: &str) -> Result<SyncData, String> {
        serde_json::from_str(text).map_err(|e| e.to_string())
    }
}

/// Order-keeping distinct (Kotlin's `distinct()`).
pub fn distinct<T: Clone + Eq + std::hash::Hash>(v: impl IntoIterator<Item = T>) -> Vec<T> {
    let mut seen = HashSet::new();
    v.into_iter().filter(|x| seen.insert(x.clone())).collect()
}

/// The songs here for the server names in `keys` (a list from the sync data): this device's copy
/// when it's known (`copy_of`), else the songs `local` (the list as it was here) already had under
/// that name, else the server's song. The middle step keeps your own copy in its place while its
/// server copy isn't matched: with "Hide copies" off, or after the server song went.
/// `SyncNames.songsHere` in :core.
pub fn songs_here(keys: &[String], local: &[String], name_of: impl Fn(&str) -> Option<String>, copy_of: impl Fn(&str) -> Option<String>) -> Vec<String> {
    let mut named: HashMap<String, Vec<&String>> = HashMap::new();
    for id in local {
        if let Some(name) = name_of(id) {
            named.entry(name).or_default().push(id);
        }
    }
    distinct(keys.iter().flat_map(|k| match (copy_of(k), named.get(k)) {
        (Some(copy), _) => vec![copy],
        (None, Some(ids)) => ids.iter().map(|id| id.to_string()).collect(),
        (None, None) => vec![k.clone()],
    }))
}

/// See [guard_removals].
pub const MASS_REMOVAL: usize = 20;

fn keep(x: &str, base: &HashSet<&str>, local: &HashSet<&str>, remote: &HashSet<&str>) -> bool {
    if local.contains(x) != base.contains(x) {
        local.contains(x)
    } else {
        remote.contains(x)
    }
}

/// A safety net: a side that removed more than [MASS_REMOVAL] songs and more than a quarter of
/// the list at once gets those removals undone (that's a device that can't see the songs). Songs
/// removed by hand (`by_hand`, from [SyncData::removed]) don't count and are never put back.
fn guard_removals(base: &[String], local: &[String], remote: &[String], by_hand: &HashSet<String>) -> (Vec<String>, Vec<String>) {
    let b: HashSet<&str> = base.iter().map(|s| s.as_str()).collect();
    let fix = |side: &[String]| -> Vec<String> {
        let s: HashSet<&str> = side.iter().map(|s| s.as_str()).collect();
        let gone: Vec<String> = base.iter().filter(|x| !s.contains(x.as_str()) && !by_hand.contains(*x)).cloned().collect();
        let mut out = side.to_vec();
        if gone.len() > MASS_REMOVAL && gone.len() * 4 > b.len() {
            out.extend(gone);
        }
        out
    };
    (fix(local), fix(remote))
}

fn set_of(v: &[String]) -> HashSet<&str> {
    v.iter().map(|s| s.as_str()).collect()
}

fn merge_set(base: &[String], local: &[String], remote: &[String]) -> Vec<String> {
    let (b, l, r) = (set_of(base), set_of(local), set_of(remote));
    let mut all: Vec<String> = distinct(local.iter().chain(remote.iter()).cloned());
    all.retain(|x| keep(x, &b, &l, &r));
    all.sort();
    all
}

fn merge_newest_first(base: &[String], local_in: &[String], remote_in: &[String], by_hand: &HashSet<String>) -> Vec<String> {
    let (local, remote) = guard_removals(base, local_in, remote_in, by_hand);
    let (b, l, r) = (set_of(base), set_of(&local), set_of(&remote));
    let from_remote = remote.iter().filter(|x| !l.contains(x.as_str()) && keep(x, &b, &l, &r));
    let from_local = local.iter().filter(|x| keep(x, &b, &l, &r));
    distinct(from_remote.chain(from_local).cloned())
}

fn merge_ordered(base: &[String], local_in: &[String], remote_in: &[String], by_hand: &HashSet<String>) -> Vec<String> {
    let (local, remote) = guard_removals(base, local_in, remote_in, by_hand);
    let (b, l, r) = (set_of(base), set_of(&local), set_of(&remote));
    let a = local.iter().filter(|x| keep(x, &b, &l, &r));
    let c = remote.iter().filter(|x| !l.contains(x.as_str()) && keep(x, &b, &l, &r));
    distinct(a.chain(c).cloned())
}

fn merge_keyed<T: Clone + PartialEq>(
    base: &[T],
    local: &[T],
    remote: &[T],
    id: impl Fn(&T) -> &str,
    both: impl Fn(Option<&T>, &T, &T) -> T,
    always_combine: bool,
) -> Vec<T> {
    let b: HashMap<&str, &T> = base.iter().map(|x| (id(x), x)).collect();
    let l: HashMap<&str, &T> = local.iter().map(|x| (id(x), x)).collect();
    let r: HashMap<&str, &T> = remote.iter().map(|x| (id(x), x)).collect();
    let order = distinct(local.iter().chain(remote.iter()).map(|x| id(x).to_string()));
    let mut out = Vec::new();
    for key in order {
        let (bv, lv, rv) = (b.get(key.as_str()).copied(), l.get(key.as_str()).copied(), r.get(key.as_str()).copied());
        let v = if always_combine && lv.is_some() && rv.is_some() && lv != rv {
            Some(both(bv, lv.unwrap(), rv.unwrap()))
        } else if lv == bv {
            rv.cloned()
        } else if rv == bv {
            lv.cloned()
        } else if lv.is_none() {
            rv.cloned()
        } else if rv.is_none() {
            lv.cloned()
        } else {
            Some(both(bv, lv.unwrap(), rv.unwrap()))
        };
        if let Some(v) = v {
            out.push(v);
        }
    }
    out
}

fn merge_groups(base: &[SyncGroup], local: &[SyncGroup], remote: &[SyncGroup]) -> Vec<SyncGroup> {
    // Edited on both sides: this PC's songs; color and name from whichever side changed them.
    merge_keyed(
        base,
        local,
        remote,
        |g| g.id.as_str(),
        |b, l, r| SyncGroup {
            color: if b.is_some_and(|b| l.color == b.color) { r.color } else { l.color },
            name: if b.is_some_and(|b| l.name == b.name) { r.name.clone() } else { l.name.clone() },
            ..l.clone()
        },
        false,
    )
}

fn merge_playlist(base: Option<&SyncPlaylist>, local: &SyncPlaylist, remote: &SyncPlaylist, by_hand: &HashSet<String>) -> SyncPlaylist {
    fn pick<V: PartialEq + Clone>(base: Option<&SyncPlaylist>, local: &SyncPlaylist, remote: &SyncPlaylist, get: impl Fn(&SyncPlaylist) -> V) -> V {
        match base {
            Some(b) if get(local) == get(b) => get(remote),
            _ => get(local),
        }
    }
    let empty: Vec<String> = Vec::new();
    let empty_g: Vec<SyncGroup> = Vec::new();
    SyncPlaylist {
        id: local.id.clone(),
        name: pick(base, local, remote, |p| p.name.clone()),
        summary: pick(base, local, remote, |p| p.summary.clone()),
        favorite: pick(base, local, remote, |p| p.favorite),
        songs: merge_ordered(base.map(|b| &b.songs).unwrap_or(&empty), &local.songs, &remote.songs, by_hand),
        groups: one_group_per_song(merge_groups(base.map(|b| &b.groups).unwrap_or(&empty_g), &local.groups, &remote.groups)),
        art: pick(base, local, remote, |p| p.art.clone()),
    }
}

/// Which linked groups (by place in the list) stay on this device: one with a song that isn't on
/// the server, and one with another copy of a song that an earlier group already has. (With "Hide
/// copies" off you can link your own copies and the server's: the same songs in the sync data, where
/// a song can be in one group only.) `SyncNames.groupsOnlyHere` in :core.
pub fn groups_only_here(groups: &[&[String]], name_of: impl Fn(&str) -> Option<String>) -> HashSet<usize> {
    let mut used: HashMap<String, &String> = HashMap::new();
    let mut here = HashSet::new();
    for (i, songs) in groups.iter().enumerate() {
        let named: Vec<(Option<String>, &String)> = songs.iter().map(|id| (name_of(id), id)).collect();
        let stays = named.iter().any(|(name, id)| name.as_ref().is_none_or(|n| used.get(n).is_some_and(|u| u != id)));
        if stays {
            here.insert(i);
        } else {
            used.extend(named.into_iter().filter_map(|(name, id)| Some((name?, id))));
        }
    }
    here
}

/// A song can only be in one group: later groups lose songs already linked, and groups under 2 songs go.
pub fn one_group_per_song(groups: Vec<SyncGroup>) -> Vec<SyncGroup> {
    let mut used: HashSet<String> = HashSet::new();
    let mut out = Vec::new();
    for g in groups {
        let songs: Vec<String> = distinct(g.songs.iter().cloned()).into_iter().filter(|s| !used.contains(s)).collect();
        if songs.len() >= 2 {
            used.extend(songs.iter().cloned());
            out.push(SyncGroup { songs, ..g });
        }
    }
    out
}

/// Combines this device's data with the server's, both against the last synced state. Pure.
pub fn merge(base: &SyncData, local: &SyncData, remote: &SyncData) -> SyncData {
    let cleared_at = local.history_cleared_at.max(remote.history_cleared_at);
    // plays: every play once (song, start), oldest first (stable sort, like Kotlin's sortedBy)
    let mut seen = HashSet::new();
    let mut plays: Vec<SyncPlay> = local
        .plays
        .iter()
        .chain(remote.plays.iter())
        .filter(|p| seen.insert((p.song.clone(), p.start)))
        .cloned()
        .collect();
    plays.sort_by_key(|p| p.start);
    let mut seen_h = HashSet::new();
    let mut history: Vec<SyncHistoryEntry> = local
        .history
        .iter()
        .chain(remote.history.iter())
        .filter(|h| h.at > cleared_at)
        .filter(|h| seen_h.insert((h.song.clone(), h.at)))
        .cloned()
        .collect();
    history.sort_by_key(|h| h.at);
    if history.len() > HISTORY_MAX {
        history.drain(0..history.len() - HISTORY_MAX);
    }
    // Removals made by hand on either side: the newest per list and song, in first-seen order.
    let mut removals: Vec<SyncRemoval> = Vec::new();
    let mut at: HashMap<(String, String), usize> = HashMap::new();
    for r in local.removed.iter().chain(remote.removed.iter()) {
        match at.get(&(r.list.clone(), r.song.clone())) {
            Some(&i) => {
                if r.at > removals[i].at {
                    removals[i] = r.clone();
                }
            }
            None => {
                at.insert((r.list.clone(), r.song.clone()), removals.len());
                removals.push(r.clone());
            }
        }
    }
    let mut by_hand: HashMap<String, HashSet<String>> = HashMap::new();
    for r in &removals {
        by_hand.entry(r.list.clone()).or_default().insert(r.song.clone());
    }
    let none = HashSet::new();
    let merged = SyncData {
        favorites: merge_newest_first(&base.favorites, &local.favorites, &remote.favorites, by_hand.get(FAVORITES_LIST).unwrap_or(&none)),
        favorite_albums: merge_set(&base.favorite_albums, &local.favorite_albums, &remote.favorite_albums),
        favorite_artists: merge_set(&base.favorite_artists, &local.favorite_artists, &remote.favorite_artists),
        groups: one_group_per_song(merge_groups(&base.groups, &local.groups, &remote.groups)),
        playlists: merge_keyed(
            &base.playlists,
            &local.playlists,
            &remote.playlists,
            |p| p.id.as_str(),
            |b, l, r| merge_playlist(b, l, r, by_hand.get(&l.id).unwrap_or(&none)),
            true,
        ),
        plays,
        history,
        history_cleared_at: cleared_at,
        paths: BTreeMap::new(),
        removed: Vec::new(),
    };
    let removed = kept_removals(removals, &merged);
    SyncData { removed, ..merged }
}

/// The removals worth keeping after a merge: from the last [REMOVAL_DAYS] days (counted back from
/// the newest), and only while the song is still out of its list. Sorted (at, list, song).
fn kept_removals(removals: Vec<SyncRemoval>, merged: &SyncData) -> Vec<SyncRemoval> {
    let Some(newest) = removals.iter().map(|r| r.at).max() else { return Vec::new() };
    let keep_from = newest - REMOVAL_DAYS * 24 * 3600 * 1000;
    let favorites: HashSet<&str> = set_of(&merged.favorites);
    let lists: HashMap<&str, HashSet<&str>> = merged.playlists.iter().map(|p| (p.id.as_str(), set_of(&p.songs))).collect();
    let mut out: Vec<SyncRemoval> = removals
        .into_iter()
        .filter(|r| r.at >= keep_from)
        .filter(|r| {
            let now = if r.list == FAVORITES_LIST { Some(&favorites) } else { lists.get(r.list.as_str()) };
            now.is_some_and(|n| !n.contains(r.song.as_str()))
        })
        .collect();
    out.sort_by(|a, b| (a.at, &a.list, &a.song).cmp(&(b.at, &b.list, &b.song)));
    out
}

/// [merge], but songs the server now knows by a new id are found again by their file path first.
pub fn merge_keeping_paths(base: &SyncData, local: &SyncData, remote: &SyncData, current: &HashMap<String, String>) -> SyncData {
    let mut known: HashMap<String, String> = HashMap::new();
    for m in [&base.paths, &remote.paths, &local.paths] {
        for (k, v) in m.iter() {
            known.insert(k.clone(), v.clone());
        }
    }
    let map = path_match::renames(&known, current);
    let result = merge(&base.renamed_songs(&map), &local.renamed_songs(&map), &remote.renamed_songs(&map));
    let renamed_known: HashMap<String, String> = known.iter().map(|(id, p)| (map.get(id).cloned().unwrap_or_else(|| id.clone()), p.clone())).collect();
    let mut paths = BTreeMap::new();
    for id in result.song_ids() {
        if let Some(p) = current.get(&id).or_else(|| renamed_known.get(&id)) {
            paths.insert(id, p.clone());
        }
    }
    SyncData { paths, ..result }
}

/// What to remember as "last synced" once [result] is on the server but not in this PC's library
/// yet: what went into the merge ([local]). The next sync then sees what the other devices added as
/// theirs. Remembering [result] too early made songs just added elsewhere look removed here, when
/// the library changed during the sync or the app was closed (see `SyncMerge.baseUntilApplied`).
pub fn base_until_applied(base: &SyncData, local: &SyncData, result: &SyncData) -> SyncData {
    let mut paths = base.paths.clone();
    paths.extend(local.paths.clone());
    paths.extend(result.paths.clone());
    SyncData { paths, ..local.clone() }
}

pub mod path_match {
    use std::collections::{HashMap, HashSet};
    pub fn key(path: &str) -> String {
        path.replace('\\', "/").trim().trim_matches('/').to_lowercase()
    }
    /// Old id → new id for songs whose id is gone from the server but whose path is there under another id.
    pub fn renames(known: &HashMap<String, String>, current: &HashMap<String, String>) -> HashMap<String, String> {
        let mut out = HashMap::new();
        if known.is_empty() || current.is_empty() {
            return out;
        }
        let mut by_key: HashMap<String, String> = HashMap::new();
        let mut shared: HashSet<String> = HashSet::new();
        for (id, path) in current {
            let k = key(path);
            if k.is_empty() {
                continue;
            }
            if by_key.insert(k.clone(), id.clone()).is_some() {
                shared.insert(k);
            }
        }
        for (id, path) in known {
            if current.contains_key(id) {
                continue;
            }
            let k = key(path);
            if k.is_empty() || shared.contains(&k) {
                continue;
            }
            if let Some(now) = by_key.get(&k) {
                if now != id {
                    out.insert(id.clone(), now.clone());
                }
            }
        }
        out
    }
}

impl SyncData {
    /// This document with songs renamed by [map] (old server id → new).
    pub fn renamed_songs(&self, map: &HashMap<String, String>) -> SyncData {
        if map.is_empty() {
            return self.clone();
        }
        let r = |id: &String| map.get(id).cloned().unwrap_or_else(|| id.clone());
        let rl = |list: &Vec<String>| distinct(list.iter().map(r));
        let rg = |groups: &Vec<SyncGroup>| groups.iter().map(|g| SyncGroup { songs: rl(&g.songs), ..g.clone() }).collect::<Vec<_>>();
        SyncData {
            favorites: rl(&self.favorites),
            groups: rg(&self.groups),
            playlists: self.playlists.iter().map(|p| SyncPlaylist { songs: rl(&p.songs), groups: rg(&p.groups), ..p.clone() }).collect(),
            plays: self.plays.iter().map(|p| SyncPlay { song: r(&p.song), ..p.clone() }).collect(),
            history: self.history.iter().map(|h| SyncHistoryEntry { song: r(&h.song), ..h.clone() }).collect(),
            paths: self.paths.iter().map(|(id, p)| (r(id), p.clone())).collect(),
            removed: self.removed.iter().map(|x| SyncRemoval { song: r(&x.song), ..x.clone() }).collect(),
            ..self.clone()
        }
    }

    /// Every song id this document mentions (plays not included, as in Kotlin).
    pub fn song_ids(&self) -> Vec<String> {
        let mut out = Vec::new();
        out.extend(self.favorites.iter().cloned());
        for g in &self.groups {
            out.extend(g.songs.iter().cloned());
        }
        for p in &self.playlists {
            out.extend(p.songs.iter().cloned());
            for g in &p.groups {
                out.extend(g.songs.iter().cloned());
            }
        }
        for h in &self.history {
            out.push(h.song.clone());
        }
        distinct(out)
    }
}
