//! Keeps favorites, playlists, links, plays and History the same as on the phones, through the
//! server (port of Sync.kt): one hidden playlist whose description is "IPS1:" + base64(raw
//! DEFLATE(JSON)), merged three ways against the state after the last sync. Songs are named by
//! server ids; a PC song uses its server copy's id (or stays on this PC only).
//!
//! The window's thread turns the library into the shared document and back; the network part
//! runs on its own thread.

use crate::app::{self, App};
use crate::core::sync::{self as core_sync, sync_json, SyncData, SyncEnvelope, SyncGroup, SyncHistoryEntry, SyncPlay, SyncPlaylist};
use crate::core::{mirror, sync_history};
use crate::debug_log;
use crate::model::*;
use crate::runtime::{bg_then, changed, notify};
use crate::store::{self, prefs};
use crate::subsonic::{self, Res, ServerConfig};
use base64::Engine;
use serde::{Deserialize, Serialize};
use std::cell::RefCell;
use std::collections::{BTreeSet, HashMap, HashSet};
use std::io::{Read, Write};
use std::time::Duration;

const PREFIX: &str = "IPS1:";

type Restore = Box<dyn Fn(&SyncData) -> SyncData + Send>;

pub struct SyncState {
    pub syncing: bool,
    pub last_synced: i64,
    pub last_error: Option<String>,
    pub enabled: bool,
    pub copy_to_navidrome: bool,
    pending: Option<slint::Timer>,
    pending_at: i64,
    pending_restore: Option<Restore>,
    again: bool,
}

thread_local! {
    static SYNC: RefCell<SyncState> = RefCell::new(SyncState {
        syncing: false,
        last_synced: prefs::long("syncLast", 0),
        last_error: prefs::string("syncError"),
        enabled: prefs::bool("syncEnabled", true),
        copy_to_navidrome: prefs::bool("copyToNavidrome", false),
        pending: None,
        pending_at: 0,
        pending_restore: None,
        again: false,
    });
}

pub fn with<R>(f: impl FnOnce(&SyncState) -> R) -> R {
    SYNC.with(|s| f(&s.borrow()))
}

fn with_mut<R>(f: impl FnOnce(&mut SyncState) -> R) -> R {
    SYNC.with(|s| f(&mut s.borrow_mut()))
}

pub fn change_enabled(on: bool) {
    with_mut(|s| s.enabled = on);
    prefs::set_bool("syncEnabled", on);
    notify(changed::SYNC);
    if on {
        sync();
    }
}

pub fn change_copy_to_navidrome(on: bool) {
    with_mut(|s| s.copy_to_navidrome = on);
    prefs::set_bool("copyToNavidrome", on);
    if let Some(mut st) = store::load::<CopyState>("navidrome_copy.json") {
        st.hash.clear();
        store::save(&st, "navidrome_copy.json");
    }
    notify(changed::SYNC);
    if on {
        sync();
    }
}

fn device_id() -> String {
    prefs::string("syncDevice").unwrap_or_else(|| {
        let id = uuid::Uuid::new_v4().to_string();
        prefs::set_string("syncDevice", Some(&id));
        id
    })
}

/// Forgets the last sync (another server or user, or disconnecting).
pub fn reset() {
    store::delete("sync_base.json");
    prefs::remove("syncLast");
    prefs::remove("syncError");
    with_mut(|s| {
        s.last_synced = 0;
        s.last_error = None;
    });
    notify(changed::SYNC);
}

/// Syncs a while after a change, so several quick edits go in one sync (half a minute for library
/// changes, 15 minutes when only plays and History changed). A sync already due sooner is kept.
/// Doesn't touch the app state (it's called while that is being changed).
pub fn sync_soon(after_ms: u64) {
    let due = now_ms() + after_ms as i64;
    with_mut(|s| {
        if s.pending.as_ref().map(|t| t.running()).unwrap_or(false) && s.pending_at <= due {
            return;
        }
        s.pending_at = due;
        let t = slint::Timer::default();
        t.start(slint::TimerMode::SingleShot, Duration::from_millis(after_ms), sync);
        s.pending = Some(t);
    });
}

