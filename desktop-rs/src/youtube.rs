//! YouTube Music, through the helper on the owner's server (tools/youtube-helper): a trial, off until
//! it's turned on (Server → YouTube Music). Its songs can be searched and played, and nothing else:
//! they stay out of everything that syncs (favorites, playlists, links, plays, History), because the
//! other devices don't know them. `App`'s edits leave them out too, whoever asks.

use crate::debug_log;
use crate::http::{agent, enc, BODY_LIMIT};
use crate::model::{Song, SongRef};
use crate::runtime::{bg_then, changed, later, notify};
use crate::store::prefs;
use serde::de::DeserializeOwned;
use serde::Deserialize;
use std::cell::RefCell;
use std::sync::Arc;
use std::time::Instant;

/// A song's id: this, then YouTube's own id.
const PREFIX: &str = "youtube:";
const ON: &str = "youtubeOn";
const HELPER: &str = "youtubeHelper";
/// How long the search waits for the next letter.
const TYPING_MS: u64 = 500;

pub fn is_id(song_id: &str) -> bool {
    song_id.starts_with(PREFIX)
}

/// What the search page shows.
#[derive(Clone, Debug, Default, PartialEq)]
pub enum Found {
    #[default]
    Searching,
    Songs(Vec<SongRef>),
    Problem(String),
}

/// The last Check on the Server page.
#[derive(Clone, Debug, Default, PartialEq)]
pub enum Check {
    #[default]
    Never,
    Busy,
    /// How long the test song took (ms), and the helper's yt-dlp.
    Works(u128, String),
    Problem(String),
}

#[derive(Default)]
struct State {
    query: String,
    found: Found,
    check: Check,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::default();
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with_borrow_mut(f)
}

// ---------------- The setting ----------------

pub fn switched_on() -> bool {
    prefs::bool(ON, false)
}

pub fn address() -> String {
    prefs::string(HELPER).unwrap_or_default()
}

/// Switched on, and there's a helper to ask.
pub fn on() -> bool {
    switched_on() && !address().is_empty()
}

pub fn change_on(on: bool) {
    prefs::set(ON, on);
    debug_log::info("youtube", if on { "YouTube Music on" } else { "YouTube Music off" });
    notify(changed::SERVER);
}

/// The address as typed, made whole: https unless it says otherwise, no slash at the end.
fn tidy(address: &str) -> String {
    let a = address.trim().trim_end_matches('/');
    if a.is_empty() || a.starts_with("https://") || a.starts_with("http://") { a.into() } else { format!("https://{a}") }
}

// ---------------- Asking the helper ----------------

#[derive(Deserialize)]
struct Status {
    ytdlp: String,
}

#[derive(Deserialize)]
struct Songs {
    songs: Vec<FoundSong>,
}

#[derive(Deserialize)]
struct FoundSong {
    id: String,
    title: String,
    artists: Vec<String>,
    album: String,
    duration: f64,
    cover: String,
}

impl FoundSong {
    fn song(self) -> SongRef {
        Arc::new(Song {
            id: format!("{PREFIX}{}", self.id),
            title: self.title,
            // The first one is who Last.fm gets, as its artist pages are for one artist each.
            album_artist: self.artists.first().cloned().unwrap_or_default(),
            artist: if self.artists.is_empty() { "Unknown artist".into() } else { self.artists.join(", ") },
            album_id: if self.album.is_empty() { String::new() } else { format!("{PREFIX}album:{}", self.album) },
            album: self.album,
            duration: self.duration,
            cover_art: Some(self.cover).filter(|c| !c.is_empty()),
            ..Default::default()
        })
    }
}

/// The helper's answer, or what's wrong in words for the owner.
fn read<T: DeserializeOwned>(status: u16, body: &str) -> Result<T, String> {
    #[derive(Deserialize)]
    struct Problem {
        error: String,
    }
    if let Ok(p) = serde_json::from_str::<Problem>(body) {
        return Err(p.error);
    }
    if status == 200 { serde_json::from_str(body).ok() } else { None }.ok_or_else(|| "That address answers, but it isn't the YouTube helper.".into())
}

fn ask<T: DeserializeOwned>(path: &str) -> Result<T, String> {
    let mut res = agent().get(format!("{}/{path}", address())).call().map_err(|e| {
        debug_log::warn("youtube", &format!("The helper can't be reached ({e})"));
        "The YouTube helper can't be reached. Is Tailscale on, and is the helper running on your server?".to_string()
    })?;
    let status = res.status().as_u16();
    let body = res.body_mut().with_config().limit(BODY_LIMIT).read_to_string().map_err(|e| e.to_string())?;
    read(status, &body)
}

// ---------------- Searching ----------------

/// The search page shows [query]: looks it up once the typing stops, unless that's what it has.
pub fn want(query: &str) {
    let query = query.trim().to_string();
    if with(|s| s.query == query) {
        return;
    }
    with(|s| (s.query, s.found) = (query.clone(), Found::Searching));
    if query.is_empty() {
        return;
    }
    later(TYPING_MS, move || {
        if with(|s| s.query != query) {
            return; // typed on
        }
        let path = format!("search?q={}", enc(&query));
        bg_then("youtube-search", move || ask::<Songs>(&path), move |r| {
            if with(|s| s.query != query) {
                return;
            }
            let found = match r {
                Ok(r) => Found::Songs(r.songs.into_iter().map(FoundSong::song).collect()),
                Err(e) => {
                    debug_log::warn("youtube", &format!("Search failed: {e}"));
                    Found::Problem(e)
                }
            };
            with(|s| s.found = found);
            notify(changed::SERVER);
        });
    });
}

