//! Last.fm (port of LastFm.kt): sign-in in the browser, scrobbling with a queue that waits while
//! offline, now playing, love, and the listening history for Stats (shared with the other devices
//! through the server, so it's only imported once). All requests run off the window's thread.

use crate::build_info::{LASTFM_API_KEY as KEY, LASTFM_API_SECRET as SECRET};
use crate::core::history_share::{self, HistoryItem, HistoryPart};
use crate::debug_log;
use crate::http::{agent, enc};
use crate::model::{now_ms, Song};
use crate::runtime::{bg, changed, notify, ui};
use crate::store::{self, prefs};
use crate::subsonic::{self, ServerConfig};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::{LazyLock, Mutex};
use std::time::Duration;

const API: &str = "https://ws.audioscrobbler.com/2.0/";
const PACK: &str = "IPH1:";

/// A Last.fm scrobble (seconds).
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Scrobble {
    pub time: i64,
    pub artist: String,
    pub title: String,
    pub album: String,
}

#[derive(Clone, Serialize, Deserialize)]
struct Pending {
    artist: String,
    track: String,
    album: String,
    duration: i64,
    timestamp: i64,
}

pub struct LastFmState {
    pub user: Option<String>,
    session: Option<String>,
    pub busy: bool,
    pub status: Option<String>,
    pub love_favorites: bool,
    queue: Vec<Pending>,
    flushing: bool,
    pub history_count: i64,
    pub history_updated: i64,
    pub history_busy: bool,
    pub history_status: Option<String>,
    pub history_version: u64,
}

impl LastFmState {
    pub fn signed_in(&self) -> bool {
        is_configured() && self.session.is_some() && self.user.is_some()
    }
    pub fn pending_count(&self) -> usize {
        self.queue.len()
    }
}

static STATE: LazyLock<Mutex<LastFmState>> = LazyLock::new(|| {
    Mutex::new(LastFmState {
        user: prefs::string("lastfmUser"),
        session: prefs::string("lastfmSession"),
        busy: false,
        status: None,
        love_favorites: prefs::bool("lastfmLove", true),
        queue: store::load("scrobble_queue.json").unwrap_or_default(),
        flushing: false,
        history_count: prefs::long("lastfmHistoryCount", 0),
        history_updated: prefs::long("lastfmHistoryUpdated", 0),
        history_busy: false,
        history_status: None,
        history_version: 0,
    })
});

pub fn is_configured() -> bool {
    !KEY.is_empty() && !SECRET.is_empty()
}

pub fn with<R>(f: impl FnOnce(&LastFmState) -> R) -> R {
    f(&STATE.lock().unwrap())
}

/// Changes the state, then refreshes the screens (from any thread).
fn update(f: impl FnOnce(&mut LastFmState)) {
    f(&mut STATE.lock().unwrap());
    ui(|| notify(changed::LASTFM));
}

pub fn change_love_favorites(on: bool) {
    update(|s| s.love_favorites = on);
    prefs::set_bool("lastfmLove", on);
}

// ---------------- Requests ----------------

fn sign(p: &BTreeMap<String, String>) -> String {
    let mut s: String = p.iter().map(|(k, v)| format!("{k}{v}")).collect();
    s.push_str(SECRET);
    subsonic::md5_hex(&s)
}

/// Last.fm's answer, or its error: (Last.fm error code, words); code 0 = no answer (offline).
fn read_coded(res: Result<ureq::http::Response<ureq::Body>, ureq::Error>) -> Result<Value, (i64, String)> {
    let mut res = res.map_err(|_| (0, "Couldn't reach Last.fm.".to_string()))?;
    let body = res.body_mut().with_config().limit(32 * 1024 * 1024).read_to_vec().map_err(|_| (0, "Couldn't reach Last.fm.".to_string()))?;
    let json: Value = serde_json::from_slice(&body).map_err(|_| (0, "Last.fm sent something unexpected.".to_string()))?;
    let code = subsonic::i(&json, "error");
    if code != 0 {
        if code == 9 {
            sign_out();
        }
        let m = subsonic::s(&json, "message");
        return Err((code, if m.is_empty() { format!("Last.fm error {code}") } else { m }));
    }
    Ok(json)
}

fn read(res: Result<ureq::http::Response<ureq::Body>, ureq::Error>) -> Result<Value, String> {
    read_coded(res).map_err(|(_, m)| m)
}