/// What the network part needs, made on the window's thread.
struct Job {
    c: ServerConfig,
    mine: SyncData,
    current: HashMap<String, String>,
    device: String,
    copy: bool,
    restore: Option<Restore>,
}

pub fn sync() {
    let Some(c) = app::with(|a| a.server.clone()) else { return };
    let (enabled, busy) = with(|s| (s.enabled, s.syncing));
    if !enabled || !app::with(|a| a.library_ready) {
        return;
    }
    if busy {
        with_mut(|s| s.again = true);
        return;
    }
    let (mine, current, rev) = app::with(|a| {
        let current: HashMap<String, String> = a.server_songs.iter().filter_map(|s| s.server_path.clone().map(|p| (s.id.clone(), p))).collect();
        (to_sync(a, &a.state), current, a.state_rev)
    });
    let server = c.clone();
    let job = with_mut(|s| {
        s.syncing = true;
        s.again = false;
        Job { c, mine, current, device: device_id(), copy: s.copy_to_navidrome, restore: s.pending_restore.take() }
    });
    notify(changed::SYNC);
    let t0 = std::time::Instant::now();
    bg_then("sync", move || run(job), move |(r, back)| finish(r, back, server, rev, t0));
}

/// The sync, and the restore it was given back when it failed (so the next sync applies it: a
/// restore is never lost to a dropped connection).
fn run(mut job: Job) -> (Res<(SyncData, bool)>, Option<Restore>) {
    let restore = job.restore.take();
    let r = run_with(job, restore.as_deref());
    let back = if r.is_err() { restore } else { None };
    (r, back)
}

fn run_with(job: Job, restore: Option<&(dyn Fn(&SyncData) -> SyncData + Send)>) -> Res<(SyncData, bool)> {
    let Job { c, mine, current, device, copy, .. } = job;
    let restored = restore.is_some();
    let base = read_base(&c);
    let mut merged: Option<SyncData> = None;
    for _attempt in 0..3 {
        let remote = subsonic::read_sync_data(&c)?;
        let remote_env = match &remote {
            Some((_, text)) => decode(text)?,
            None => SyncEnvelope::default(),
        };
        // Songs the server now knows by a new id are found again by their file path.
        let merged0 = core_sync::merge_keeping_paths(&base, &mine, &remote_env.data, &current);
        // Restoring from sync history: that day's playlist or favorites go into this sync.
        let result = match restore {
            Some(f) => f(&merged0),
            None => merged0,
        };
        if remote.is_some() && result == remote_env.data {
            merged = Some(result);
            break;
        }
        let text = encode(&SyncEnvelope { format: 1, rev: remote_env.rev + 1, writer: device.clone(), data: result.clone() });
        let id = subsonic::write_sync_data(&c, remote.as_ref().map(|r| r.0.as_str()), &text)?;
        let check = subsonic::read_sync_data(&c)?;
        if let Some((cid, ctext)) = &check {
            if *cid == id && *ctext == text {
                merged = Some(result);
                break;
            }
        }
        let other = check.and_then(|(_, t)| decode(&t).ok());
        // Another device wrote at the same moment: merge again with theirs.
        if other.map(|o| o.writer == device).unwrap_or(true) {
            return Err("Your server didn't keep the sync data whole, so nothing was changed.".into());
        }
    }
    let result = merged.ok_or("Another device kept syncing at the same time. Try again in a moment.")?;
    write_base(&core_sync::base_until_applied(&base, &mine, &result), &c);
    if restored {
        debug_log::info("sync", "Restored from sync history");
    }
    if let Err(e) = save_daily_copy(&c, &result, &device) {
        debug_log::warn("sync", &format!("Couldn't save today's sync history copy ({e})"));
    }
    if copy {
        if let Err(e) = copy_to_server(&c, &result) {
            debug_log::warn("sync", &format!("Couldn't copy favorites and playlists to Navidrome ({e})"));
        }
    }
    Ok((result, restored))
}

