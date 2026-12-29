//! Offline mode, as on the Android phone (port of Offline.kt): only songs that can play right now
//! are shown and queued (songs in the PC's folders and downloads). On by hand (Server page), or by
//! itself while the server can't be reached (checked every minute).

use crate::model::Song;
use crate::runtime::{bg_then, changed, later, notify};
use crate::store::prefs;
use std::cell::Cell;

thread_local! {
    static MANUAL: Cell<bool> = Cell::new(prefs::bool("offline", false));
    static UNREACHABLE: Cell<bool> = const { Cell::new(false) };
    static MISSES: Cell<u32> = const { Cell::new(0) };
}

pub fn manual() -> bool {
    MANUAL.with(Cell::get)
}
pub fn unreachable() -> bool {
    UNREACHABLE.with(Cell::get)
}
pub fn active() -> bool {
    manual() || unreachable()
}

pub fn change_manual(on: bool) {
    MANUAL.with(|m| m.set(on));
    prefs::set("offline", on);
    crate::debug_log::info("network", if on { "Offline mode on" } else { "Offline mode off" });
    notify(changed::SERVER | changed::LIBRARY);
}

pub fn start() {
    fn round() {
        check();
        later(if unreachable() { 20_000 } else { 60_000 }, round);
    }
    later(5_000, round);
}

/// Pings the server; two misses in a row (or one while already offline) count as unreachable.
pub fn check() {
    let Some(c) = crate::app::with(|a| a.server.clone()) else {
        UNREACHABLE.with(|u| u.set(false));
        MISSES.with(|m| m.set(0));
        return;
    };
    bg_then("offline-check", move || crate::subsonic::call(&c, "ping", &[]).is_ok(), |ok| {
        let misses = MISSES.with(|m| {
            m.set(if ok { 0 } else { m.get() + 1 });
            m.get()
        });
        let was = unreachable();
        let now = misses >= 2 || (was && misses >= 1);
        if now != was {
            UNREACHABLE.with(|u| u.set(now));
            crate::debug_log::info("network", if now { "Server can't be reached: offline mode" } else { "Server reachable again" });
            notify(changed::SERVER | changed::LIBRARY);
        } else if misses == 1 {
            later(3_000, check); // a hiccup, or is it really gone?
        }
    });
}

/// Whether [s] can play now (always true when offline mode is off).
pub fn can_play(s: &Song) -> bool {
    !active() || s.is_local() || crate::downloads::is_downloaded(&s.id)
}

/// Offline, playlists show only the songs that can play now (their "Show only these").
pub fn only_playable() -> bool {
    prefs::bool("onlyPlayable", false)
}

pub fn change_only_playable(on: bool) {
    prefs::set("onlyPlayable", on);
    notify(changed::LIBRARY);
}

pub fn playable(songs: Vec<crate::model::SongRef>) -> Vec<crate::model::SongRef> {
    if !active() { songs } else { songs.into_iter().filter(|s| can_play(s)).collect() }
}