fn post(method: &str, params: &[(&str, String)], with_session: bool) -> Result<Value, String> {
    post_coded(method, params, with_session).map_err(|(_, m)| m)
}

fn post_coded(method: &str, params: &[(&str, String)], with_session: bool) -> Result<Value, (i64, String)> {
    let mut p: BTreeMap<String, String> = params.iter().map(|(k, v)| (k.to_string(), v.clone())).collect();
    p.insert("method".into(), method.into());
    p.insert("api_key".into(), KEY.into());
    if with_session {
        let sk = STATE.lock().unwrap().session.clone().ok_or((9, "Not signed in to Last.fm.".to_string()))?;
        p.insert("sk".into(), sk);
    }
    let sig = sign(&p);
    p.insert("api_sig".into(), sig);
    p.insert("format".into(), "json".into());
    let body: Vec<String> = p.iter().map(|(k, v)| format!("{}={}", enc(k), enc(v))).collect();
    read_coded(agent().post(API).header("Content-Type", "application/x-www-form-urlencoded").send(body.join("&")))
}

fn get(method: &str, params: &[(&str, String)]) -> Result<Value, String> {
    let mut q = format!("method={}&api_key={}&format=json", enc(method), enc(KEY));
    for (k, v) in params {
        q.push_str(&format!("&{}={}", enc(k), enc(v)));
    }
    read(agent().get(&format!("{API}?{q}")).call())
}

// ---------------- Signing in ----------------

/// Opens Last.fm's page in the browser, then waits until access is allowed there.
pub fn sign_in() {
    if !is_configured() {
        update(|s| s.status = Some("This build has no Last.fm key.".into()));
        return;
    }
    {
        let mut s = STATE.lock().unwrap();
        if s.busy {
            return;
        }
        s.busy = true;
        s.status = Some("Allow access in your browser…".into());
    }
    ui(|| notify(changed::LASTFM));
    bg("lastfm-signin", || {
        let result = (|| -> Result<Option<(String, String)>, String> {
            let token = subsonic::s(&get("auth.getToken", &[])?, "token");
            if token.is_empty() {
                return Err("Last.fm didn't answer.".into());
            }
            let _ = open::that(format!("https://www.last.fm/api/auth/?api_key={KEY}&token={token}"));
            for _ in 0..90 {
                std::thread::sleep(Duration::from_secs(2));
                if let Ok(v) = post("auth.getSession", &[("token", token.clone())], false) {
                    if let Some(s) = v.get("session") {
                        let key = subsonic::s(s, "key");
                        if !key.is_empty() {
                            return Ok(Some((key, subsonic::s(s, "name"))));
                        }
                    }
                }
            }
            Ok(None)
        })();
        match result {
            Ok(Some((sk, name))) => {
                prefs::set_string("lastfmSession", Some(&sk));
                prefs::set_string("lastfmUser", Some(&name));
                update(|s| {
                    s.session = Some(sk);
                    s.status = Some(format!("Signed in as {name}."));
                    s.user = Some(name);
                    s.busy = false;
                });
                flush();
            }
            Ok(None) => update(|s| {
                s.status = Some("Sign-in timed out. Try again.".into());
                s.busy = false;
            }),
            Err(e) => update(|s| {
                s.status = Some(e);
                s.busy = false;
            }),
        }
    });
}

pub fn sign_out() {
    prefs::remove("lastfmSession");
    prefs::remove("lastfmUser");
    update(|s| {
        s.session = None;
        s.user = None;
    });
}

// ---------------- Scrobbling ----------------

pub fn now_playing(s: &Song) {
    if !with(|st| st.signed_in()) || s.artist == "Unknown artist" {
        return;
    }
    let p = vec![("artist", s.artist.clone()), ("track", s.title.clone()), ("album", s.album.clone()), ("duration", (s.duration as i64).to_string())];
    bg("lastfm", move || {
        let _ = post("track.updateNowPlaying", &p, true);
    });
}

pub fn scrobble(s: &Song, started_at: i64, length: f64) {
    if !with(|st| st.signed_in()) || s.artist == "Unknown artist" {
        return;
    }
    let item = Pending { artist: s.artist.clone(), track: s.title.clone(), album: s.album.clone(), duration: length as i64, timestamp: started_at };
    {
        let mut st = STATE.lock().unwrap();
        st.queue.push(item);
        store::save(&st.queue, "scrobble_queue.json");
    }
    notify(changed::LASTFM);
    flush();
}

