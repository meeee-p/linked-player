//! The app's state, like the phones' view models: the library (server + this PC's folders, server
//! copies of PC songs hidden), favorites, links, playlists, plays and History (kept the same on
//! every device through server sync), and settings. Lives on the window's thread.
//!
//! `library` joins the songs and builds albums, artists and lists; `edits` is every change to what
//! syncs; `loading` reads the PC's folders and the server.

mod edits;
mod library;
mod loading;

pub use edits::{Change, GroupAt};
pub use library::{sort_albums, sort_songs};
pub use loading::{connect, scan_local, start, sync_library};

use crate::core::audio_format;
use crate::model::*;
use crate::runtime::{changed, notify};
use crate::store::{self, prefs};
use crate::subsonic::{self, ServerConfig};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

/// Favorite Songs' id where a playlist's is expected.
pub const FAVORITES: &str = "favorites";

choice! {
    pub enum SongSort: Artist { Title = "Title", Artist = "Artist", Recent = "Recently Added" }
}
choice! {
    pub enum AlbumSort: Artist { Artist = "Artist", Newest = "Year (Newest)", Oldest = "Year (Oldest)", Recent = "Recently Added" }
}
choice! {
    pub enum ThemeMode: System { System = "System", Light = "Light", Dark = "Dark" }
}

/// The accent colors (the same choices as the phone apps): name, ARGB.
pub const ACCENTS: [(&str, u32); 8] = [
    ("Red", 0xFFFF3B30),
    ("Pink", 0xFFFF2D55),
    ("Orange", 0xFFFF9500),
    ("Green", 0xFF34C759),
    ("Teal", 0xFF30B0C7),
    ("Blue", 0xFF007AFF),
    ("Indigo", 0xFF5856D6),
    ("Purple", 0xFFAF52DE),
];
/// The accent until one is picked: Purple, the app icon's (the same on every platform).
pub const DEFAULT_ACCENT: usize = 7;

#[derive(Default)]
pub struct App {
    // Settings
    pub accent: usize,
    pub theme: ThemeMode,
    pub song_sort: SongSort,
    pub album_sort: AlbumSort,
    pub smart_shuffle: bool,
    pub quality: StreamQuality,
    pub hide_copies: bool,
    pub prefer_better_copy: bool,
    pub art_colors: bool,
    pub music_folders: Vec<String>,

    // Server
    pub server: Option<ServerConfig>,
    pub library_syncing: bool,
    pub library_status: Option<String>,
    /// Checking a server that was just typed in.
    pub connecting: bool,
    pub local_scanning: bool,
    /// Asked to scan during a scan.
    scan_again: bool,
    pub scan_done: usize,
    pub scan_total: usize,

    // The library
    pub server_songs: Vec<SongRef>,
    pub local_songs: Vec<SongRef>,
    pub songs: Vec<SongRef>,
    pub songs_by_id: HashMap<String, SongRef>,
    pub albums: Vec<Arc<Album>>,
    pub albums_by_id: HashMap<String, Arc<Album>>,
    pub artists: Vec<Arc<Artist>>,
    /// A PC song → its server copy's id; and back.
    pub server_copy_of_local: HashMap<String, String>,
    pub local_copy_of_server: HashMap<String, String>,
    pub server_by_id: HashMap<String, SongRef>,
    /// The PC's music has been read (server sync waits for it, or PC songs would look removed).
    pub library_ready: bool,
    /// Goes up with each library rebuild (lists cached by the screens check it).
    pub library_rev: u64,

    // What only this app has (synced)
    pub state: LibraryState,
    /// Goes up with each change to [state].
    pub state_rev: u64,
    pub favorite_ids: HashSet<String>,
    pub play_counts: HashMap<String, usize>,
    pub last_played: HashMap<String, i64>,
    library_group_of: HashMap<String, usize>,
    playlist_group_of: HashMap<String, HashMap<String, usize>>,
    /// Songs this PC took out of Favorite Songs or a playlist by hand (server ids), for sync
    /// (`sync_removed.json`; see `SyncRemoval`).
    pub removed: Vec<crate::core::sync::SyncRemoval>,
    save_scheduled: bool,
}

thread_local! {
    static APP: RefCell<App> = RefCell::new(App::load());
}

pub fn with<R>(f: impl FnOnce(&App) -> R) -> R {
    APP.with(|a| f(&a.borrow()))
}

pub fn with_mut<R>(f: impl FnOnce(&mut App) -> R) -> R {
    APP.with(|a| f(&mut a.borrow_mut()))
}

fn default_music_folders() -> Vec<String> {
    let m = store::home().join("Music");
    if m.is_dir() { vec![m.to_string_lossy().to_string()] } else { vec![] }
}

