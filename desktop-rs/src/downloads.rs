//! Server songs saved on the PC for listening offline (port of Downloads.kt), into
//! Music\Linked Player (or a folder chosen in Settings), named Artist\Album\NN Title.ext.
//! These files are left out of the PC's own songs (they're the server's songs).

use crate::app;
use crate::debug_log;
use crate::model::*;
use crate::runtime::{bg, changed, notify, snack, ui, Gate};
use crate::store::{self, prefs};
use crate::subsonic::{self, ServerConfig};
use regex::Regex;
use std::cell::RefCell;
use std::collections::{BTreeMap, HashSet};
use std::path::PathBuf;
use std::sync::LazyLock;

pub fn folder() -> PathBuf {
    prefs::string("downloadFolder").map(PathBuf::from).unwrap_or_else(|| store::home().join("Music").join("Linked Player"))
}

pub fn change_folder(path: &str) {
    prefs::set("downloadFolder", path);
    notify(changed::SETTINGS);
    app::scan_local();
}

pub fn quality() -> StreamQuality {
    StreamQuality::parse(&prefs::string("downloadQuality").unwrap_or_default())
}

pub fn change_quality(q: StreamQuality) {
    prefs::set("downloadQuality", q.name());
    notify(changed::SETTINGS);
}

struct State {
    /// Song id → file.
    files: BTreeMap<String, String>,
    pending: HashSet<String>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::new(State { files: store::load("downloads.json").unwrap_or_default(), pending: HashSet::new() });
}

static GATE: Gate = Gate::new(3);

pub fn file_for(song_id: &str) -> Option<PathBuf> {
    STATE.with(|s| s.borrow().files.get(song_id).map(PathBuf::from)).filter(|p| p.is_file())
}

pub fn is_downloaded(id: &str) -> bool {
    STATE.with(|s| s.borrow().files.contains_key(id))
}

pub fn is_pending(id: &str) -> bool {
    STATE.with(|s| s.borrow().pending.contains(id))
}

pub fn count() -> usize {
    STATE.with(|s| s.borrow().files.len())
}

fn save() {
    STATE.with(|s| store::save(&s.borrow().files, "downloads.json"));
}

pub fn download(songs: &[SongRef]) {
    let Some(c) = app::with(|a| a.server.clone()) else {
        snack("Connect your server to download songs.");
        return;
    };
    let todo: Vec<SongRef> = app::with(|a| songs.iter().filter_map(|s| a.server_song(s)).filter(|s| !s.is_local()).collect());
    let todo: Vec<SongRef> = todo.into_iter().filter(|s| !is_downloaded(&s.id) && !is_pending(&s.id)).collect();
    if todo.is_empty() {
        return;
    }
    snack(if todo.len() == 1 { format!("Downloading {}", todo[0].title) } else { format!("Downloading {} songs", todo.len()) });
    let q = quality();
    let dir = folder();
    for s in todo {
        STATE.with(|st| st.borrow_mut().pending.insert(s.id.clone()));
        let c = c.clone();
        let dir = dir.clone();
        bg("download", move || {
            let ok = GATE.run(|| fetch(&c, &s, q, &dir));
            ui(move || {
                STATE.with(|st| st.borrow_mut().pending.remove(&s.id));
                match ok {
                    Some(path) => {
                        STATE.with(|st| st.borrow_mut().files.insert(s.id.clone(), path.to_string_lossy().to_string()));
                        debug_log::info("download", &format!("Downloaded \"{}\" ({})", s.title, q.name()));
                        save();
                    }
                    None => {
                        debug_log::warn("download", &format!("Download of \"{}\" failed", s.title));
                        snack(format!("Couldn't download {}", s.title));
                    }
                }
                notify(changed::DOWNLOADS);
            });
        });
    }
    notify(changed::DOWNLOADS);
}

pub fn remove(songs: &[SongRef]) {
    for s in songs {
        let id = app::with(|a| a.server_song(s).map(|x| x.id.clone())).unwrap_or_else(|| s.id.clone());
        if let Some(f) = STATE.with(|st| st.borrow_mut().files.remove(&id)) {
            let _ = std::fs::remove_file(f);
        }
    }
    save();
    notify(changed::DOWNLOADS);
}

static BAD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"[\\/:*?"<>|]"#).unwrap());

fn clean(s: &str) -> String {
    let t = BAD.replace_all(s, "_");
    let t = t.trim().trim_end_matches('.');
    let t: String = t.chars().take(120).collect();
    if t.trim().is_empty() { "_".into() } else { t }
}

fn fetch(c: &ServerConfig, s: &Song, q: StreamQuality, root: &std::path::Path) -> Option<PathBuf> {
    let ext = if q == StreamQuality::Original { if s.suffix.trim().is_empty() { "audio".to_string() } else { s.suffix.clone() } } else { "mp3".into() };
    let dir = root.join(clean(s.library_artist())).join(clean(&s.album));
    std::fs::create_dir_all(&dir).ok()?;
    let name = format!(
        "{}{}{}.{ext}",
        if s.disc > 1 { format!("{}-", s.disc) } else { String::new() },
        if s.track > 0 { format!("{:02} ", s.track) } else { String::new() },
        clean(&s.title)
    );
    let target = dir.join(&name);
    let url = if q == StreamQuality::Original { subsonic::download_url(c, &s.id) } else { subsonic::stream_url(c, &s.id, q) };
    let tmp = dir.join(format!("{name}.part"));
    let res = crate::http::long_agent().get(&url).call().ok()?;
    if !res.status().is_success() {
        return None;
    }
    let mut reader = res.into_body().into_reader();
    let mut f = std::fs::File::create(&tmp).ok()?;
    let n = std::io::copy(&mut reader, &mut f).ok();
    drop(f);
    if n.unwrap_or(0) < 1024 {
        let _ = std::fs::remove_file(&tmp);
        return None;
    }
    let _ = std::fs::remove_file(&target);
    std::fs::rename(&tmp, &target).ok()?;
    Some(target)
}