/// After a problem: the same words are looked up again.
pub fn forget_problem() {
    with(|s| {
        if matches!(s.found, Found::Problem(_)) {
            s.query.clear();
        }
    });
}

pub fn found() -> Found {
    with(|s| s.found.clone())
}

// ---------------- Playing ----------------

/// Where the player gets a song's sound; None while YouTube Music is off.
pub fn stream_url(s: &Song) -> Option<String> {
    let id = s.id.strip_prefix(PREFIX)?;
    on().then(|| format!("{}/stream/{id}", address()))
}

/// The cover, at about [size] pixels.
pub fn cover_url(s: &Song, size: u32) -> Option<String> {
    Some(s.cover_art.as_ref()?.replace("=w544-h544", &format!("=w{size}-h{size}")))
}

/// A song didn't play: asks the helper why, for the debug log.
pub fn log_why(s: &Song) {
    let Some(id) = s.id.strip_prefix(PREFIX) else { return };
    let (path, title) = (format!("song/{id}"), s.title.clone());
    bg_then("youtube-why", move || ask::<serde_json::Value>(&path), move |r| {
        let why = r.err().unwrap_or_else(|| "it opens now".into());
        debug_log::warn("youtube", &format!("Why \"{title}\" didn't play: {why}"));
    });
}

// ---------------- The Server page ----------------

pub fn last_check() -> Check {
    with(|s| s.check.clone())
}

/// Keeps [typed] as the helper's address and tries it: a search, and opening its first song.
pub fn check(typed: &str) {
    if with(|s| s.check == Check::Busy) {
        return;
    }
    prefs::set(HELPER, tidy(typed));
    with(|s| s.check = if address().is_empty() { Check::Never } else { Check::Busy });
    notify(changed::SERVER);
    if address().is_empty() {
        return;
    }
    let work = || {
        let version = ask::<Status>("status")?.ytdlp;
        let first = ask::<Songs>("search?q=miles+davis+so+what")?.songs.into_iter().next().ok_or("The search works, but found nothing.")?;
        let started = Instant::now();
        ask::<serde_json::Value>(&format!("song/{}", first.id))?;
        Ok::<_, String>((started.elapsed().as_millis(), version))
    };
    bg_then("youtube-check", work, |r| {
        let check = match r {
            Ok((ms, version)) => {
                debug_log::info("youtube", &format!("The helper works (yt-dlp {version}, a song opened in {ms} ms)"));
                Check::Works(ms, version)
            }
            Err(e) => {
                debug_log::warn("youtube", &format!("The helper's check failed: {e}"));
                Check::Problem(e)
            }
        };
        with(|s| s.check = check);
        notify(changed::SERVER);
    });
}

/// The ids that may go into what syncs.
pub fn without<'a>(ids: impl IntoIterator<Item = &'a String>) -> Vec<String> {
    ids.into_iter().filter(|id| !is_id(id)).cloned().collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn addresses_are_made_whole() {
        assert_eq!(tidy(" server.example.ts.net:8445/ "), "https://server.example.ts.net:8445");
        assert_eq!(tidy("http://192.168.1.20:8445"), "http://192.168.1.20:8445");
        assert_eq!(tidy("  "), "");
    }

    #[test]
    fn answers_and_problems() {
        let body = r#"{"songs":[{"id":"abcdefghij1","title":"Slow Orbit","artists":["Kepler","Maren Vale"],"album":"Orbit","duration":252,"cover":"https://c.example/x=w544-h544-l90-rj"},
            {"id":"abcdefghij2","title":"Bare","artists":[],"album":"","duration":0,"cover":""}]}"#;
        let songs: Vec<SongRef> = read::<Songs>(200, body).unwrap().songs.into_iter().map(FoundSong::song).collect();
        let s = &songs[0];
        assert_eq!((s.id.as_str(), s.artist.as_str(), s.library_artist()), ("youtube:abcdefghij1", "Kepler, Maren Vale", "Kepler"));
        assert!(s.is_youtube() && !s.is_local());
        assert_eq!(cover_url(s, 120).unwrap(), "https://c.example/x=w120-h120-l90-rj");
        assert_eq!((songs[1].artist.as_str(), cover_url(&songs[1], 120)), ("Unknown artist", None));
        // What the helper says is wrong is what's shown; any other page isn't the helper.
        assert_eq!(read::<Songs>(502, r#"{"error":"Try again later."}"#).err().unwrap(), "Try again later.");
        for (status, page) in [(200, "<html>"), (404, "{}"), (200, "{}")] {
            assert!(read::<Songs>(status, page).err().unwrap().contains("isn't the YouTube helper"));
        }
    }

    #[test]
    fn only_library_songs_go_into_what_syncs() {
        let ids = ["a", "youtube:abcdefghij1", "file:b"].map(String::from);
        assert_eq!(without(&ids), ["a", "file:b"]);
    }
}