fn finish(r: Res<(SyncData, bool)>, back: Option<Restore>, c: ServerConfig, rev: u64, t0: std::time::Instant) {
    if let Some(f) = back {
        debug_log::warn("sync", "The restore wasn't applied; it will be with the next sync");
        with_mut(|s| {
            if s.pending_restore.is_none() {
                s.pending_restore = Some(f);
            }
        });
    }
    match r {
        Ok((data, _)) => {
            // Changed here while syncing? Leave it; the next sync brings both together.
            let unchanged = app::with(|a| a.state_rev == rev);
            if unchanged {
                let next = app::with(|a| from_sync(a, &data, &a.state));
                // "Last synced" only once the library with it is saved: otherwise songs just added
                // on another device would look removed here (see base_until_applied).
                if let Some((bytes, ticket)) = app::with_mut(|a| a.replace_from_sync(next)) {
                    crate::runtime::bg("save-synced", move || match store::write_in_order(&store::file("library.json"), &bytes, ticket) {
                        Ok(_) => write_base(&data, &c),
                        Err(e) => debug_log::warn("library", &format!("Couldn't save the library: {e}")),
                    });
                }
            } else {
                debug_log::info("sync", "The library changed during the sync; the next one brings both together");
                sync_soon(30_000);
            }
            let now = now_ms();
            prefs::set_long("syncLast", now);
            prefs::remove("syncError");
            with_mut(|s| {
                s.last_synced = now;
                s.last_error = None;
            });
            debug_log::info("sync", &format!("Synced with the server in {} ms", t0.elapsed().as_millis()));
        }
        Err(e) => {
            prefs::set_string("syncError", Some(&e));
            debug_log::warn("sync", &e);
            with_mut(|s| s.last_error = Some(e));
        }
    }
    let again = with_mut(|s| {
        s.syncing = false;
        std::mem::take(&mut s.again)
    });
    notify(changed::SYNC);
    if again {
        sync_soon(2_000);
    }
}

// ---------------- Sync history (a copy each day, a week kept) ----------------

fn save_daily_copy(c: &ServerConfig, data: &SyncData, device: &str) -> Res<()> {
    let day = chrono::Local::now().format("%Y-%m-%d").to_string();
    let key = format!("syncHistoryDay|{}|{}", c.url, c.user);
    if prefs::string(&key).as_deref() == Some(day.as_str()) {
        return Ok(());
    }
    let mut existing = subsonic::playlists_named(c, sync_history::PREFIX)?;
    let name = sync_history::name_for(&day);
    if !existing.contains_key(&name) {
        subsonic::write_playlist_comment(c, None, &name, &encode(&SyncEnvelope { format: 1, rev: 0, writer: device.to_string(), data: data.clone() }))?;
        debug_log::info("sync", "Saved today's copy of the sync data (sync history)");
        existing.insert(name, String::new());
    }
    for id in sync_history::outdated(&existing) {
        if !id.is_empty() {
            let _ = subsonic::delete_playlist(c, &id);
        }
    }
    prefs::set_string(&key, Some(&day));
    Ok(())
}

/// The days in the sync history, newest first (playlist id, "yyyy-MM-dd"). Network: call off the window's thread.
pub fn history_days(c: &ServerConfig) -> Res<Vec<(String, String)>> {
    Ok(sync_history::days(&subsonic::playlists_named(c, sync_history::PREFIX)?))
}

pub fn history_day(c: &ServerConfig, playlist_id: &str) -> Res<SyncData> {
    Ok(decode(&subsonic::playlist_comment(c, playlist_id)?)?.data)
}

/// The sync data as of this PC's last sync, to compare a day with.
pub fn last_synced_data(c: &ServerConfig) -> SyncData {
    read_base(c)
}

/// Puts a playlist (or, with None, the favorite songs) from [then] back, in a sync now.
pub fn restore(then: SyncData, playlist_id: Option<String>) {
    let f: Restore = Box::new(move |now: &SyncData| match &playlist_id {
        None => sync_history::restore_favorites(now, &then),
        Some(id) => sync_history::restore_playlist(now, &then, id),
    });
    with_mut(|s| s.pending_restore = Some(f));
    sync();
}

// ---------------- Copy to Navidrome: favorites as stars, playlists as real playlists ----------------

