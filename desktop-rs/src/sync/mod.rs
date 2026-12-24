//! Keeps favorites, playlists, links, plays and History the same as on the phones, through the
//! server (port of Sync.kt): one hidden playlist whose description is "IPS1:" + base64(raw
//! DEFLATE(JSON)), merged three ways against the state after the last sync. Songs are named by
//! server ids; a PC song uses its server copy's id (or stays on this PC only).
//!
//! The window's thread turns the library into the shared document and back ([convert]); the network
//! part runs on its own thread, with a copy a day ([days]) and the copy for Navidrome ([navidrome]).

mod convert;
mod days;
mod navidrome;

pub use convert::key;
pub use days::{history_day, history_days, restore};

use crate::app;
use crate::core::sync::{self as core_sync, sync_json, SyncData, SyncEnvelope};
use crate::debug_log;
use crate::model::now_ms;
use crate::runtime::{bg, bg_then, changed, notify};
use crate::store::{self, prefs};
use crate::subsonic::{self, Res, ServerConfig};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine};
use convert::{from_sync, to_sync, Names};
use std::cell::RefCell;
use std::collections::HashMap;
use std::io::{Read, Write};
use std::time::{Duration, Instant};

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
    prefs::set("syncEnabled", on);
    notify(changed::SYNC);
    if on {
        sync();
    }
}

pub fn change_copy_to_navidrome(on: bool) {
    with_mut(|s| s.copy_to_navidrome = on);
    prefs::set("copyToNavidrome", on);
    navidrome::start_over();
    notify(changed::SYNC);
    if on {
        sync();
    }
}

fn device_id() -> String {
    prefs::string("syncDevice").unwrap_or_else(|| {
        let id = uuid::Uuid::new_v4().to_string();
        prefs::set("syncDevice", id.as_str());
        id
    })
}

