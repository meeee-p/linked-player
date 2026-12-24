//! The app's state, like the phones' view models (port of AppState.kt): the library (server + this
//! PC's folders, server copies of PC songs hidden), favorites, links, playlists, plays and History
//! (kept the same on every device through server sync), and settings. Lives on the window's thread.

use crate::core::audio_format;
use crate::core::shuffle::{linked_shuffle_ids, name_key, song_count};
use crate::debug_log;
use crate::model::*;
use crate::runtime::{bg, bg_then, changed, later, notify, snack};
use crate::store::{self, prefs};
use crate::subsonic::{self, ServerConfig};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

pub const FAVORITES: &str = "favorites";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SongSort {
    Title,
    Artist,
    Recent,
}
impl SongSort {
    pub const ALL: [SongSort; 3] = [Self::Title, Self::Artist, Self::Recent];
    pub fn label(self) -> &'static str {
        match self {
            Self::Title => "Title",
            Self::Artist => "Artist",
            Self::Recent => "Recently Added",
        }
    }
    pub fn name(self) -> &'static str {
        match self {
            Self::Title => "Title",
            Self::Artist => "Artist",
            Self::Recent => "Recent",
        }
    }
    fn parse(s: &str) -> Self {
        Self::ALL.into_iter().find(|x| x.name() == s).unwrap_or(Self::Artist)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AlbumSort {
    Artist,
    Newest,
    Oldest,
    Recent,
}
impl AlbumSort {
    pub const ALL: [AlbumSort; 4] = [Self::Artist, Self::Newest, Self::Oldest, Self::Recent];
    pub fn label(self) -> &'static str {
        match self {
            Self::Artist => "Artist",
            Self::Newest => "Year (Newest)",
            Self::Oldest => "Year (Oldest)",
            Self::Recent => "Recently Added",
        }
    }
    pub fn name(self) -> &'static str {
        match self {
            Self::Artist => "Artist",
            Self::Newest => "Newest",
            Self::Oldest => "Oldest",
            Self::Recent => "Recent",
        }
    }
    fn parse(s: &str) -> Self {
        Self::ALL.into_iter().find(|x| x.name() == s).unwrap_or(Self::Artist)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ThemeMode {
    System,
    Light,
    Dark,
}
impl ThemeMode {
    pub const ALL: [ThemeMode; 3] = [Self::System, Self::Light, Self::Dark];
    pub fn name(self) -> &'static str {
        match self {
            Self::System => "System",
            Self::Light => "Light",
            Self::Dark => "Dark",
        }
    }
    fn parse(s: &str) -> Self {
        Self::ALL.into_iter().find(|x| x.name() == s).unwrap_or(Self::System)
    }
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

/// What a change touched: library edits sync in half a minute, plays and History in 15.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Change {
    Library,
    Listening,
}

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
    pub hidden_copies: usize,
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
    pub fn load() -> App {
        let accent_name = prefs::string("accent").unwrap_or_default();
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
        let mut a = App {
            accent: ACCENTS.iter().position(|(n, _)| *n == accent_name).unwrap_or(0),
            theme: ThemeMode::parse(&prefs::string("theme").unwrap_or_default()),
            song_sort: SongSort::parse(&prefs::string("songSort").unwrap_or_default()),
            album_sort: AlbumSort::parse(&prefs::string("albumSort").unwrap_or_default()),
            smart_shuffle: prefs::bool("smartShuffle", true),
            quality: StreamQuality::parse(&prefs::string("quality").unwrap_or_default()),
            hide_copies: prefs::bool("hideCopies", true),
            prefer_better_copy: prefs::bool("betterCopy", true),
            art_colors: prefs::bool("artColors", true),
            music_folders: prefs::string("musicFolders")
                .map(|s| s.split('\n').filter(|x| !x.trim().is_empty()).map(str::to_string).collect())
                .unwrap_or_else(default_music_folders),
            server: store::load("server.json"),
            library_syncing: false,
            library_status: None,
            local_scanning: false,
            scan_again: false,
            scan_done: 0,
            scan_total: 0,
            server_songs: store::load::<Vec<Song>>("server_library.json").unwrap_or_default().into_iter().map(Arc::new).collect(),
            local_songs: crate::local_music::cached().into_iter().map(Arc::new).collect(),
            songs: vec![],
            songs_by_id: HashMap::new(),
            albums: vec![],
            albums_by_id: HashMap::new(),
            artists: vec![],
            hidden_copies: 0,
            server_copy_of_local: HashMap::new(),
            local_copy_of_server: HashMap::new(),
            server_by_id: HashMap::new(),
            library_ready: false,
            library_rev: 0,
            state,
            state_rev: 0,
            favorite_ids: HashSet::new(),
            play_counts: HashMap::new(),
            last_played: HashMap::new(),
            library_group_of: HashMap::new(),
            playlist_group_of: HashMap::new(),
            save_scheduled: false,
            removed: store::load("sync_removed.json").unwrap_or_default(),
        };
        a.index_state();
        a.rebuild_library();
        a
    }

    // ---------------- Settings ----------------

    pub fn change_accent(&mut self, i: usize) {
        self.accent = i.min(ACCENTS.len() - 1);
        prefs::set_string("accent", Some(ACCENTS[self.accent].0));
        notify(changed::SETTINGS);
    }
    pub fn change_theme(&mut self, t: ThemeMode) {
        self.theme = t;
        prefs::set_string("theme", Some(t.name()));
        notify(changed::SETTINGS);
    }
    pub fn change_song_sort(&mut self, s: SongSort) {
        self.song_sort = s;
        prefs::set_string("songSort", Some(s.name()));
        notify(changed::SETTINGS | changed::LIBRARY);
    }
    pub fn change_album_sort(&mut self, s: AlbumSort) {
        self.album_sort = s;
        prefs::set_string("albumSort", Some(s.name()));
        notify(changed::SETTINGS | changed::LIBRARY);
    }
    pub fn change_smart_shuffle(&mut self, on: bool) {
        self.smart_shuffle = on;
        prefs::set_bool("smartShuffle", on);
        notify(changed::SETTINGS);
    }
    pub fn change_quality(&mut self, q: StreamQuality) {
        self.quality = q;
        prefs::set_string("quality", Some(q.name()));
        notify(changed::SETTINGS);
    }
    pub fn change_hide_copies(&mut self, on: bool) {
        self.hide_copies = on;
        prefs::set_bool("hideCopies", on);
        self.rebuild_library();
    }
    pub fn change_prefer_better_copy(&mut self, on: bool) {
        self.prefer_better_copy = on;
        prefs::set_bool("betterCopy", on);
        notify(changed::SETTINGS);
    }
    pub fn change_art_colors(&mut self, on: bool) {
        self.art_colors = on;
        prefs::set_bool("artColors", on);
        notify(changed::SETTINGS | changed::STATE);
    }

    // ---------------- Loading ----------------

    /// Joins the server's songs and the PC's, hides duplicates, builds albums and artists.
    pub fn rebuild_library(&mut self) {
        let mut server_for_local = HashMap::new();
        let mut local_for_server = HashMap::new();
        let mut kept: Vec<SongRef> = Vec::with_capacity(self.server_songs.len());
        if self.hide_copies && !self.local_songs.is_empty() {
            let mut by_title_album: HashMap<String, Vec<&SongRef>> = HashMap::new();
            for d in &self.local_songs {
                by_title_album.entry(format!("{}|{}", match_key(&d.title), match_key(&d.album))).or_default().push(d);
            }
            for s in &self.server_songs {
                let a1 = match_key(&s.artist);
                let a2 = match_key(s.library_artist());
                let copy = by_title_album.get(&format!("{}|{}", match_key(&s.title), match_key(&s.album))).and_then(|list| {
                    list.iter().find(|d| {
                        let d1 = match_key(&d.artist);
                        let d2 = match_key(d.library_artist());
                        (d1 == a1 || d1 == a2 || d2 == a1 || d2 == a2) && (d.duration <= 0.0 || s.duration <= 0.0 || (d.duration - s.duration).abs() <= 4.0)
                    })
                });
                match copy {
                    Some(d) => {
                        server_for_local.insert(d.id.clone(), s.id.clone());
                        local_for_server.insert(s.id.clone(), d.id.clone());
                    }
                    None => kept.push(s.clone()),
                }
            }
        } else {
            kept.extend(self.server_songs.iter().cloned());
        }
        self.hidden_copies = self.server_songs.len() - kept.len();
        self.server_copy_of_local = server_for_local;
        self.local_copy_of_server = local_for_server;
        self.server_by_id = self.server_songs.iter().map(|s| (s.id.clone(), s.clone())).collect();
        let mut all: Vec<SongRef> = self.local_songs.clone();
        all.extend(kept);
        self.songs_by_id = all.iter().map(|s| (s.id.clone(), s.clone())).collect();

        let mut by_album: HashMap<&str, Vec<SongRef>> = HashMap::new();
        for s in &all {
            by_album.entry(s.album_id.as_str()).or_default().push(s.clone());
        }
        let mut albums: Vec<Arc<Album>> = by_album
            .into_iter()
            .map(|(id, mut list)| {
                list.sort_by_cached_key(|s| (s.disc, s.track, name_key(&s.title)));
                let first = &list[0];
                Arc::new(Album {
                    id: id.to_string(),
                    title: first.album.clone(),
                    artist: first.library_artist().to_string(),
                    year: list.iter().map(|s| s.year).max().unwrap_or(0),
                    created: list.iter().map(|s| s.created).max().unwrap_or(0),
                    songs: list,
                })
            })
            .collect();
        albums.sort_by_cached_key(|a| (name_key(&a.artist), a.year, name_key(&a.title)));
        self.albums_by_id = albums.iter().map(|a| (a.id.clone(), a.clone())).collect();
        let mut by_artist: HashMap<String, Vec<Arc<Album>>> = HashMap::new();
        for a in &albums {
            by_artist.entry(name_key(&a.artist)).or_default().push(a.clone());
        }
        let mut artists: Vec<(String, Arc<Artist>)> = by_artist
            .into_iter()
            .map(|(k, mut list)| {
                list.sort_by_key(|a| a.year);
                let songs = list.iter().flat_map(|a| a.songs.iter().cloned()).collect();
                (k, Arc::new(Artist { name: list[0].artist.clone(), albums: list, songs }))
            })
            .collect();
        artists.sort_by(|a, b| a.0.cmp(&b.0));
        self.artists = artists.into_iter().map(|x| x.1).collect();
        self.albums = albums;
        self.songs = all;
        self.library_rev += 1;
        self.recount_plays();
        self.adopt_local_copies();
        notify(changed::LIBRARY);
    }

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
        if s.is_local() {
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

    /// Favorites, links and playlists saved under a server id point at the PC's copy once there is one.
    fn adopt_local_copies(&mut self) {
        if self.local_copy_of_server.is_empty() {
            return;
        }
        let map = &self.local_copy_of_server;
        let fix = |ids: &mut Vec<String>| -> bool {
            if !ids.iter().any(|i| map.contains_key(i)) {
                return false;
            }
            let mut seen = HashSet::new();
            let fixed: Vec<String> = ids.iter().map(|i| map.get(i).cloned().unwrap_or_else(|| i.clone())).filter(|i| seen.insert(i.clone())).collect();
            *ids = fixed;
            true
        };
        let mut s = self.state.clone();
        let mut any = fix(&mut s.favorites);
        for g in &mut s.groups {
            any |= fix(&mut g.song_ids);
        }
        for p in &mut s.playlists {
            any |= fix(&mut p.song_ids);
            for g in &mut p.groups {
                any |= fix(&mut g.song_ids);
            }
        }
        if any && s != self.state {
            self.change(Change::Library, move |st| *st = s);
        }
    }

    // ---------------- Changes to the synced data ----------------

    /// Every change goes through here: saved at once, synced a while later.
    pub fn change(&mut self, kind: Change, f: impl FnOnce(&mut LibraryState)) {
        let plays_before = self.state.plays.len();
        f(&mut self.state);
        self.state_rev += 1;
        self.index_state();
        if self.state.plays.len() != plays_before {
            self.recount_plays();
        }
        self.schedule_save();
        crate::sync::sync_soon(if kind == Change::Listening { 15 * 60_000 } else { 30_000 });
        notify(changed::STATE);
    }

    /// What server sync merged (no new sync for that). Returns library.json's new content, for the
    /// caller to save before it writes down that this PC is synced.
    pub fn replace_from_sync(&mut self, s: LibraryState) -> Option<(Vec<u8>, u64)> {
        if s != self.state {
            self.state = s;
            self.state_rev += 1;
            self.index_state();
            self.recount_plays();
            notify(changed::STATE);
        }
        serde_json::to_vec(&self.state).ok().map(|b| (b, store::ticket()))
    }

    fn schedule_save(&mut self) {
        if self.save_scheduled {
            return;
        }
        self.save_scheduled = true;
        later(1500, || {
            // The ticket is taken with the snapshot, so a newer save (closing the app) wins even
            // if this one reaches the disk later.
            let bytes = with_mut(|a| {
                a.save_scheduled = false;
                serde_json::to_vec(&a.state).ok().map(|b| (b, store::ticket()))
            });
            if let Some((bytes, ticket)) = bytes {
                bg("save-library", move || {
                    if let Err(e) = store::write_in_order(&store::file("library.json"), &bytes, ticket) {
                        debug_log::warn("library", &format!("Couldn't save the library: {e}"));
                    }
                });
            }
        });
    }

    /// Writes library.json now (closing the app).
    pub fn save_now(&mut self) {
        if let Ok(bytes) = serde_json::to_vec(&self.state) {
            let _ = store::write_atomic(&store::file("library.json"), &bytes);
        }
    }

    fn index_state(&mut self) {
        self.favorite_ids = self.state.favorites.iter().cloned().collect();
        self.library_group_of.clear();
        for (i, g) in self.state.groups.iter().enumerate() {
            for id in &g.song_ids {
                self.library_group_of.insert(id.clone(), i);
            }
        }
        self.playlist_group_of = self
            .state
            .playlists
            .iter()
            .filter(|p| !p.groups.is_empty())
            .map(|p| {
                let mut m = HashMap::new();
                for (i, g) in p.groups.iter().enumerate() {
                    for id in &g.song_ids {
                        m.insert(id.clone(), i);
                    }
                }
                (p.id.clone(), m)
            })
            .collect();
    }

    fn recount_plays(&mut self) {
        let mut counts: HashMap<String, usize> = HashMap::new();
        let mut last: HashMap<String, i64> = HashMap::new();
        for p in &self.state.plays {
            let id = self.local_copy_of_server.get(&p.song).unwrap_or(&p.song);
            *counts.entry(id.clone()).or_default() += 1;
            let l = last.entry(id.clone()).or_default();
            *l = (*l).max(p.start);
        }
        self.play_counts = counts;
        self.last_played = last;
    }

    pub fn play_count(&self, s: &Song) -> usize {
        self.play_counts.get(&s.id).copied().unwrap_or(0)
    }

    // ---------------- Favorites ----------------

    pub fn is_favorite(&self, id: &str) -> bool {
        self.favorite_ids.contains(id)
    }
    pub fn is_favorite_album(&self, id: &str) -> bool {
        self.state.favorite_albums.contains(id)
    }
    pub fn is_favorite_artist(&self, name: &str) -> bool {
        self.state.favorite_artists.contains(&name_key(name))
    }

    pub fn set_favorite(&mut self, list: &[SongRef], on: bool) {
        let changed: Vec<SongRef> = list.iter().filter(|s| self.is_favorite(&s.id) != on).cloned().collect();
        if changed.is_empty() {
            return;
        }
        let ids: HashSet<String> = changed.iter().map(|s| s.id.clone()).collect();
        let new_first: Vec<String> = changed.iter().map(|s| s.id.clone()).collect();
        if !on {
            self.note_removed(crate::core::sync::FAVORITES_LIST, &new_first);
        }
        self.change(Change::Library, |s| {
            s.favorites.retain(|id| !ids.contains(id));
            if on {
                let mut v = new_first;
                v.append(&mut s.favorites);
                s.favorites = v;
            }
        });
        for s in &changed {
            crate::lastfm::love_if_wanted(s, on);
        }
        let what = if changed.len() == 1 { String::new() } else { format!("{} ", song_count(changed.len())) };
        snack(if on { format!("Added {what}to Favorite Songs") } else { format!("Removed {what}from Favorite Songs") });
    }

    pub fn toggle_favorite(&mut self, s: &SongRef) {
        let on = !self.is_favorite(&s.id);
        self.set_favorite(std::slice::from_ref(s), on);
    }

    pub fn toggle_favorite_album(&mut self, id: &str) {
        let on = !self.is_favorite_album(id);
        let id = id.to_string();
        self.change(Change::Library, |s| {
            if on {
                s.favorite_albums.insert(id);
            } else {
                s.favorite_albums.remove(&id);
            }
        });
    }

    pub fn toggle_favorite_artist(&mut self, name: &str) {
        let key = name_key(name);
        let on = !self.state.favorite_artists.contains(&key);
        self.change(Change::Library, |s| {
            if on {
                s.favorite_artists.insert(key);
            } else {
                s.favorite_artists.remove(&key);
            }
        });
    }

    pub fn favorite_songs(&self) -> Vec<SongRef> {
        self.songs_for(&self.state.favorites)
    }

    /// [shown] first, then the ids it doesn't show (songs not in the library right now).
    fn with_rest(&self, shown: Vec<String>, all: &[String]) -> Vec<String> {
        let set: HashSet<&str> = shown.iter().map(String::as_str).collect();
        let rest: Vec<String> = all.iter().filter(|id| !set.contains(id.as_str()) && !set.contains(self.canonical(id))).cloned().collect();
        let mut out = shown;
        out.extend(rest);
        out
    }

    /// Favorite Songs or a playlist in a new order (dragging; linked blocks already kept whole).
    pub fn set_list_order(&mut self, playlist_id: &str, shown: Vec<String>) {
        if playlist_id == FAVORITES {
            let order = self.with_rest(shown, &self.state.favorites);
            self.change(Change::Library, |s| s.favorites = order);
        } else if let Some(p) = self.playlist(playlist_id) {
            let order = self.with_rest(shown, &p.song_ids);
            let id = playlist_id.to_string();
            self.edit_playlist_with(&id, |p| p.song_ids = order);
        }
    }

    // ---------------- Links ----------------

    /// Links that apply when shuffling: a playlist's own first (they win), then library-wide ones.
    pub fn shuffle_groups(&self, playlist_id: Option<&str>) -> Vec<Vec<String>> {
        let own = playlist_id.and_then(|id| self.playlist(id)).map(|p| p.groups.clone()).unwrap_or_default();
        own.iter().chain(self.state.groups.iter()).map(|g| g.song_ids.clone()).collect()
    }

    pub fn groups_for(&self, playlist_id: Option<&str>) -> Vec<LinkGroup> {
        match playlist_id {
            None => self.state.groups.clone(),
            Some(id) => self.playlist(id).map(|p| p.groups.clone()).unwrap_or_default(),
        }
    }

    fn set_groups(&mut self, groups: Vec<LinkGroup>, playlist_id: Option<&str>) {
        let pid = playlist_id.map(str::to_string);
        self.change(Change::Library, move |s| match pid {
            None => s.groups = groups,
            Some(id) => {
                if let Some(p) = s.playlists.iter_mut().find(|p| p.id == id) {
                    p.groups = groups
                }
            }
        });
    }

    /// Links songs in the given order; a song is in one group at most (per playlist).
    pub fn link(&mut self, ids: &[String], playlist_id: Option<&str>) {
        let unique = crate::core::sync::distinct(ids.iter().cloned());
        if unique.len() < 2 {
            return;
        }
        let set: HashSet<&String> = unique.iter().collect();
        let mut groups: Vec<LinkGroup> = self
            .groups_for(playlist_id)
            .into_iter()
            .map(|mut g| {
                g.song_ids.retain(|id| !set.contains(id));
                g
            })
            .filter(|g| g.song_ids.len() >= 2)
            .collect();
        let n = unique.len();
        groups.push(LinkGroup { id: uuid::Uuid::new_v4().to_string(), song_ids: unique, color: None, name: None });
        let where_ = match playlist_id {
            None => " (everywhere)".to_string(),
            Some(id) => format!(" in playlist \"{}\"", self.playlist(id).map(|p| p.name.clone()).unwrap_or_default()),
        };
        self.set_groups(groups, playlist_id);
        debug_log::info("library", &format!("Linked {n} songs{where_}"));
        snack(format!("Linked {n} songs{}", if playlist_id.is_none() { "" } else { " in this playlist" }));
    }

    pub fn unlink(&mut self, group_id: &str, playlist_id: Option<&str>) {
        debug_log::info("library", &format!("Unlinked a group{}", if playlist_id.is_none() { "" } else { " (in a playlist)" }));
        let groups = self.groups_for(playlist_id).into_iter().filter(|g| g.id != group_id).collect();
        self.set_groups(groups, playlist_id);
        snack("Songs unlinked");
    }

    pub fn set_group_color(&mut self, group_id: &str, color: Option<i32>, playlist_id: Option<&str>) {
        let groups = self.groups_for(playlist_id).into_iter().map(|mut g| {
            if g.id == group_id {
                g.color = color
            }
            g
        });
        let groups = groups.collect();
        self.set_groups(groups, playlist_id);
    }

    /// Names a linked group by hand; None (or only spaces) goes back to the automatic name.
    pub fn rename_group(&mut self, group_id: &str, name: Option<String>, playlist_id: Option<&str>) {
        let name = name.map(|n| n.trim().to_string()).filter(|n| !n.is_empty());
        crate::debug_log::info("library", &format!("Renamed a linked group to {}", name.as_deref().map(|n| format!("\"{n}\"")).unwrap_or_else(|| "its automatic name".into())));
        let groups = self
            .groups_for(playlist_id)
            .into_iter()
            .map(|mut g| {
                if g.id == group_id {
                    g.name = name.clone();
                }
                g
            })
            .collect();
        self.set_groups(groups, playlist_id);
    }

    pub fn move_in_group(&mut self, group_id: &str, from: usize, to: usize, playlist_id: Option<&str>) {
        let groups = self
            .groups_for(playlist_id)
            .into_iter()
            .map(|mut g| {
                if g.id == group_id && from < g.song_ids.len() && to < g.song_ids.len() {
                    let x = g.song_ids.remove(from);
                    g.song_ids.insert(to, x);
                }
                g
            })
            .collect();
        self.set_groups(groups, playlist_id);
    }

    /// The group a song is in (a playlist's own links win).
    pub fn group(&self, song_id: &str, playlist_id: Option<&str>) -> Option<&LinkGroup> {
        if let Some(pid) = playlist_id {
            if let Some(i) = self.playlist_group_of.get(pid).and_then(|m| m.get(song_id)) {
                return self.playlist(pid).and_then(|p| p.groups.get(*i));
            }
        }
        self.library_group_of.get(song_id).and_then(|i| self.state.groups.get(*i))
    }

    /// A song with the rest of its linked group, in order.
    pub fn with_group(&self, s: &SongRef, playlist_id: Option<&str>) -> Vec<SongRef> {
        match self.group(&s.id, playlist_id) {
            Some(g) => self.songs_for(&g.song_ids),
            None => vec![s.clone()],
        }
    }

    /// Several songs to queue, each with its whole linked group.
    pub fn with_groups(&self, songs: &[SongRef], playlist_id: Option<&str>) -> Vec<SongRef> {
        let ids: Vec<String> = songs.iter().map(|s| s.id.clone()).collect();
        let order = crate::core::linked::with_groups(&ids, |id| self.group(id, playlist_id).map(|g| g.song_ids.clone()));
        self.songs_for(&order)
    }

    /// Shuffles keeping linked songs together; smart also spreads artists out.
    pub fn linked_shuffle(&self, list: &[SongRef], smart: bool, playlist_id: Option<&str>) -> Vec<SongRef> {
        let ids: Vec<String> = list.iter().map(|s| s.id.clone()).collect();
        let artists: Vec<String> = list.iter().map(|s| s.library_artist().to_string()).collect();
        // When each last played, so Smart Shuffle can lean towards what you haven't heard in a while.
        let last: Vec<i64> = list.iter().map(|s| self.last_played.get(&s.id).copied().unwrap_or(0)).collect();
        let order = linked_shuffle_ids(&ids, &artists, &self.shuffle_groups(playlist_id), smart, &last);
        let by_id: HashMap<&str, &SongRef> = list.iter().map(|s| (s.id.as_str(), s)).collect();
        order.iter().filter_map(|id| by_id.get(id.as_str()).map(|s| (*s).clone())).collect()
    }

    // ---------------- Playlists ----------------

    pub fn sorted_playlists(&self) -> Vec<&Playlist> {
        self.state.playlists.iter().filter(|p| p.favorite).chain(self.state.playlists.iter().filter(|p| !p.favorite)).collect()
    }

    pub fn playlist(&self, id: &str) -> Option<&Playlist> {
        self.state.playlists.iter().find(|p| p.id == id)
    }

    pub fn create_playlist(&mut self, name: &str, song_ids: &[String]) -> String {
        let name = if name.trim().is_empty() { "New Playlist".to_string() } else { name.trim().to_string() };
        let p = Playlist { id: uuid::Uuid::new_v4().to_string(), name: name.clone(), song_ids: crate::core::sync::distinct(song_ids.iter().cloned()), ..Default::default() };
        let id = p.id.clone();
        let n = p.song_ids.len();
        self.change(Change::Library, |s| s.playlists.push(p));
        debug_log::info("library", &format!("Created playlist \"{name}\" with {n} songs"));
        snack(format!("Created {name}"));
        id
    }

    pub fn delete_playlist(&mut self, id: &str) {
        let name = self.playlist(id).map(|p| p.name.clone()).unwrap_or_else(|| "playlist".into());
        self.change(Change::Library, |s| s.playlists.retain(|p| p.id != id));
        debug_log::info("library", &format!("Deleted playlist \"{name}\""));
        snack(format!("Deleted \"{name}\""));
    }

    fn edit_playlist_with(&mut self, id: &str, f: impl FnOnce(&mut Playlist)) {
        self.change(Change::Library, |s| {
            if let Some(p) = s.playlists.iter_mut().find(|p| p.id == id) {
                f(p)
            }
        });
    }

    pub fn add_to_playlist(&mut self, id: &str, ids: &[String]) {
        let Some(name) = self.playlist(id).map(|p| p.name.clone()) else { return };
        let had: HashSet<String> = self.playlist(id).map(|p| p.song_ids.iter().cloned().collect()).unwrap_or_default();
        let new: Vec<String> = crate::core::sync::distinct(ids.iter().filter(|x| !had.contains(*x)).cloned());
        let (n, already) = (new.len(), ids.len() - new.len());
        if n > 0 {
            self.edit_playlist_with(id, |p| p.song_ids.extend(new));
        }
        // Songs already in the playlist aren't added twice; say so, so none seem lost.
        let added = match n {
            0 => format!("Already in “{name}”"),
            1 => format!("Added 1 song to “{name}”"),
            _ => format!("Added {n} songs to “{name}”"),
        };
        snack(match already {
            0 => added,
            _ if n == 0 => added,
            1 => format!("{added} (1 was already there)"),
            _ => format!("{added} ({already} were already there)"),
        });
    }

    /// Remembers songs taken out of a list by hand, so a sync lets the removal through even when
    /// it's many songs at once (see `SyncMerge`'s safety net).
    fn note_removed(&mut self, list: &str, ids: &[String]) {
        let now = crate::model::now_ms();
        let keys: Vec<String> = ids.iter().filter_map(|id| crate::sync::key(self, id)).collect();
        self.removed.retain(|r| !(r.list == list && keys.contains(&r.song)));
        self.removed.extend(keys.into_iter().map(|song| crate::core::sync::SyncRemoval { list: list.to_string(), song, at: now }));
        let keep_from = now - crate::core::sync::REMOVAL_DAYS * 24 * 3600 * 1000;
        self.removed.retain(|r| r.at >= keep_from);
        let (removed, ticket) = (self.removed.clone(), store::ticket());
        crate::runtime::bg("save-removed", move || store::save_in_order(&removed, "sync_removed.json", ticket));
    }

    pub fn remove_from_playlist(&mut self, id: &str, ids: &HashSet<String>) {
        let list: Vec<String> = ids.iter().cloned().collect();
        self.note_removed(id, &list);
        debug_log::info("library", &format!("Removed {} songs from playlist \"{}\"", ids.len(), self.playlist(id).map(|p| p.name.as_str()).unwrap_or("")));
        self.edit_playlist_with(id, |p| p.song_ids.retain(|s| !ids.contains(s)));
    }

    /// Puts song [new] where [old] was in a playlist (a song that can't be found any more, swapped
    /// for the library's copy). If [new] is already in it, [old] just goes.
    pub fn replace_in_playlist(&mut self, id: &str, old: &str, new: &str) {
        self.note_removed(id, &[old.to_string()]);
        debug_log::info("library", &format!("Replaced a missing song in playlist \"{}\"", self.playlist(id).map(|p| p.name.as_str()).unwrap_or("")));
        let (old, new) = (old.to_string(), new.to_string());
        self.edit_playlist_with(id, |p| {
            let has_new = p.song_ids.contains(&new);
            if has_new {
                p.song_ids.retain(|s| *s != old);
            } else {
                for s in p.song_ids.iter_mut() {
                    if *s == old {
                        *s = new.clone();
                    }
                }
                p.song_ids = crate::core::sync::distinct(std::mem::take(&mut p.song_ids));
            }
        });
    }

    pub fn edit_playlist(&mut self, id: &str, name: &str, description: &str, art: Option<String>, remove_art: bool) {
        self.edit_playlist_with(id, |p| {
            if !name.trim().is_empty() {
                p.name = name.trim().to_string();
            }
            p.description = description.trim().to_string();
            if art.is_some() {
                p.art = art;
            } else if remove_art {
                p.art = None;
            }
        });
    }

    pub fn toggle_favorite_playlist(&mut self, id: &str) {
        self.edit_playlist_with(id, |p| p.favorite = !p.favorite);
    }

    // ---------------- Plays and History ----------------

    pub fn record_play(&mut self, s: &Song, started_at_sec: i64, length: f64) {
        let rec = PlayRecord { song: s.id.clone(), start: started_at_sec, length: length as i64 };
        self.change(Change::Listening, |st| st.plays.push(rec));
    }

    pub fn add_history(&mut self, s: &Song) {
        let e = HistoryEntry { song: s.id.clone(), at: now_ms() };
        self.change(Change::Listening, |st| {
            st.history.push(e);
            let extra = st.history.len().saturating_sub(500);
            st.history.drain(..extra);
        });
    }

    pub fn clear_history(&mut self) {
        self.change(Change::Listening, |st| {
            st.history.clear();
            st.history_cleared_at = now_ms();
        });
    }

    // ---------------- Lists ----------------

    pub fn recently_added(&self) -> Vec<SongRef> {
        let mut v = self.songs.clone();
        v.sort_by(|a, b| b.created.cmp(&a.created));
        v.truncate(100);
        v
    }
    pub fn most_played(&self) -> Vec<SongRef> {
        let mut v: Vec<SongRef> = self.songs.iter().filter(|s| self.play_count(s) > 0).cloned().collect();
        v.sort_by(|a, b| self.play_count(b).cmp(&self.play_count(a)));
        v
    }
    pub fn recently_played(&self) -> Vec<SongRef> {
        let mut v: Vec<SongRef> = self.songs.iter().filter(|s| self.last_played.contains_key(&s.id)).cloned().collect();
        v.sort_by(|a, b| self.last_played[&b.id].cmp(&self.last_played[&a.id]));
        v
    }
    pub fn never_played(&self) -> Vec<SongRef> {
        let v: Vec<SongRef> = self.songs.iter().filter(|s| !self.play_counts.contains_key(&s.id)).cloned().collect();
        sort_songs(v, SongSort::Artist)
    }

    /// The cover from the server (for a PC song, its server copy's), if there is one.
    pub fn cover_url(&self, s: &Song, size: u32) -> Option<String> {
        let c = self.server.as_ref()?;
        let art = s.cover_art.clone().or_else(|| self.server_copy_of_local.get(&s.id).and_then(|id| self.server_by_id.get(id)).and_then(|x| x.cover_art.clone()))?;
        Some(subsonic::cover_url(c, &art, size))
    }

    // ---------------- Music folders and the server ----------------

    pub fn change_music_folders(&mut self, list: Vec<String>) {
        self.music_folders = crate::core::sync::distinct(list);
        prefs::set_string("musicFolders", Some(&self.music_folders.join("\n")));
        notify(changed::SETTINGS);
        later(0, scan_local);
    }

    pub fn disconnect(&mut self) {
        self.server = None;
        store::delete("server.json");
        self.server_songs.clear();
        store::delete("server_library.json");
        crate::sync::reset();
        self.library_status = None;
        self.rebuild_library();
        notify(changed::SERVER);
    }
}