impl App {
    pub(crate) fn load() -> App {
        let state: LibraryState = match store::load_checked("library.json") {
            Ok(s) => s.unwrap_or_default(),
            Err(()) => {
                // The library file was damaged (a copy is kept). Starting empty must not look like
                // "everything was removed by hand" to the next sync, which would pass that on to
                // every device: without the last synced state, the sync takes the server's copy.
                store::delete("sync_base.json");
                LibraryState::default()
            }
        };
        let text = |key: &str| prefs::string(key).unwrap_or_default();
        let accent = text("accent");
        let mut a = App {
            accent: ACCENTS.iter().position(|(n, _)| *n == accent).unwrap_or(DEFAULT_ACCENT),
            theme: ThemeMode::parse(&text("theme")),
            song_sort: SongSort::parse(&text("songSort")),
            album_sort: AlbumSort::parse(&text("albumSort")),
            smart_shuffle: prefs::bool("smartShuffle", true),
            quality: StreamQuality::parse(&text("quality")),
            hide_copies: prefs::bool("hideCopies", true),
            prefer_better_copy: prefs::bool("betterCopy", true),
            art_colors: prefs::bool("artColors", true),
            music_folders: prefs::string("musicFolders")
                .map(|s| s.split('\n').filter(|x| !x.trim().is_empty()).map(str::to_string).collect())
                .unwrap_or_else(default_music_folders),
            server: store::load("server.json"),
            server_songs: store::load::<Vec<Song>>("server_library.json").unwrap_or_default().into_iter().map(Arc::new).collect(),
            local_songs: crate::local_music::cached().into_iter().map(Arc::new).collect(),
            state,
            removed: store::load("sync_removed.json").unwrap_or_default(),
            ..Default::default()
        };
        a.index_state();
        a.rebuild_library();
        a
    }

    // ---------------- Settings ----------------

    pub fn change_accent(&mut self, i: usize) {
        self.accent = i.min(ACCENTS.len() - 1);
        keep("accent", ACCENTS[self.accent].0, 0);
    }
    pub fn change_theme(&mut self, t: ThemeMode) {
        self.theme = t;
        keep("theme", t.name(), 0);
    }
    pub fn change_song_sort(&mut self, s: SongSort) {
        self.song_sort = s;
        keep("songSort", s.name(), changed::LIBRARY);
    }
    pub fn change_album_sort(&mut self, s: AlbumSort) {
        self.album_sort = s;
        keep("albumSort", s.name(), changed::LIBRARY);
    }
    pub fn change_smart_shuffle(&mut self, on: bool) {
        self.smart_shuffle = on;
        keep("smartShuffle", on, 0);
    }
    pub fn change_quality(&mut self, q: StreamQuality) {
        self.quality = q;
        keep("quality", q.name(), 0);
    }
    pub fn change_hide_copies(&mut self, on: bool) {
        self.hide_copies = on;
        keep("hideCopies", on, 0);
        self.rebuild_library();
    }
    pub fn change_prefer_better_copy(&mut self, on: bool) {
        self.prefer_better_copy = on;
        keep("betterCopy", on, 0);
    }
    pub fn change_art_colors(&mut self, on: bool) {
        self.art_colors = on;
        keep("artColors", on, changed::STATE);
    }

    /// The accent color, ARGB.
    pub fn accent_color(&self) -> u32 {
        ACCENTS[self.accent].1
    }

    // ---------------- Songs ----------------

    /// The song shown for [id] (a hidden server copy's PC copy, or the song itself).
    pub fn song(&self, id: &str) -> Option<SongRef> {
        self.songs_by_id.get(id).or_else(|| self.local_copy_of_server.get(id).and_then(|l| self.songs_by_id.get(l))).cloned()
    }

    pub fn songs_for(&self, ids: &[String]) -> Vec<SongRef> {
        let mut seen = HashSet::new();
        ids.iter().filter_map(|id| self.song(id)).filter(|s| seen.insert(s.id.clone())).collect()
    }

    pub fn canonical<'a>(&'a self, id: &'a str) -> &'a str {
        self.local_copy_of_server.get(id).map(String::as_str).unwrap_or(id)
    }

    /// The server copy of a song (itself, for a server song), for streaming, radio and sync.
    pub fn server_song(&self, s: &Song) -> Option<SongRef> {
        if s.is_youtube() {
            None
        } else if s.is_local() {
            self.server_copy_of_local.get(&s.id).and_then(|id| self.server_by_id.get(id)).cloned()
        } else {
            self.server_by_id.get(&s.id).cloned().or_else(|| Some(Arc::new(s.clone())))
        }
    }

    pub fn is_lossless(s: &Song) -> bool {
        audio_format::is_lossless(&s.suffix, s.bit_depth, s.bit_rate)
    }

    /// Play the better copy: a compressed PC file whose server copy is lossless streams the server's.
    pub fn better_server_copy(&self, s: &Song) -> Option<SongRef> {
        if !self.prefer_better_copy || !s.is_local() || self.quality != StreamQuality::Original || Self::is_lossless(s) {
            return None;
        }
        self.server_song(s).filter(|x| Self::is_lossless(x))
    }

    /// The cover from the server (for a PC song, its server copy's), if there is one.
    pub fn cover_url(&self, s: &Song, size: u32) -> Option<String> {
        if s.is_youtube() {
            return crate::youtube::cover_url(s, size);
        }
        let c = self.server.as_ref()?;
        let art = s.cover_art.clone().or_else(|| self.server_copy_of_local.get(&s.id).and_then(|id| self.server_by_id.get(id)).and_then(|x| x.cover_art.clone()))?;
        Some(subsonic::cover_url(c, &art, size))
    }
}

/// Saves a setting and says it changed (with [also]: what else that touches).
fn keep(key: &str, value: impl Into<serde_json::Value>, also: u32) {
    prefs::set(key, value);
    notify(changed::SETTINGS | also);
}
