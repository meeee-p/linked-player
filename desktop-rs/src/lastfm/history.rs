//! The Last.fm listening history for Stats: brought in once, kept up to date, and shared with the
//! other devices through the server, so it's only imported once.

use super::scrobbles::{flush_now, start_flush};
use super::{get, params, update, with};
use crate::core::history_share::{self, HistoryItem, HistoryPart, PART_SIZE};
use crate::debug_log;
use crate::json::{at, int, list, some_text, text};
use crate::model::now_ms;
use crate::runtime::bg;
use crate::store::{self, prefs};
use crate::subsonic::{self, ServerConfig};
use crate::sync::{pack, unpack};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashSet};
use std::time::Duration;

const PACK: &str = "IPH1:";
const FILE: &str = "lastfm_history.json";
/// How many scrobbles of each part (from 1) this PC last had or put on the server.
const SHARED: &str = "lastfm_shared.json";
const DAY_MS: i64 = 24 * 60 * 60_000;

/// A Last.fm scrobble (seconds).
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Scrobble {
    pub time: i64,
    pub artist: String,
    pub title: String,
    pub album: String,
}

impl Scrobble {
    /// From Last.fm's list. The song playing right now has no date and isn't one yet.
    fn read(t: &Value) -> Option<Scrobble> {
        let time = Some(int(t, "date/uts")).filter(|time| *time > 0)?;
        let artist = some_text(t, "artist/#text").unwrap_or_else(|| text(t, "artist/name"));
        Some(Scrobble { time, artist, title: text(t, "name"), album: text(t, "album/#text") })
    }
}

/// Everything brought in so far, oldest first.
pub fn read_history() -> Vec<Scrobble> {
    store::load(FILE).unwrap_or_default()
}

/// The daily check: once imported, newer scrobbles come in by themselves once the last update is a day old.
pub fn refresh_if_due() {
    if with(|s| s.history_count > 0 && now_ms() - s.history_updated >= DAY_MS) {
        update_history();
    }
}

fn status(words: impl Into<String>) {
    update(|s| s.history_status = Some(words.into()));
}

/// Brings in scrobbles newer than the last import (all of them the first time).
pub fn update_history() {
    let Some(user) = with(|s| s.user.clone().filter(|_| s.signed_in() && !s.history_busy)) else { return };
    let server = crate::app::with(|a| a.server.clone());
    update(|s| {
        s.history_busy = true;
        s.history_status = Some("Starting…".into());
    });
    bg("lastfm-history", move || {
        let failed = import(&user, server.as_ref()).err();
        if let Some(e) = &failed {
            debug_log::warn("lastfm", &format!("History import failed ({e})"));
        }
        update(|s| {
            s.history_busy = false;
            s.history_status = failed.map(|_| "Couldn't reach Last.fm. Check your connection.".into());
        });
    });
}

fn import(user: &str, server: Option<&ServerConfig>) -> Result<(), String> {
    if start_flush() {
        flush_now();
    }
    if prefs::string("lastfmHistoryUser").as_deref() != Some(user) {
        store::delete(FILE);
        store::delete(SHARED);
        prefs::set("lastfmHistoryUser", user);
    }
    let mut all = read_history();
    if let Some(c) = server.filter(|_| all.is_empty()) {
        status("Getting your history from your server…");
        all = fetch_shared(c, user);
    }
    let newest = all.last().map(|s| s.time).unwrap_or(0);
    all.extend(fetch_after(user, newest)?);
    store::save(&all, FILE);
    let (count, now) = (all.len() as i64, now_ms());
    prefs::set("lastfmHistoryCount", count);
    prefs::set("lastfmHistoryUpdated", now);
    update(|s| {
        s.history_count = count;
        s.history_updated = now;
        s.history_version += 1;
    });
    if let Some(c) = server {
        status("Saving it on your server for your other devices…");
        share(c, user, &all);
    }
    Ok(())
}

// ---------------- From Last.fm ----------------

/// The scrobbles after [newest] (seconds), oldest first, 4 pages at a time.
fn fetch_after(user: &str, newest: i64) -> Result<Vec<Scrobble>, String> {
    let (from, to) = (newest + 1, now_ms() / 1000);
    let page = |n: usize| page(user, from, to, n);
    let (pages, mut found) = page(1)?;
    let rest: Vec<usize> = (2..=pages).collect();
    for four in rest.chunks(4) {
        let results: Vec<_> = std::thread::scope(|scope| {
            let running: Vec<_> = four.iter().map(|&n| scope.spawn(move || page(n))).collect();
            running.into_iter().map(|t| t.join().unwrap_or_else(|_| Err("failed".into()))).collect()
        });
        for r in results {
            found.extend(r?.1);
        }
        status(format!("Importing… {}%", four[four.len() - 1] * 100 / pages));
    }
    let mut seen = HashSet::new();
    found.retain(|s| s.time > newest && seen.insert(s.time));
    found.sort_by_key(|s| s.time);
    Ok(found)
}