/// Whether there are scrobbles to send and nothing else is sending them: then it's the caller's
/// turn to ([flush_now]). Two at once would send the same ones and then drop the ones after them.
fn start_flush() -> bool {
    let mut st = STATE.lock().unwrap();
    if !st.signed_in() || st.flushing || st.queue.is_empty() {
        return false;
    }
    st.flushing = true;
    true
}

/// Sends waiting scrobbles, 50 at a time, on a background thread; when offline, they wait.
pub fn flush() {
    if start_flush() {
        bg("lastfm-scrobble", flush_now);
    }
}

/// Sends the queue in batches; what happens on an error is the shared rule (`core::scrobble_rules`).
fn flush_now() {
    use crate::core::scrobble_rules::{self as rules, Step};
    // After a batch with a bad scrobble in it: this many are sent one at a time, to find it.
    let mut singles = 0usize;
    loop {
        let size = if singles > 0 { 1 } else { rules::BATCH };
        let batch: Vec<Pending> = STATE.lock().unwrap().queue.iter().take(size).cloned().collect();
        if batch.is_empty() {
            break;
        }
        let mut p: Vec<(String, String)> = Vec::new();
        for (i, s) in batch.iter().enumerate() {
            p.push((format!("artist[{i}]"), s.artist.clone()));
            p.push((format!("track[{i}]"), s.track.clone()));
            p.push((format!("timestamp[{i}]"), s.timestamp.to_string()));
            if !s.album.trim().is_empty() {
                p.push((format!("album[{i}]"), s.album.clone()));
            }
            if s.duration > 0 {
                p.push((format!("duration[{i}]"), s.duration.to_string()));
            }
        }
        let params: Vec<(&str, String)> = p.iter().map(|(k, v)| (k.as_str(), v.clone())).collect();
        match post_coded("track.scrobble", &params, true) {
            Ok(answer) => {
                log_ignored(&answer, &batch);
                debug_log::info("lastfm", &format!("Sent {} scrobbles", batch.len()));
                drop_first(batch.len(), None);
            }
            Err((0, e)) => {
                debug_log::info("lastfm", &format!("Scrobbles wait: {e}"));
                break;
            }
            Err((code, e)) => {
                debug_log::warn("lastfm", &format!("Scrobbling failed (Last.fm error {code}: {e})"));
                match rules::step(code, batch.len()) {
                    Step::Wait | Step::SignOut => {
                        update(|s| s.status = Some(rules::message(code)));
                        break;
                    }
                    Step::OneByOne => {
                        singles = batch.len();
                        continue;
                    }
                    Step::Drop => {
                        let s = &batch[0];
                        debug_log::warn("lastfm", &format!("Dropped the scrobble of \"{}\" by {} (Last.fm error {code})", s.track, s.artist));
                        drop_first(1, Some(rules::message(code)));
                    }
                }
            }
        }
        singles = singles.saturating_sub(1);
    }
    STATE.lock().unwrap().flushing = false;
}

fn drop_first(n: usize, status: Option<String>) {
    update(|st| {
        let n = n.min(st.queue.len());
        st.queue.drain(..n);
        store::save(&st.queue, "scrobble_queue.json");
        if status.is_some() {
            st.status = status;
        }
    });
}

/// Logs the scrobbles Last.fm accepted but ignored (`scrobbles.scrobble[].ignoredMessage`).
fn log_ignored(answer: &Value, batch: &[Pending]) {
    let list = &answer["scrobbles"]["scrobble"];
    let items: Vec<&Value> = match list {
        Value::Array(a) => a.iter().collect(),
        Value::Object(_) => vec![list],
        _ => return,
    };
    for (i, item) in items.iter().enumerate() {
        let code = subsonic::i(&item["ignoredMessage"], "code");
        if code != 0 {
            if let Some(s) = batch.get(i) {
                debug_log::warn("lastfm", &format!("Last.fm ignored \"{}\" by {}: {}", s.track, s.artist, crate::core::scrobble_rules::ignored_reason(code)));
            }
        }
    }
}