/// What this PC last copied (per server and user), so it only unstars its own stars.
#[derive(Clone, Default, Serialize, Deserialize)]
#[serde(default)]
struct CopyState {
    owner: String,
    hash: String,
    songs: BTreeSet<String>,
    albums: BTreeSet<String>,
    written: HashMap<String, String>,
}

fn copy_to_server(c: &ServerConfig, data: &SyncData) -> Res<()> {
    let owner = format!("{}|{}", c.url, c.user);
    let state = store::load::<CopyState>("navidrome_copy.json").filter(|s| s.owner == owner).unwrap_or(CopyState { owner: owner.clone(), ..Default::default() });
    let hash = mirror::data_hash(data);
    if state.hash == hash {
        return Ok(());
    }
    let t0 = std::time::Instant::now();
    let (starred, starred_albums) = subsonic::starred(c)?;
    let last_songs: HashSet<String> = state.songs.iter().cloned().collect();
    let last_albums: HashSet<String> = state.albums.iter().cloned().collect();
    let plan = mirror::plan(data, &starred, &starred_albums, &last_songs, &last_albums, &subsonic::own_playlists(c)?, &state.written);
    if !plan.star.is_empty() || !plan.star_albums.is_empty() {
        subsonic::set_stars(c, &plan.star, &plan.star_albums, true)?;
    }
    if !plan.unstar.is_empty() || !plan.unstar_albums.is_empty() {
        subsonic::set_stars(c, &plan.unstar, &plan.unstar_albums, false)?;
    }
    let mut written = state.written.clone();
    for w in &plan.writes {
        subsonic::write_copied_playlist(c, w)?;
        written.insert(w.app_id.clone(), mirror::songs_hash(&w.songs));
    }
    for (id, name) in &plan.renames {
        subsonic::rename_playlist(c, id, name)?;
    }
    for id in &plan.deletes {
        let _ = subsonic::delete_playlist(c, id);
    }
    let ids: HashSet<&String> = data.playlists.iter().map(|p| &p.id).collect();
    written.retain(|k, _| ids.contains(k));
    store::save(
        &CopyState { owner, hash, songs: data.favorites.iter().cloned().collect(), albums: data.favorite_albums.iter().cloned().collect(), written },
        "navidrome_copy.json",
    );
    if !plan.is_empty() {
        debug_log::info(
            "sync",
            &format!(
                "Copied to Navidrome in {} ms: {} starred, {} unstarred, {} playlists written, {} removed",
                t0.elapsed().as_millis(),
                plan.star.len() + plan.star_albums.len(),
                plan.unstar.len() + plan.unstar_albums.len(),
                plan.writes.len(),
                plan.deletes.len()
            ),
        );
    }
    Ok(())
}

// ---------------- This PC's data ↔ the shared document ----------------

pub fn key(a: &App, id: &str) -> Option<String> {
    if !id.starts_with("file:") {
        return Some(id.to_string());
    }
    if let Some(k) = a.server_copy_of_local.get(id) {
        return Some(k.clone());
    }
    // A PC song that isn't here right now (its drive unplugged, its folder renamed) keeps the
    // server name it last had: otherwise the next sync would read it as taken out of every
    // playlist and pass that on to the other devices.
    if a.songs_by_id.contains_key(id) {
        None
    } else {
        KNOWN_KEYS.with(|k| k.borrow().get(id).cloned())
    }
}

thread_local! {
    /// Every PC song's server name seen so far (`sync_keys.json`).
    static KNOWN_KEYS: RefCell<HashMap<String, String>> =
        RefCell::new(store::load("sync_keys.json").unwrap_or_default());
}

/// Remembers the server names of the PC songs that have one now (saved when something is new).
fn remember_keys(a: &App) {
    let changed = KNOWN_KEYS.with(|k| {
        let mut k = k.borrow_mut();
        let mut changed = false;
        for (id, key) in &a.server_copy_of_local {
            if k.get(id) != Some(key) {
                k.insert(id.clone(), key.clone());
                changed = true;
            }
        }
        changed.then(|| k.clone())
    });
    if let Some(all) = changed {
        let ticket = store::ticket();
        crate::runtime::bg("save-sync-keys", move || store::save_in_order(&all, "sync_keys.json", ticket));
    }
}