/// One page of the history (tried three times), and how many pages there are.
fn page(user: &str, from: i64, to: i64, page: usize) -> Result<(usize, Vec<Scrobble>), String> {
    let mut p = params(&[("user", user), ("limit", "200"), ("to", &to.to_string()), ("page", &page.to_string())]);
    if from > 1 {
        p.insert("from".into(), from.to_string());
    }
    let mut tries = 0;
    loop {
        match get("user.getrecenttracks", p.clone()) {
            Ok(v) => {
                let recent = at(&v, "recenttracks");
                let pages = int(recent, "@attr/totalPages").max(1) as usize;
                return Ok((pages, list(recent, "track").into_iter().filter_map(Scrobble::read).collect()));
            }
            Err(e) if tries == 2 => return Err(e),
            Err(_) => {
                tries += 1;
                std::thread::sleep(Duration::from_millis(1500 * tries));
            }
        }
    }
}

// ---------------- Through the server ----------------

type Shared = BTreeMap<String, usize>;

/// Takes the history parts from the server (same Last.fm account) and saves them here.
fn fetch_shared(c: &ServerConfig, user: &str) -> Vec<Scrobble> {
    let named = subsonic::playlists_named(c, history_share::PREFIX).unwrap_or_default();
    let mut parts: Vec<(usize, String)> = named.into_iter().filter_map(|(name, id)| Some((history_share::part_of(&name)?, id))).collect();
    parts.sort();
    let mut by_time = BTreeMap::new();
    for (i, (_, id)) in parts.iter().enumerate() {
        status(format!("Getting your history from your server… {}%", i * 100 / parts.len()));
        let part = subsonic::playlist_comment(c, id).ok().and_then(|text| unpack(PACK, &text)).and_then(|json| history_share::decode(&json).ok());
        let Some(part) = part.filter(|p| p.user.eq_ignore_ascii_case(user)) else { continue };
        by_time.extend(part.items.into_iter().map(|i| (i.time, Scrobble { time: i.time, artist: i.artist, title: i.title, album: i.album })));
    }
    let all: Vec<Scrobble> = by_time.into_values().collect();
    if !all.is_empty() {
        store::save(&all, FILE);
        let shared: Shared = (1..).map(|n: usize| n.to_string()).zip(all.chunks(PART_SIZE).map(<[_]>::len)).collect();
        store::save(&shared, SHARED);
    }
    all
}

/// Puts the parts this PC has more of than it last put there (normally just the newest) on the server.
fn share(c: &ServerConfig, user: &str, all: &[Scrobble]) {
    let mut shared: Shared = store::load(SHARED).unwrap_or_default();
    let grown: Vec<(usize, &[Scrobble])> = (1..).zip(all.chunks(PART_SIZE)).filter(|(n, part)| shared.get(&n.to_string()).is_none_or(|had| *had < part.len())).collect();
    if grown.is_empty() {
        return;
    }
    let Ok(existing) = subsonic::playlists_named(c, history_share::PREFIX) else { return };
    for (n, part) in grown {
        let items = part.iter().map(|s| HistoryItem { time: s.time, artist: s.artist.clone(), title: s.title.clone(), album: s.album.clone() }).collect();
        let text = pack(PACK, &history_share::encode(&HistoryPart { user: user.into(), part: n as i32, items }));
        let name = history_share::name_for(n);
        if subsonic::write_playlist_comment(c, existing.get(&name).map(String::as_str), &name, &text).is_err() {
            return;
        }
        shared.insert(n.to_string(), part.len());
        store::save(&shared, SHARED);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_scrobbles() {
        let json = serde_json::json!([
            { "name": "Now", "artist": { "#text": "A" }, "@attr": { "nowplaying": "true" } },
            { "name": "Then", "artist": { "#text": "A" }, "album": { "#text": "B" }, "date": { "uts": "1700000000" } },
            { "name": "Loved", "artist": { "name": "C" }, "date": { "uts": "1700000100" } },
        ]);
        let read: Vec<_> = json.as_array().unwrap().iter().filter_map(Scrobble::read).map(|s| (s.time, s.artist, s.title, s.album)).collect();
        let row = |time, a: &str, t: &str, b: &str| (time, a.to_string(), t.to_string(), b.to_string());
        assert_eq!(read, [row(1_700_000_000, "A", "Then", "B"), row(1_700_000_100, "C", "Loved", "")]);
    }
}
