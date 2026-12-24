//! Last.fm (port of LastFm.kt): sign-in in the browser and the requests; [scrobbles] and [history]
//! do the rest. All requests run off the window's thread.

mod history;
mod scrobbles;

pub use history::{read_history, refresh_if_due, update_history, Scrobble};
pub use scrobbles::{flush, love_if_wanted, now_playing, scrobble};

use crate::build_info::{LASTFM_API_KEY as KEY, LASTFM_API_SECRET as SECRET};
use crate::http::{agent, enc};
use crate::json::{int, some_text, text};
use crate::runtime::{bg, changed, notify, ui};
use crate::store::prefs;
use crate::subsonic::md5_hex;
use scrobbles::Pending;
use serde_json::Value;
use std::collections::BTreeMap;
use std::sync::{LazyLock, Mutex};
use std::time::Duration;

const API: &str = "https://ws.audioscrobbler.com/2.0/";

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
        queue: Pending::load(),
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
    prefs::set("lastfmLove", on);
}

// ---------------- Requests ----------------

type Answer = Result<ureq::http::Response<ureq::Body>, ureq::Error>;

/// Last.fm's error code and its words; code 0 = no answer (offline).
type Failure = (i64, String);

fn read(res: Answer) -> Result<Value, Failure> {
    let offline = |_| (0, "Couldn't reach Last.fm.".to_string());
    let body = res.map_err(offline)?.body_mut().with_config().limit(32 * 1024 * 1024).read_to_vec().map_err(offline)?;
    let json: Value = serde_json::from_slice(&body).map_err(|_| (0, "Last.fm sent something unexpected.".to_string()))?;
    let code = int(&json, "error");
    if code == 9 {
        sign_out();
    }
    if code != 0 {
        return Err((code, some_text(&json, "message").unwrap_or_else(|| format!("Last.fm error {code}"))));
    }
    Ok(json)
}

type Params = BTreeMap<String, String>;

fn params(of: &[(&str, &str)]) -> Params {
    of.iter().map(|(k, v)| (k.to_string(), v.to_string())).collect()
}

fn encoded(p: &Params) -> String {
    p.iter().map(|(k, v)| format!("{}={}", enc(k), enc(v))).collect::<Vec<_>>().join("&")
}

fn with_basics(method: &str, mut p: Params) -> Params {
    p.insert("method".into(), method.into());
    p.insert("api_key".into(), KEY.into());
    p
}

/// A signed request.
fn post(method: &str, p: Params) -> Result<Value, Failure> {
    let mut p = with_basics(method, p);
    let all: String = p.iter().map(|(k, v)| format!("{k}{v}")).collect();
    p.insert("api_sig".into(), md5_hex(&(all + SECRET)));
    p.insert("format".into(), "json".into());
    read(agent().post(API).header("Content-Type", "application/x-www-form-urlencoded").send(encoded(&p)))
}

/// A request as the signed-in user.
fn post_as_user(method: &str, mut p: Params) -> Result<Value, Failure> {
    let session = with(|s| s.session.clone()).ok_or((9, "Not signed in to Last.fm.".to_string()))?;
    p.insert("sk".into(), session);
    post(method, p)
}

fn get(method: &str, p: Params) -> Result<Value, String> {
    let mut p = with_basics(method, p);
    p.insert("format".into(), "json".into());
    read(agent().get(&format!("{API}?{}", encoded(&p))).call()).map_err(|(_, words)| words)
}

// ---------------- Signing in ----------------

/// Opens Last.fm's page in the browser, then waits until access is allowed there.
pub fn sign_in() {
    if !is_configured() {
        update(|s| s.status = Some("This build has no Last.fm key.".into()));
        return;
    }
    if with(|s| s.busy) {
        return;
    }
    update(|s| {
        s.busy = true;
        s.status = Some("Allow access in your browser…".into());
    });
    bg("lastfm-signin", || {
        let result = ask_for_access();
        let signed_in = matches!(result, Ok(Some(_)));
        if let Ok(Some((session, name))) = &result {
            prefs::set("lastfmSession", session.as_str());
            prefs::set("lastfmUser", name.as_str());
        }
        update(|s| {
            s.busy = false;
            s.status = Some(match result {
                Ok(Some((session, name))) => {
                    let words = format!("Signed in as {name}.");
                    (s.session, s.user) = (Some(session), Some(name));
                    words
                }
                Ok(None) => "Sign-in timed out. Try again.".into(),
                Err(words) => words,
            });
        });
        if signed_in {
            flush();
        }
    });
}

/// The session and the user's name, or None when nobody allowed it within three minutes.
fn ask_for_access() -> Result<Option<(String, String)>, String> {
    let token = some_text(&get("auth.getToken", Params::new())?, "token").ok_or("Last.fm didn't answer.")?;
    let _ = open::that(format!("https://www.last.fm/api/auth/?api_key={KEY}&token={token}"));
    for _ in 0..90 {
        std::thread::sleep(Duration::from_secs(2));
        if let Ok(v) = post("auth.getSession", params(&[("token", &token)])) {
            if let Some(key) = some_text(&v, "session/key") {
                return Ok(Some((key, text(&v, "session/name"))));
            }
        }
    }
    Ok(None)
}

pub fn sign_out() {
    prefs::remove("lastfmSession");
    prefs::remove("lastfmUser");
    update(|s| {
        s.session = None;
        s.user = None;
    });
}