fn keys(a: &App, ids: &[String]) -> Vec<String> {
    core_sync::distinct(ids.iter().filter_map(|id| key(a, id)))
}

fn sync_groups(a: &App, groups: &[LinkGroup]) -> Vec<SyncGroup> {
    groups
        .iter()
        .filter_map(|g| {
            let ks: Vec<String> = g.song_ids.iter().filter_map(|id| key(a, id)).collect();
            // A song not on the server: this PC only.
            (ks.len() == g.song_ids.len()).then(|| SyncGroup { id: g.id.clone(), songs: ks, color: g.color, name: g.name.clone() })
        })
        .collect()
}

/// An album's server id: for a PC album, the server album of one of its songs' copies.
fn album_key(a: &App, album_id: &str) -> Option<String> {
    if !album_id.starts_with("file-album:") {
        return Some(album_id.to_string());
    }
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

pub fn to_sync(a: &App, s: &LibraryState) -> SyncData {
    remember_keys(a);
    let mut fav_albums: Vec<String> = s.favorite_albums.iter().filter_map(|id| album_key(a, id)).collect();
    fav_albums.sort();
    fav_albums.dedup();
    SyncData {
        favorites: keys(a, &s.favorites),
        favorite_albums: fav_albums,
        favorite_artists: s.favorite_artists.iter().cloned().collect(),
        groups: core_sync::one_group_per_song(sync_groups(a, &s.groups)),
        playlists: s
            .playlists
            .iter()
            .map(|p| SyncPlaylist {
                id: p.id.clone(),
                name: p.name.clone(),
                summary: p.description.clone(),
                favorite: p.favorite,
                songs: keys(a, &p.song_ids),
                groups: core_sync::one_group_per_song(sync_groups(a, &p.groups)),
                art: p.art.clone(),
            })
            .collect(),
        plays: s.plays.iter().filter_map(|p| key(a, &p.song).map(|k| SyncPlay { song: k, start: p.start, length: p.length })).collect(),
        history: s.history.iter().filter(|h| h.at > s.history_cleared_at).filter_map(|h| key(a, &h.song).map(|k| SyncHistoryEntry { song: k, at: h.at })).collect(),
        history_cleared_at: s.history_cleared_at,
        paths: Default::default(),
        // Hand removals still out of their list (one added back again no longer counts).
        removed: a
            .removed
            .iter()
            .filter(|r| {
                let list = if r.list == core_sync::FAVORITES_LIST { Some(&s.favorites) } else { s.playlists.iter().find(|p| p.id == r.list).map(|p| &p.song_ids) };
                list.is_some_and(|l| !l.iter().any(|id| key(a, id).as_deref() == Some(r.song.as_str())))
            })
            .cloned()
            .collect(),
    }
}

pub fn from_sync(a: &App, d: &SyncData, before: &LibraryState) -> LibraryState {
    let ids = |keys: &[String]| core_sync::distinct(keys.iter().map(|k| a.canonical(k).to_string()));
    // Puts this PC's unsynced songs back where they were.
    let with_unsynced = |synced: Vec<String>, local: &[String]| {
        let mut out = synced;
        for (i, id) in local.iter().enumerate() {
            if key(a, id).is_none() && !out.contains(id) {
                let at = i.min(out.len());
                out.insert(at, id.clone());
            }
        }
        out
    };
    let groups = |synced: &[SyncGroup], local: &[LinkGroup]| {
        let kept_local: Vec<LinkGroup> = local.iter().filter(|g| g.song_ids.iter().any(|id| key(a, id).is_none())).cloned().collect();
        let taken: HashSet<String> = kept_local.iter().flat_map(|g| g.song_ids.iter().cloned()).collect();
        let mut out = kept_local;
        out.extend(
            synced
                .iter()
                .map(|g| LinkGroup { id: g.id.clone(), song_ids: ids(&g.songs).into_iter().filter(|x| !taken.contains(x)).collect(), color: g.color, name: g.name.clone() })
                .filter(|g| g.song_ids.len() >= 2),
        );
        out
    };
    let old: HashMap<&str, &Playlist> = before.playlists.iter().map(|p| (p.id.as_str(), p)).collect();
    let mut favorite_albums: BTreeSet<String> = d.favorite_albums.iter().map(|k| album_id(a, k)).collect();
    favorite_albums.extend(before.favorite_albums.iter().filter(|id| album_key(a, id).is_none()).cloned());
    let mut plays: Vec<PlayRecord> = d.plays.iter().map(|p| PlayRecord { song: a.canonical(&p.song).to_string(), start: p.start, length: p.length }).collect();
    plays.extend(before.plays.iter().filter(|p| key(a, &p.song).is_none()).cloned());
    plays.sort_by_key(|p| p.start);
    let mut history: Vec<HistoryEntry> = d.history.iter().map(|h| HistoryEntry { song: a.canonical(&h.song).to_string(), at: h.at }).collect();
    history.extend(before.history.iter().filter(|h| key(a, &h.song).is_none() && h.at > d.history_cleared_at).cloned());
    history.sort_by_key(|h| h.at);
    LibraryState {
        favorites: with_unsynced(ids(&d.favorites), &before.favorites),
        favorite_albums,
        favorite_artists: d.favorite_artists.iter().cloned().collect(),
        groups: groups(&d.groups, &before.groups),
        playlists: d
            .playlists
            .iter()
            .map(|sp| {
                let o = old.get(sp.id.as_str());
                Playlist {
                    id: sp.id.clone(),
                    name: sp.name.clone(),
                    description: sp.summary.clone(),
                    favorite: sp.favorite,
                    song_ids: with_unsynced(ids(&sp.songs), o.map(|p| p.song_ids.as_slice()).unwrap_or(&[])),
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

// ---------------- The document ----------------

/// [prefix] + base64(raw DEFLATE([text])), as the other apps write it.
pub fn pack(prefix: &str, text: &str) -> String {
    let mut enc = flate2::write::DeflateEncoder::new(Vec::new(), flate2::Compression::best());
    let _ = enc.write_all(text.as_bytes());
    let bytes = enc.finish().unwrap_or_default();
    format!("{prefix}{}", base64::engine::general_purpose::STANDARD.encode(bytes))
}

pub fn unpack(prefix: &str, text: &str) -> Option<String> {
    let body = text.strip_prefix(prefix)?.trim();
    let bytes = base64::engine::general_purpose::STANDARD.decode(body).ok()?;
    let mut out = String::new();
    flate2::read::DeflateDecoder::new(&bytes[..]).read_to_string(&mut out).ok()?;
    Some(out)
}

fn encode(env: &SyncEnvelope) -> String {
    pack(PREFIX, &sync_json::encode(env))
}

fn decode(text: &str) -> Res<SyncEnvelope> {
    if text.trim().is_empty() {
        return Ok(SyncEnvelope::default());
    }
    if !text.starts_with(PREFIX) {
        return Err("The sync data on the server is from a newer version of the app. Update the app.".into());
    }
    let json = unpack(PREFIX, text).ok_or("The sync data on the server couldn't be read.")?;
    sync_json::decode(&json)
}

// ---------------- The state after the last sync, per server and user ----------------

fn owner(c: &ServerConfig) -> String {
    format!("{}|{}", c.url, c.user)
}

fn read_base(c: &ServerConfig) -> SyncData {
    if prefs::string("syncBaseOwner").as_deref() != Some(owner(c).as_str()) {
        return SyncData::default();
    }
    std::fs::read_to_string(store::file("sync_base.json")).ok().and_then(|t| sync_json::decode_data(&t).ok()).unwrap_or_default()
}

fn write_base(d: &SyncData, c: &ServerConfig) {
    let _ = store::write_atomic(&store::file("sync_base.json"), sync_json::encode_data(d).as_bytes());
    prefs::set_string("syncBaseOwner", Some(&owner(c)));
}

#[cfg(test)]
mod tests {
    #[test]
    fn pack_round_trip() {
        let t = "{\"favorites\":[\"a\"]}";
        let p = super::pack("IPS1:", t);
        assert!(p.starts_with("IPS1:"));
        assert_eq!(super::unpack("IPS1:", &p).as_deref(), Some(t));
        assert_eq!(super::unpack("IPS1:", "nope"), None);
    }
}
