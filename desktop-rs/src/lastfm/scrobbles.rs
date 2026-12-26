//! Scrobbles, now playing and love. A scrobble waits in a queue on disk until Last.fm has it.

use super::{post_as_user, update, with, Params, STATE};
use crate::core::scrobble_rules::{self as rules, Step};
use crate::debug_log;
use crate::json::{int, list};
use crate::model::Song;
use crate::runtime::bg;
use crate::store;
use serde::{Deserialize, Serialize};
use serde_json::Value;

const FILE: &str = "scrobble_queue.json";

#[derive(Clone, Serialize, Deserialize)]
pub(super) struct Pending {
    artist: String,
    track: String,
    album: String,
    duration: i64,
    timestamp: i64,
}

impl Pending {
    pub(super) fn load() -> Vec<Pending> {
        store::load(FILE).unwrap_or_default()
    }

    /// What Last.fm wants to know about it, as number [i] of a batch.
    fn params(&self, i: usize) -> Vec<(String, String)> {
        let mut p = vec![("artist", self.artist.clone()), ("track", self.track.clone()), ("timestamp", self.timestamp.to_string())];
        if !self.album.trim().is_empty() {
            p.push(("album", self.album.clone()));
        }
        if self.duration > 0 {
            p.push(("duration", self.duration.to_string()));
        }
        p.into_iter().map(|(k, v)| (format!("{k}[{i}]"), v)).collect()
    }
}

/// Tells Last.fm something about a song now; it's fine if that fails.
fn tell(method: &'static str, s: &Song, more: &[(&str, String)]) {
    let mut p = Params::from([("artist".into(), artist(s).to_string()), ("track".into(), s.title.clone())]);
    p.extend(more.iter().map(|(k, v)| (k.to_string(), v.clone())));
    bg("lastfm", move || {
        let _ = post_as_user(method, p);
    });
}

/// Who Last.fm gets: the artist, or the first of several on YouTube Music ("A, B" would be a made-up one there).
fn artist(s: &Song) -> &str {
    if s.is_youtube() { s.library_artist() } else { &s.artist }
}

fn wanted(s: &Song) -> bool {
    with(|st| st.signed_in()) && s.artist != "Unknown artist"
}

pub fn now_playing(s: &Song) {
    if wanted(s) {
        tell("track.updateNowPlaying", s, &[("album", s.album.clone()), ("duration", (s.duration as i64).to_string())]);
    }
}

pub fn love_if_wanted(s: &Song, loved: bool) {
    if with(|st| st.signed_in() && st.love_favorites) {
        tell(if loved { "track.love" } else { "track.unlove" }, s, &[]);
    }
}

pub fn scrobble(s: &Song, started_at: i64, length: f64) {
    if !wanted(s) {
        return;
    }
    let item = Pending { artist: artist(s).to_string(), track: s.title.clone(), album: s.album.clone(), duration: length as i64, timestamp: started_at };
    update(|st| {
        st.queue.push(item);
        store::save(&st.queue, FILE);
    });
    flush();
}

/// Whether there are scrobbles to send and nothing else is sending them: then it's the caller's
/// turn to ([flush_now]). Two at once would send the same ones and then drop the ones after them.
pub(super) fn start_flush() -> bool {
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
pub(super) fn flush_now() {
    // After a batch with a bad scrobble in it: this many are sent one at a time, to find it.
    let mut singles = 0usize;
    loop {
        let size = if singles > 0 { 1 } else { rules::BATCH };
        let batch: Vec<Pending> = with(|st| st.queue.iter().take(size).cloned().collect());
        if batch.is_empty() {
            break;
        }
        match post_as_user("track.scrobble", batch.iter().enumerate().flat_map(|(i, s)| s.params(i)).collect()) {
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
        store::save(&st.queue, FILE);
        if status.is_some() {
            st.status = status;
        }
    });
}

/// Logs the scrobbles Last.fm accepted but ignored (`scrobbles.scrobble[].ignoredMessage`).
fn log_ignored(answer: &Value, batch: &[Pending]) {
    for (item, s) in list(answer, "scrobbles/scrobble").into_iter().zip(batch) {
        let code = int(item, "ignoredMessage/code");
        if code != 0 {
            debug_log::warn("lastfm", &format!("Last.fm ignored \"{}\" by {}: {}", s.track, s.artist, rules::ignored_reason(code)));
        }
    }
}