pub fn love_if_wanted(s: &Song, loved: bool) {
    if !with(|st| st.signed_in() && st.love_favorites) {
        return;
    }
    let p = vec![("artist", s.artist.clone()), ("track", s.title.clone())];
    bg("lastfm", move || {
        let _ = post(if loved { "track.love" } else { "track.unlove" }, &p, true);
    });
}

// ---------------- The listening history (for Stats) ----------------

pub fn read_history() -> Vec<Scrobble> {
    store::load("lastfm_history.json").unwrap_or_default()
}

fn history_page(params: &[(&str, String)], page: usize) -> Result<(usize, Vec<Scrobble>), String> {
    let mut last = "Last.fm didn't answer.".to_string();
    for attempt in 0..3 {
        let mut p = params.to_vec();
        p.push(("page", page.to_string()));
        match get("user.getrecenttracks", &p) {
            Ok(v) => {
                let Some(recent) = v.get("recenttracks") else { return Ok((0, vec![])) };
                let pages = recent.get("@attr").map(|a| subsonic::i(a, "totalPages")).unwrap_or(1).max(0) as usize;
                let items = subsonic::arr(recent.get("track"))
                    .into_iter()
                    .filter_map(|t| {
                        let uts = t.get("date").map(|d| subsonic::i(d, "uts")).filter(|u| *u > 0)?;
                        let artist = t.get("artist").map(|a| {
                            let x = subsonic::s(a, "#text");
                            if x.is_empty() { subsonic::s(a, "name") } else { x }
                        });
                        Some(Scrobble { time: uts, artist: artist.unwrap_or_default(), title: subsonic::s(t, "name"), album: t.get("album").map(|a| subsonic::s(a, "#text")).unwrap_or_default() })
                    })
                    .collect();
                return Ok((pages.max(1), items));
            }
            Err(e) => {
                last = e;
                std::thread::sleep(Duration::from_millis(1500 * (attempt + 1)));
            }
        }
    }
    Err(last)
}

/// The daily check: once imported, newer scrobbles come in by themselves once the last update is a day old.
pub fn refresh_if_due() {
    let due = with(|s| s.signed_in() && s.history_count > 0 && now_ms() - s.history_updated >= 24 * 60 * 60_000);
    if due {
        update_history();
    }
}

fn status(text: Option<String>) {
    update(|s| s.history_status = text);
}

/// Brings in scrobbles newer than the last import (all of them the first time): 4 pages at a time.
pub fn update_history() {
    let Some(u) = with(|s| if s.signed_in() && !s.history_busy { s.user.clone() } else { None }) else { return };
    let server = crate::app::with(|a| a.server.clone());
    update(|s| {
        s.history_busy = true;
        s.history_status = Some("Starting…".into());
    });
    bg("lastfm-history", move || {
        let r = import(&u, server.as_ref());
        if let Err(e) = &r {
            debug_log::warn("lastfm", &format!("History import failed ({e})"));
        }
        update(|s| {
            s.history_busy = false;
            s.history_status = r.err().map(|_| "Couldn't reach Last.fm. Check your connection.".into());
        });
    });
}