pub fn sort_songs(mut list: Vec<SongRef>, sort: SongSort) -> Vec<SongRef> {
    match sort {
        SongSort::Title => list.sort_by_cached_key(|s| name_key(&s.title)),
        SongSort::Recent => list.sort_by(|a, b| b.created.cmp(&a.created)),
        SongSort::Artist => list.sort_by_cached_key(|s| (name_key(s.library_artist()), s.year, name_key(&s.album), s.disc, s.track)),
    }
    list
}

pub fn sort_albums(list: &[Arc<Album>], sort: AlbumSort) -> Vec<Arc<Album>> {
    let mut v = list.to_vec();
    match sort {
        AlbumSort::Artist => {}
        AlbumSort::Newest => v.sort_by(|a, b| b.year.cmp(&a.year)),
        AlbumSort::Oldest => v.sort_by_key(|a| a.year),
        AlbumSort::Recent => v.sort_by(|a, b| b.created.cmp(&a.created)),
    }
    v
}

// ---------------- Background loading ----------------

/// Starts everything at launch: the PC scan, the server's library, offline checks, the Last.fm check.
pub fn start() {
    scan_local();
    if with(|a| a.server.is_some()) {
        sync_library(true);
    }
    crate::offline::start();
    // Scrobbles that waited while the PC was offline.
    later(15_000, crate::lastfm::flush);
    // A PC stays on for days: look for new Last.fm scrobbles every hour (fetched once a day).
    fn hourly() {
        crate::lastfm::refresh_if_due();
        later(60 * 60_000, hourly);
    }
    later(30_000, hourly);
}