/// Forgets the last sync (another server or user, or disconnecting).
pub fn reset() {
    store::delete("sync_base.json");
    convert::forget_names();
    prefs::remove("syncLast");
    prefs::remove("syncError");
    with_mut(|s| {
        s.last_synced = 0;
        s.last_error = None;
        s.pending_restore = None;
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
    server: ServerConfig,
    mine: SyncData,
    /// The server's song ids → their files.
    paths: HashMap<String, String>,
    device: String,
    copy: bool,
}

pub fn sync() {
    let Some(server) = app::with(|a| a.server.clone().filter(|_| a.library_ready)) else { return };
    let (enabled, busy) = with(|s| (s.enabled, s.syncing));
    if !enabled {
        return;
    }
    if busy {
        with_mut(|s| s.again = true);
        return;
    }
    let (names, mine, paths, rev) = app::with(|a| {
        let names = Names::now(a, &a.state);
        let mine = to_sync(a, &a.state, &names);
        let paths = a.server_songs.iter().filter_map(|s| Some((s.id.clone(), s.server_path.clone()?))).collect();
        (names, mine, paths, a.state_rev)
    });
    let (copy, restore) = with_mut(|s| {
        s.syncing = true;
        s.again = false;
        (s.copy_to_navidrome, s.pending_restore.take())
    });
    notify(changed::SYNC);
    let started = Instant::now();
    let job = Job { server: server.clone(), mine, paths, device: device_id(), copy };
    bg_then(
        "sync",
        move || {
            let r = run(job, restore.as_ref());
            // Given back when it failed, so the next sync applies it: a restore is never lost to a
            // dropped connection.
            let back = restore.filter(|_| r.is_err());
            (r, back)
        },
        move |(r, back)| finish(r, back, server, &names, rev, started),
    );
}

fn run(job: Job, restore: Option<&Restore>) -> Res<SyncData> {
    let Job { server, mine, paths, device, copy } = &job;
    let base = read_base(server);
    let mut tries = 0;
    let result = loop {
        if tries == 3 {
            return Err("Another device kept syncing at the same time. Try again in a moment.".into());
        }
        tries += 1;
        let remote = subsonic::read_sync_data(server)?;
        let theirs = remote.as_ref().map(|(_, text)| decode(text)).transpose()?.unwrap_or_default();
        // Songs the server now knows by a new id are found again by their file path.
        let merged = core_sync::merge_keeping_paths(&base, mine, &theirs.data, paths);
        // Restoring from sync history: that day's playlist or favorites go into this sync.
        let result = restore.map(|f| f(&merged)).unwrap_or(merged);
        if remote.is_some() && result == theirs.data {
            break result;
        }
        let text = encode(&SyncEnvelope { format: 1, rev: theirs.rev + 1, writer: device.clone(), data: result.clone() });
        let written = (subsonic::write_sync_data(server, remote.as_ref().map(|(id, _)| id.as_str()), &text)?, text);
        let there = subsonic::read_sync_data(server)?;
        if there.as_ref() == Some(&written) {
            break result;
        }
        // Another device wrote at the same moment: merge again with theirs.
        let by_another = there.and_then(|(_, text)| decode(&text).ok()).is_some_and(|other| other.writer != *device);
        if !by_another {
            return Err("Your server didn't keep the sync data whole, so nothing was changed.".into());
        }
    };
    write_base(&core_sync::base_until_applied(&base, mine, &result), server);
    if restore.is_some() {
        debug_log::info("sync", "Restored from sync history");
    }
    if let Err(e) = days::save_today(server, &result, device) {
        debug_log::warn("sync", &format!("Couldn't save today's sync history copy ({e})"));
    }
    if *copy {
        if let Err(e) = navidrome::copy(server, &result) {
            debug_log::warn("sync", &format!("Couldn't copy favorites and playlists to Navidrome ({e})"));
        }
    }
    Ok(result)
}

fn finish(r: Res<SyncData>, back: Option<Restore>, server: ServerConfig, names: &Names, rev: u64, started: Instant) {
    if let Some(f) = back {
        debug_log::warn("sync", "The restore wasn't applied; it will be with the next sync");
        with_mut(|s| {
            s.pending_restore.get_or_insert(f);
        });
    }
    match r {
        Ok(data) => {
            apply(data, server, names, rev);
            let now = now_ms();
            prefs::set("syncLast", now);
            prefs::remove("syncError");
            with_mut(|s| {
                s.last_synced = now;
                s.last_error = None;
            });
            debug_log::info("sync", &format!("Synced with the server in {} ms", started.elapsed().as_millis()));
        }
        Err(e) => {
            prefs::set("syncError", e.as_str());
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

/// Puts the result in the library, unless that changed while syncing: then the next sync brings
/// both together.
fn apply(data: SyncData, server: ServerConfig, names: &Names, rev: u64) {
    if app::with(|a| a.state_rev != rev) {
        debug_log::info("sync", "The library changed during the sync; the next one brings both together");
        sync_soon(30_000);
        return;
    }
    let next = app::with(|a| from_sync(a, &data, &a.state, names));
    // "Last synced" only once the library with it is saved: otherwise songs just added on another
    // device would look removed here (see base_until_applied).
    if let Some((bytes, ticket)) = app::with_mut(|a| a.replace_from_sync(next)) {
        bg("save-synced", move || match store::write_in_order(&store::file("library.json"), &bytes, ticket) {
            Ok(_) => write_base(&data, &server),
            Err(e) => debug_log::warn("library", &format!("Couldn't save the library: {e}")),
        });
    }
}

// ---------------- The document ----------------

/// [prefix] + base64(raw DEFLATE([text])), as the other apps write it.
pub fn pack(prefix: &str, text: &str) -> String {
    let mut enc = flate2::write::DeflateEncoder::new(Vec::new(), flate2::Compression::best());
    let _ = enc.write_all(text.as_bytes());
    let bytes = enc.finish().unwrap_or_default();
    format!("{prefix}{}", BASE64.encode(bytes))
}

pub fn unpack(prefix: &str, text: &str) -> Option<String> {
    let body = text.strip_prefix(prefix)?.trim();
    let bytes = BASE64.decode(body).ok()?;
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

/// The sync data as of this PC's last sync; empty for a server that was never synced with.
pub fn read_base(c: &ServerConfig) -> SyncData {
    if prefs::string("syncBaseOwner").as_deref() != Some(c.owner().as_str()) {
        return SyncData::default();
    }
    std::fs::read_to_string(store::file("sync_base.json")).ok().and_then(|t| sync_json::decode_data(&t).ok()).unwrap_or_default()
}

fn write_base(d: &SyncData, c: &ServerConfig) {
    let _ = store::write_atomic(&store::file("sync_base.json"), sync_json::encode_data(d).as_bytes());
    prefs::set("syncBaseOwner", c.owner());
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