fn import(u: &str, server: Option<&ServerConfig>) -> Result<(), String> {
    if start_flush() {
        flush_now();
    }
    if prefs::string("lastfmHistoryUser").as_deref() != Some(u) {
        store::delete("lastfm_history.json");
        store::delete("lastfm_shared.json");
        prefs::set_string("lastfmHistoryUser", Some(u));
    }
    let mut all = read_history();
    if all.is_empty() {
        if let Some(c) = server {
            status(Some("Getting your history from your server…".into()));
            all = fetch_shared(c, u);
        }
    }
    let newest = all.last().map(|s| s.time).unwrap_or(0);
    let mut params = vec![("user", u.to_string()), ("limit", "200".to_string()), ("to", (now_ms() / 1000).to_string())];
    if newest > 0 {
        params.push(("from", (newest + 1).to_string()));
    }
    let (pages, first) = history_page(&params, 1)?;
    let mut by_page: HashMap<usize, Vec<Scrobble>> = HashMap::new();
    by_page.insert(1, first);
    let rest: Vec<usize> = (2..=pages).collect();
    let mut done = 1;
    for chunk in rest.chunks(4) {
        let results: Vec<Result<(usize, Vec<Scrobble>), String>> = std::thread::scope(|scope| {
            let handles: Vec<_> = chunk.iter().map(|&n| scope.spawn({ let params = &params; move || history_page(params, n).map(|r| (n, r.1)) })).collect();
            handles.into_iter().map(|h| h.join().unwrap_or_else(|_| Err("failed".into()))).collect()
        });
        for r in results {
            let (n, items) = r?;
            by_page.insert(n, items);
        }
        done += chunk.len();
        status(Some(format!("Importing… {}%", done * 100 / pages)));
    }
    let mut seen: HashSet<i64> = all.iter().map(|s| s.time).collect();
    let mut fresh: Vec<Scrobble> = (1..=pages).flat_map(|p| by_page.remove(&p).unwrap_or_default()).filter(|s| s.time > newest && seen.insert(s.time)).collect();
    fresh.sort_by_key(|s| s.time);
    all.extend(fresh);
    store::save(&all, "lastfm_history.json");
    let count = all.len() as i64;
    let now = now_ms();
    prefs::set_long("lastfmHistoryCount", count);
    prefs::set_long("lastfmHistoryUpdated", now);
    update(|s| {
        s.history_count = count;
        s.history_updated = now;
        s.history_version += 1;
    });
    if let Some(c) = server {
        status(Some("Saving it on your server for your other devices…".into()));
        share(c, u, &all);
    }
    status(None);
    Ok(())
}

/// Takes the history parts from the server (same Last.fm account) and saves them here.
fn fetch_shared(c: &ServerConfig, u: &str) -> Vec<Scrobble> {
    let Ok(named) = subsonic::playlists_named(c, history_share::PREFIX) else { return vec![] };
    let mut parts: Vec<(usize, String)> = named.into_iter().filter_map(|(name, id)| history_share::part_of(&name).map(|n| (n, id))).collect();
    parts.sort();
    if parts.is_empty() {
        return vec![];
    }
    let mut by_time: BTreeMap<i64, Scrobble> = BTreeMap::new();
    for (i, (_, id)) in parts.iter().enumerate() {
        status(Some(format!("Getting your history from your server… {}%", i * 100 / parts.len())));
        let Ok(text) = subsonic::playlist_comment(c, id) else { continue };
        let Some(json) = crate::sync::unpack(PACK, &text) else { continue };
        let Ok(part) = history_share::decode(&json) else { continue };
        if !part.user.eq_ignore_ascii_case(u) {
            continue;
        }
        for item in part.items {
            by_time.insert(item.time, Scrobble { time: item.time, artist: item.artist, title: item.title, album: item.album });
        }
    }
    let all: Vec<Scrobble> = by_time.into_values().collect();
    if !all.is_empty() {
        store::save(&all, "lastfm_history.json");
        let shared: BTreeMap<String, usize> = all.chunks(history_share::PART_SIZE).enumerate().map(|(i, p)| ((i + 1).to_string(), p.len())).collect();
        store::save(&shared, "lastfm_shared.json");
    }
    all
}

/// Puts the parts this PC has more of than it last put there (normally just the newest) on the server.
fn share(c: &ServerConfig, u: &str, all: &[Scrobble]) {
    let mut shared: BTreeMap<String, usize> = store::load("lastfm_shared.json").unwrap_or_default();
    let size = history_share::PART_SIZE;
    let changed: Vec<usize> = (0..all.len()).step_by(size).map(|i| i / size + 1).filter(|part| shared.get(&part.to_string()).copied().unwrap_or(0) < size.min(all.len() - (part - 1) * size)).collect();
    if changed.is_empty() {
        return;
    }
    let Ok(existing) = subsonic::playlists_named(c, history_share::PREFIX) else { return };
    for part in changed {
        let slice = &all[(part - 1) * size..all.len().min(part * size)];
        let hp = HistoryPart {
            user: u.to_string(),
            part: part as i32,
            items: slice.iter().map(|s| HistoryItem { time: s.time, artist: s.artist.clone(), title: s.title.clone(), album: s.album.clone() }).collect(),
        };
        let text = crate::sync::pack(PACK, &history_share::encode(&hp));
        let name = history_share::name_for(part);
        if subsonic::write_playlist_comment(c, existing.get(&name).map(String::as_str), &name, &text).is_err() {
            return;
        }
        shared.insert(part.to_string(), slice.len());
        store::save(&shared, "lastfm_shared.json");
    }
}