/// Reads the PC's music folders again (new or changed files only).
pub fn scan_local() {
    let folders = with_mut(|a| {
        if a.local_scanning {
            // Folders changed (or a rescan was asked for) during a scan: once more after it.
            a.scan_again = true;
            return None;
        }
        a.local_scanning = true;
        a.scan_again = false;
        a.scan_done = 0;
        a.scan_total = 0;
        notify(changed::SCAN);
        Some(a.music_folders.clone())
    });
    let Some(folders) = folders else { return };
    let skip = crate::downloads::folder();
    bg_then(
        "scan",
        move || {
            let t0 = std::time::Instant::now();
            let progress = |done: usize, total: usize| {
                crate::runtime::ui(move || {
                    with_mut(|a| {
                        a.scan_done = done;
                        a.scan_total = total;
                    });
                    notify(changed::SCAN);
                })
            };
            let found = crate::local_music::scan(&folders, Some(&skip), &progress);
            debug_log::info("library", &format!("Read {} songs from {} PC folders in {} s", found.len(), folders.len(), t0.elapsed().as_secs()));
            found
        },
        |found| {
            with_mut(|a| {
                a.local_songs = found.into_iter().map(Arc::new).collect();
                a.local_scanning = false;
                a.rebuild_library();
                a.library_ready = true;
            });
            notify(changed::SCAN);
            if with(|a| a.scan_again) {
                scan_local();
            }
            crate::player::restore();
            crate::player::refresh_songs();
            crate::sync::sync();
        },
    );
}

/// Gets every song on the server again.
pub fn sync_library(quiet: bool) {
    let c = with_mut(|a| {
        let c = a.server.clone()?;
        if a.library_syncing {
            return None;
        }
        a.library_syncing = true;
        if !quiet {
            a.library_status = Some("Syncing…".into());
        }
        notify(changed::SERVER);
        Some(c)
    });
    let Some(c) = c else { return };
    let from = c.clone();
    bg_then(
        "server-library",
        move || {
            let t0 = std::time::Instant::now();
            let r = subsonic::all_songs(&c);
            if let Ok(found) = &r {
                debug_log::info("server", &format!("Song list read from the server: {} songs in {} s", found.len(), t0.elapsed().as_secs()));
                store::save(found, "server_library.json");
            }
            r
        },
        move |r| {
            // Disconnected (or connected to another server) meanwhile: these aren't its songs.
            let now = with(|a| a.server.clone());
            if now.as_ref() != Some(&from) {
                with_mut(|a| a.library_syncing = false);
                store::delete("server_library.json");
                notify(changed::SERVER);
                if now.is_some() {
                    sync_library(quiet);
                }
                return;
            }
            with_mut(|a| {
                a.library_syncing = false;
                match r {
                    Ok(found) => {
                        let n = found.len();
                        a.server_songs = found.into_iter().map(Arc::new).collect();
                        a.rebuild_library();
                        // Covers that weren't there before (no server yet, or offline) get another try.
                        crate::artwork::retry_missing();
                        if !quiet {
                            a.library_status = Some(format!("Up to date: {}.", song_count(n)));
                        }
                    }
                    Err(e) => {
                        debug_log::warn("server", &format!("Library sync failed ({e})"));
                        a.library_status = Some(e);
                    }
                }
            });
            notify(changed::SERVER);
            crate::player::refresh_songs();
            crate::sync::sync();
        },
    );
}

/// Connects to a server (checks it answers first).
pub fn connect(url: &str, user: &str, password: &str) {
    let c = subsonic::make_config(url, user, password);
    with_mut(|a| a.library_status = Some("Connecting…".into()));
    notify(changed::SERVER);
    bg_then(
        "connect",
        {
            let c = c.clone();
            move || subsonic::call(&c, "ping", &[]).map(|_| ())
        },
        move |r| match r {
            Ok(()) => {
                store::save(&c, "server.json");
                with_mut(|a| {
                    // Another server or user: a sync before its songs are here must not name this PC's songs by the old ones.
                    if a.server.as_ref().is_some_and(|old| (&old.url, &old.user) != (&c.url, &c.user)) {
                        store::delete("server_library.json");
                        a.server_songs.clear();
                        a.rebuild_library();
                    }
                    a.server = Some(c);
                });
                crate::sync::reset();
                sync_library(false);
            }
            Err(e) => {
                debug_log::warn("server", &format!("Couldn't connect ({e})"));
                with_mut(|a| a.library_status = Some(e));
                notify(changed::SERVER);
            }
        },
    );
}
