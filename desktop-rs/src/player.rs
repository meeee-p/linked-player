//! The player (port of Player.kt): a queue of songs played by libmpv. mpv's own playlist only ever
//! holds the playing song and the next one (preloaded, so songs follow each other without a gap);
//! the queue itself (linked shuffle, Up Next, repeat) lives here, as on the phones. Plays are
//! counted with the shared rule, History and Last.fm follow, and the queue is saved to resume.
//!
//! Sound: WASAPI shared mode by default; bit-perfect turns on WASAPI exclusive mode (volume, EQ
//! and leveling off). Ticks twice a second only while playing (every 2 s while minimized).

use crate::app::{self, FAVORITES};
use crate::core::linked;
use crate::core::shuffle::{counts_as_play, counts_as_scrobble};
use crate::debug_log;
use crate::model::*;
use crate::mpv::{self, Event, Mpv};
use crate::offline;
use crate::runtime::{changed, notify, snack, ui};
use crate::store::{self, prefs};
use crate::subsonic;
use serde::{Deserialize, Serialize};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::Duration;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Repeat {
    Off,
    All,
    One,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum QueueShuffle {
    Off,
    Shuffle,
    Smart,
}

/// Where the playing song comes from, for the pill in Now Playing.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Source {
    Local,
    Downloaded,
    Streaming,
}

impl Source {
    pub fn label(self) -> &'static str {
        match self {
            Source::Local => "On this PC",
            Source::Downloaded => "Downloaded",
            Source::Streaming => "Streaming",
        }
    }
}

/// An output device from mpv's list ("wasapi/{id}" and a readable name).
#[derive(Clone, Debug)]
pub struct AudioDevice {
    pub name: String,
    pub description: String,
}

#[derive(Clone)]
struct Resolved {
    url: String,
    from: SongRef,
    source: Source,
    quality: Option<StreamQuality>,
}

pub struct Player {
    mpv: Option<Arc<Mpv>>,
    pub available: bool,
    pub queue: Vec<SongRef>,
    pub index: usize,
    pub playing: bool,
    pub position: f64,
    pub duration: f64,
    /// How far ahead the stream has loaded, in seconds.
    pub buffered: f64,
    pub source: Source,
    pub stream_quality: Option<StreamQuality>,
    /// The copy that's playing: the song itself, or its better server copy.
    pub playing_from: Option<SongRef>,
    pub format_info: String,
    pub output_info: String,
    pub repeat: Repeat,
    pub shuffle: QueueShuffle,
    unshuffled: Option<Vec<SongRef>>,
    /// The playlist the queue came from (its own links count when shuffling).
    pub playlist_id: Option<String>,
    /// The page the queue was started from (set by the UI with [mark_from]), so that page's
    /// Shuffle button can show and change the shuffle; cleared whenever a new queue starts.
    pub from_page: Option<String>,
    /// Goes up when the queue changes (Up Next rebuilds its list only then).
    pub queue_rev: u64,

    pub volume: f64,
    pub bit_perfect: bool,
    /// "no", "track" or "album".
    pub leveling: String,
    pub devices: Vec<AudioDevice>,

    pub sleep_at: Option<i64>,
    pub sleep_at_end_of_song: bool,
    /// "End of linked group": the group's song ids; stops after its last song in the queue.
    pub sleep_at_end_of_group: Option<Vec<String>>,
    pub loop_a: Option<f64>,
    pub loop_b: Option<f64>,

    started_at: i64,
    played_seconds: f64,
    last_tick: f64,
    counted: bool,
    scrobbled: bool,
    in_history: bool,
    now_playing_sent: bool,
    tried_fallback: HashSet<String>,
    /// Songs that couldn't play, one after another ([MAX_FAILED]).
    failed_in_a_row: u32,

    /// mpv's playlist entry id → the queue index it plays.
    entries: HashMap<i64, usize>,
    pending_seek: Option<f64>,
    current_resolved: Option<Resolved>,
    /// What mpv has ready behind the playing song: its place in the queue and its id.
    next_loaded: Option<(usize, String)>,
    current_entry: Option<i64>,
    starting_song: Option<String>,
    starting_at: std::time::Instant,
    last_saved: i64,
    restored: bool,
    pub minimized: bool,
    ticker: Option<slint::Timer>,
    save_timer: Option<slint::Timer>,
}

thread_local! {
    static PLAYER: RefCell<Player> = RefCell::new(Player::new());
    static DEVICE: RefCell<String> = RefCell::new(prefs::string("audioDevice").unwrap_or_else(|| "auto".into()));
}

pub fn with<R>(f: impl FnOnce(&Player) -> R) -> R {
    PLAYER.with(|p| f(&p.borrow()))
}

fn with_mut<R>(f: impl FnOnce(&mut Player) -> R) -> R {
    PLAYER.with(|p| f(&mut p.borrow_mut()))
}

/// The output device ("auto" or mpv's name for it).
pub fn device() -> String {
    DEVICE.with(|d| d.borrow().clone())
}

fn fmt3(t: f64) -> String {
    format!("{t:.3}")
}

impl Player {
    fn new() -> Player {
        Player {
            mpv: None,
            available: true,
            queue: vec![],
            index: 0,
            playing: false,
            position: 0.0,
            duration: 0.0,
            buffered: 0.0,
            source: Source::Local,
            stream_quality: None,
            playing_from: None,
            format_info: String::new(),
            output_info: String::new(),
            repeat: Repeat::Off,
            shuffle: QueueShuffle::Off,
            unshuffled: None,
            playlist_id: None,
            from_page: None,
            queue_rev: 0,
            volume: prefs::double("volume", 80.0),
            bit_perfect: prefs::bool("bitPerfect", false),
            leveling: prefs::string("replaygain").unwrap_or_else(|| "no".into()),
            devices: vec![],
            sleep_at: None,
            sleep_at_end_of_song: false,
            sleep_at_end_of_group: None,
            loop_a: None,
            loop_b: None,
            started_at: 0,
            played_seconds: 0.0,
            last_tick: 0.0,
            counted: false,
            scrobbled: false,
            in_history: false,
            now_playing_sent: false,
            tried_fallback: HashSet::new(),
            failed_in_a_row: 0,
            entries: HashMap::new(),
            pending_seek: None,
            current_resolved: None,
            next_loaded: None,
            current_entry: None,
            starting_song: None,
            starting_at: std::time::Instant::now(),
            last_saved: 0,
            restored: false,
            minimized: false,
            ticker: None,
            save_timer: None,
        }
    }

    pub fn current(&self) -> Option<&SongRef> {
        self.queue.get(self.index)
    }

    pub fn up_next(&self) -> &[SongRef] {
        if self.index + 1 < self.queue.len() { &self.queue[self.index + 1..] } else { &[] }
    }

    /// When the sleep timer stops the music. One that ran out while nothing played is over: it
    /// used to stop the music the moment it was played again, a day later even.
    pub fn sleep_time(&self) -> Option<i64> {
        self.sleep_at.filter(|at| self.playing || *at > now_ms())
    }

    pub fn sleep_on(&self) -> bool {
        self.sleep_time().is_some() || self.sleep_at_end_of_song || self.sleep_at_end_of_group.is_some()
    }

    pub fn any_tool_on(&self) -> bool {
        self.sleep_on() || self.loop_a.is_some()
    }

    fn clear_sleep(&mut self) {
        self.sleep_at = None;
        self.sleep_at_end_of_song = false;
        self.sleep_at_end_of_group = None;
    }

    fn queue_changed(&mut self) {
        self.queue_rev += 1;
        notify(changed::QUEUE);
    }

    /// The sound settings mpv needs (also called when they change).
    fn apply_options(&self, m: &Mpv) {
        m.set("audio-exclusive", if self.bit_perfect { "yes" } else { "no" });
        m.set("audio-device", &device());
        m.set("replaygain", if self.bit_perfect { "no" } else { &self.leveling });
        // The playing song's own fallback gain follows a change at once.
        // (Only with mpv 0.38+, where each song brings its own; else it would stick to later songs.)
        if PER_FILE_OPTIONS.load(std::sync::atomic::Ordering::Relaxed) {
            let gain = self.current().map(|s| self.fallback_gain(s)).unwrap_or(0.0);
            m.set("replaygain-fallback", &format!("{gain:.2}"));
        }
        let af = if self.bit_perfect { String::new() } else { crate::equalizer::filter_chain() };
        m.set("af", &af);
        if self.bit_perfect {
            m.set("volume", "100");
        }
    }

    fn set_volume_now(&self) {
        if let Some(m) = &self.mpv {
            if !self.bit_perfect {
                m.set("volume", &format!("{}", self.volume as i64));
            }
        }
    }

    // ---------------- Loading songs into mpv ----------------

    /// A PC song plays from its file (unless the server has a better copy); a server song from its
    /// download, else streams.
    fn resolve(s: &SongRef, fallback: bool) -> Option<Resolved> {
        if s.is_local() {
            if !fallback {
                if let Some(better) = app::with(|a| a.better_server_copy(s)) {
                    if let Some(r) = Self::stream(&better, false) {
                        return Some(r);
                    }
                }
            }
            return s.path.as_ref().map(|p| Resolved { url: p.clone(), from: s.clone(), source: Source::Local, quality: None });
        }
        if let Some(f) = crate::downloads::file_for(&s.id) {
            return Some(Resolved { url: f.to_string_lossy().to_string(), from: s.clone(), source: Source::Downloaded, quality: None });
        }
        Self::stream(s, fallback)
    }

    fn stream(s: &SongRef, fallback: bool) -> Option<Resolved> {
        let (c, q) = app::with(|a| (a.server.clone(), a.quality));
        let c = c?;
        let q = if fallback { StreamQuality::High } else { q };
        Some(Resolved { url: subsonic::stream_url(&c, &s.id, q), from: s.clone(), source: Source::Streaming, quality: Some(q) })
    }

    fn next_index(&self) -> Option<usize> {
        if self.queue.is_empty() {
            None
        } else if self.repeat == Repeat::One {
            Some(self.index)
        } else if self.index + 1 < self.queue.len() {
            Some(self.index + 1)
        } else if self.repeat == Repeat::All {
            Some(0)
        } else {
            None
        }
    }

    /// Puts the current song (and the next behind it) into mpv.
    fn load(&mut self, play: bool, start_at: Option<f64>) {
        let Some(m) = self.mpv.clone() else {
            snack("Playback isn't available: libmpv is missing.");
            return;
        };
        let Some(song) = self.current().cloned() else { return };
        self.entries.clear();
        self.next_loaded = None;
        let Some(r) = Self::resolve(&song, self.tried_fallback.contains(&song.id)) else {
            snack(format!("Can't play {}: no server connected", song.title));
            self.started_song(&song);
            self.starting_song = None;
            self.stopped();
            return;
        };
        self.pending_seek = start_at;
        m.set("pause", if play { "no" } else { "yes" });
        load_file(&m, &r.url, "replace", self.fallback_gain(&song));
        self.current_resolved = Some(r);
        self.current_entry = self.remember_entry(self.index);
        self.append_next();
        self.started_song(&song);
        self.save_soon();
        self.playing = play;
        self.update_ticker();
    }

    /// The server's ReplayGain for a song (dB), handed to mpv as the gain for a file without tags
    /// (a converted stream loses them). 0 while leveling is off: mpv applies the fallback even then.
    /// Only ever turns a song down, like the phones: mpv doesn't know this file's loudest moment, so
    /// a boost could distort it.
    fn fallback_gain(&self, song: &Song) -> f64 {
        if self.bit_perfect {
            return 0.0;
        }
        crate::core::leveling::pick(&self.leveling, song.track_gain, song.album_gain).unwrap_or(0.0).min(0.0)
    }

    /// The id mpv gave the entry just added (the last in its playlist).
    fn remember_entry(&mut self, queue_index: usize) -> Option<i64> {
        let m = self.mpv.as_ref()?;
        let count: i64 = m.get("playlist-count")?.parse().ok()?;
        let id: i64 = m.get(&format!("playlist/{}/id", count - 1))?.parse().ok()?;
        self.entries.insert(id, queue_index);
        Some(id)
    }

    fn append_next(&mut self) {
        let Some(m) = self.mpv.clone() else { return };
        let Some(n) = self.next_index() else { return };
        let Some(s) = self.queue.get(n).cloned() else { return };
        let Some(r) = Self::resolve(&s, self.tried_fallback.contains(&s.id)) else { return };
        load_file(&m, &r.url, "append", self.fallback_gain(&s));
        self.remember_entry(n);
        self.next_loaded = Some((n, s.id.clone()));
    }

    /// The queue changed after the playing song: make sure the right song is loaded behind it.
    fn rebuild_next(&mut self) {
        let Some(m) = self.mpv.clone() else { return };
        if m.get("idle-active").as_deref() == Some("yes") {
            return;
        }
        // The playing song may have a new place in the queue (reshuffled).
        let cur = self.current_entry;
        if let Some(c) = cur {
            self.entries.insert(c, self.index);
        }
        let next = self.next_index().and_then(|i| self.queue.get(i).map(|s| (i, s.id.as_str())));
        if next_is_ready(&self.next_loaded, next) {
            return;
        }
        self.reload_next();
    }

    /// Loads the next song again behind the playing one (another song, or with other settings).
    fn reload_next(&mut self) {
        let Some(m) = self.mpv.clone() else { return };
        let cur = self.current_entry;
        // Keep only the playing song in mpv's playlist, then add the right next one.
        m.command(&["playlist-clear"]);
        self.entries.retain(|k, _| Some(*k) == cur);
        self.next_loaded = None;
        self.append_next();
    }

    fn started_song(&mut self, s: &SongRef) {
        self.started_at = now_ms() / 1000;
        self.played_seconds = 0.0;
        self.last_tick = 0.0;
        self.counted = false;
        self.scrobbled = false;
        self.in_history = false;
        self.now_playing_sent = false;
        self.position = 0.0;
        self.duration = s.duration;
        self.buffered = 0.0;
        let r = self.current_resolved.clone();
        self.source = r.as_ref().map(|r| r.source).unwrap_or(if s.is_local() { Source::Local } else { Source::Streaming });
        self.stream_quality = r.as_ref().and_then(|r| r.quality);
        self.playing_from = Some(r.map(|r| r.from).unwrap_or_else(|| s.clone()));
        // Logged once the file is loaded, with how long that took.
        self.starting_song = Some(format!(
            "\"{}\" ({}{})",
            s.title,
            self.source.label(),
            self.stream_quality.map(|q| format!(", {}", q.name())).unwrap_or_default()
        ));
        self.starting_at = std::time::Instant::now();
        self.format_info.clear();
        self.output_info.clear();
        self.clear_loop();
        notify(changed::PLAYBACK | changed::POSITION | changed::QUEUE);
    }

    fn clear_loop(&mut self) {
        self.loop_a = None;
        self.loop_b = None;
        if let Some(m) = &self.mpv {
            m.set("ab-loop-a", "no");
            m.set("ab-loop-b", "no");
        }
    }

    fn seek_to(&mut self, seconds: f64) {
        let t = seconds.max(0.0);
        if let Some(m) = &self.mpv {
            m.command(&["seek", &fmt3(t), if self.source == Source::Streaming { "absolute" } else { "absolute+exact" }]);
        }
        self.position = t;
        self.last_tick = t;
        notify(changed::POSITION);
    }

    fn pause_now(&mut self) {
        if let Some(m) = &self.mpv {
            m.set("pause", "yes");
        }
        self.save();
    }

    // ---------------- Ticking (only while playing) ----------------

    /// The song on show can't play. mpv stops too: it would go on with the song before, or with
    /// the next one, which it already has.
    fn stopped(&mut self) {
        if let Some(m) = &self.mpv {
            m.command(&["stop"]);
        }
        self.entries.clear();
        self.next_loaded = None;
        self.current_entry = None;
        self.current_resolved = None;
        self.playing = false;
        self.update_ticker();
        notify(changed::PLAYBACK);
    }

    fn update_ticker(&mut self) {
        if !self.playing {
            self.ticker = None;
            return;
        }
        if self.ticker.is_none() && self.sleep_at.is_some_and(|at| at <= now_ms()) {
            self.sleep_at = None;
            self.set_volume_now(); // it may have been fading out
        }
        let every = if self.minimized { 2000 } else { 500 };
        if let Some(t) = &self.ticker {
            if t.interval() == Duration::from_millis(every) {
                return;
            }
        }
        let t = slint::Timer::default();
        t.start(slint::TimerMode::Repeated, Duration::from_millis(every), tick);
        self.ticker = Some(t);
    }

    // ---------------- Resume where you left off ----------------

    fn save_soon(&mut self) {
        let t = slint::Timer::default();
        t.start(slint::TimerMode::SingleShot, Duration::from_millis(1000), || with_mut(|p| p.save()));
        self.save_timer = Some(t);
    }

    fn to_save(&self) -> Saved {
        Saved {
            ids: self.queue.iter().map(|s| s.id.clone()).collect(),
            index: self.index,
            position: self.position,
            repeat: format!("{:?}", self.repeat),
            shuffle: format!("{:?}", self.shuffle),
            playlist_id: self.playlist_id.clone(),
            original: self.unshuffled.as_ref().map(|u| u.iter().map(|s| s.id.clone()).collect()),
        }
    }

    fn save(&mut self) {
        self.last_saved = now_ms();
        let saved = self.to_save();
        let ticket = store::ticket();
        crate::runtime::bg("save-queue", move || store::save_in_order(&saved, "queue.json", ticket));
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Saved {
    ids: Vec<String>,
    index: usize,
    position: f64,
    repeat: String,
    shuffle: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    playlist_id: Option<String>,
    /// The queue before it was shuffled, for turning shuffle off.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    original: Option<Vec<String>>,
}

// ---------------- Starting ----------------

pub fn start() {
    let Some(m) = Mpv::create() else {
        debug_log::error("player", "libmpv-2.dll couldn't be loaded: no playback");
        with_mut(|p| p.available = false);
        return;
    };
    for (k, v) in [
        ("vo", "null"),
        ("video", "no"),
        ("audio-display", "no"),
        ("terminal", "no"),
        ("config", "no"),
        ("input-default-bindings", "no"),
        ("ytdl", "no"),
        ("idle", "yes"),
        ("keep-open", "no"),
        ("prefetch-playlist", "yes"),
        ("gapless-audio", "weak"),
        // Network streams only: a song on the PC is read as it plays, not held in memory.
        ("cache", "auto"),
        // A song on the PC is read 10 s ahead (reading more only held it in memory: ~107 MB for a
        // 15-minute 24-bit FLAC on the owner's PC). Streams load much further ahead, per file: see
        // `load_file`.
        ("demuxer-max-bytes", "200MiB"),
        ("demuxer-readahead-secs", "10"),
        ("ao", if cfg!(windows) { "wasapi" } else { "pulse,alsa,null" }),
        ("volume-max", "100"),
        ("replaygain-clip", "no"),
    ] {
        m.option(k, v);
    }
    m.option("user-agent", crate::http::USER_AGENT);
    if m.initialize() < 0 {
        debug_log::error("player", "libmpv didn't start: no playback");
        with_mut(|p| p.available = false);
        return;
    }
    let m = Arc::new(m);
    with_mut(|p| {
        p.apply_options(&m);
        p.mpv = Some(m.clone());
        p.set_volume_now();
    });
    m.observe("pause", mpv::FORMAT_FLAG, 1);
    m.observe("duration", mpv::FORMAT_DOUBLE, 2);
    let events = m.clone();
    crate::runtime::bg("mpv-events", move || event_loop(&events));
    refresh_devices();
}

/// After a sound setting changed: apply it now (the output is reopened when the mode changes).
pub fn apply_audio_settings(reopen: bool) {
    with(|p| {
        if let Some(m) = &p.mpv {
            p.apply_options(m);
            p.set_volume_now();
            if reopen {
                m.command(&["ao-reload"]);
            }
        }
    });
}

/// The next song is already loaded behind the playing one, with the leveling it had then.
fn level_next() {
    with_mut(|p| {
        if p.next_loaded.is_some() {
            p.reload_next();
        }
    });
}

pub fn change_bit_perfect(on: bool) {
    with_mut(|p| p.bit_perfect = on);
    prefs::set_bool("bitPerfect", on);
    apply_audio_settings(true);
    level_next();
    notify(changed::SETTINGS | changed::PLAYBACK);
}

pub fn change_device(name: &str) {
    DEVICE.with(|d| *d.borrow_mut() = name.to_string());
    prefs::set_string("audioDevice", Some(name));
    // Its own EQ, if "Equalizer per output" is on.
    crate::equalizer::switch_device(name);
    apply_audio_settings(true);
    notify(changed::SETTINGS);
}

pub fn change_leveling(mode: &str) {
    with_mut(|p| p.leveling = mode.to_string());
    prefs::set_string("replaygain", Some(mode));
    apply_audio_settings(false);
    level_next();
    notify(changed::SETTINGS);
}

pub fn change_volume(v: f64) {
    with_mut(|p| {
        p.volume = v.clamp(0.0, 100.0);
        p.set_volume_now();
    });
    notify(changed::PLAYBACK);
}

/// Saves the volume (once the slider is let go; dragging only changes the sound).
pub fn save_volume() {
    prefs::set_double("volume", with(|p| p.volume));
}

pub fn refresh_devices() {
    let json = with(|p| p.mpv.as_ref().and_then(|m| m.get("audio-device-list")));
    let Some(json) = json else { return };
    let list: Vec<AudioDevice> = serde_json::from_str::<serde_json::Value>(&json)
        .ok()
        .map(|v| subsonic::arr(Some(&v)).into_iter().map(|d| AudioDevice { name: subsonic::s(d, "name"), description: subsonic::s(d, "description") }).collect())
        .unwrap_or_default();
    with_mut(|p| p.devices = list);
    notify(changed::SETTINGS);
}

// ---------------- Starting playback ----------------

pub fn play(all: Vec<SongRef>, start_at: usize, playlist_id: Option<String>) {
    play_from(all, start_at, playlist_id, true);
}

/// `play`, where `group_from_top` false starts right at the song even in the middle of a linked
/// group ("Play from Here").
pub fn play_from(all: Vec<SongRef>, start_at: usize, playlist_id: Option<String>, group_from_top: bool) {
    // Offline: leave out what can't play now, starting from the song that was clicked (or the next
    // one that can play).
    let start_at = all.iter().take(start_at).filter(|s| offline::can_play(s)).count();
    let any = !all.is_empty();
    let songs = offline::playable(all);
    if songs.is_empty() {
        if any {
            snack("Offline: none of these songs are on this PC.");
        }
        return;
    }
    // A linked group always plays from its first song (as on the phones).
    let gid = playlist_id.as_deref().filter(|id| *id != FAVORITES).map(str::to_string);
    let ids: Vec<String> = songs.iter().map(|s| s.id.clone()).collect();
    let start_at = start_at.min(songs.len() - 1);
    let (order, from) = if group_from_top {
        app::with(|a| linked::arrange(&ids, start_at, |id: &String| a.group(id, gid.as_deref()).map(|g| g.song_ids.clone())))
    } else {
        (ids.clone(), start_at)
    };
    let by_id: HashMap<&str, &SongRef> = songs.iter().map(|s| (s.id.as_str(), s)).collect();
    let queue: Vec<SongRef> = order.iter().filter_map(|id| by_id.get(id.as_str()).map(|s| (*s).clone())).collect();
    with_mut(|p| {
        p.index = from.min(queue.len().saturating_sub(1));
        p.queue = queue;
        p.shuffle = QueueShuffle::Off;
        p.unshuffled = None;
        p.playlist_id = playlist_id;
        p.from_page = None;
        p.queue_changed();
        p.load(true, None);
    });
}

/// Notes that the queue just started came from the page [key] (see `Player::from_page`).
pub fn mark_from(key: String) {
    with_mut(|p| p.from_page = Some(key));
    notify(changed::PLAYBACK);
}

/// Shuffles keeping linked songs together (smart: artists spread out) and plays.
pub fn shuffle_play(all: Vec<SongRef>, smart: Option<bool>, playlist_id: Option<String>) {
    let any = !all.is_empty();
    let songs = offline::playable(all);
    if songs.is_empty() {
        if any {
            snack("Offline: none of these songs are on this PC.");
        }
        return;
    }
    let smart = smart.unwrap_or_else(|| app::with(|a| a.smart_shuffle));
    let queue = app::with(|a| a.linked_shuffle(&songs, smart, playlist_id.as_deref()));
    with_mut(|p| {
        p.queue = queue;
        p.index = 0;
        p.unshuffled = Some(songs);
        p.shuffle = if smart { QueueShuffle::Smart } else { QueueShuffle::Shuffle };
        p.playlist_id = playlist_id;
        p.from_page = None;
        p.queue_changed();
        p.load(true, None);
    });
}

pub fn play_next(all: Vec<SongRef>) {
    let songs = offline::playable(all);
    if songs.is_empty() {
        return;
    }
    if with(|p| p.queue.is_empty()) {
        play(songs, 0, None);
        return;
    }
    let n = songs.len();
    with_mut(|p| {
        let at = p.index + 1;
        p.queue.splice(at..at, songs.iter().cloned());
        if let Some(u) = &mut p.unshuffled {
            u.extend(songs);
        }
        p.rebuild_next();
        p.save_soon();
        p.queue_changed();
    });
    snack(if n == 1 { "Playing next".to_string() } else { format!("{n} songs playing next") });
}

pub fn add_to_queue(all: Vec<SongRef>) {
    let songs = offline::playable(all);
    if songs.is_empty() {
        return;
    }
    if with(|p| p.queue.is_empty()) {
        play(songs, 0, None);
        return;
    }
    let n = songs.len();
    with_mut(|p| {
        p.queue.extend(songs.iter().cloned());
        if let Some(u) = &mut p.unshuffled {
            u.extend(songs);
        }
        p.rebuild_next();
        p.save_soon();
        p.queue_changed();
    });
    snack(if n == 1 { "Added to queue".to_string() } else { format!("Added {n} songs to queue") });
}

pub fn jump_to_up_next(offset: usize) {
    with_mut(|p| {
        let target = p.index + 1 + offset;
        if target < p.queue.len() {
            p.index = target;
            p.load(true, None);
        }
    });
}

/// Plays the queue's song at [i] (Now Playing's linked group strip).
pub fn jump_to_index(i: usize) {
    with_mut(|p| {
        if i < p.queue.len() && i != p.index {
            p.index = i;
            p.load(true, None);
        }
    });
}

/// Plays the queue's song at [i] from `seconds` in (dragging Now Playing's linked group bar).
pub fn jump_to_index_at(i: usize, seconds: f64) {
    with_mut(|p| {
        if i == p.index {
            p.seek_to(seconds);
        } else if i < p.queue.len() {
            p.index = i;
            p.load(true, if seconds > 1.0 { Some(seconds) } else { None });
        }
    });
}

/// Plays a song again from History: it goes right after the playing one and starts, and the
/// rest of the queue stays (as on the phones).
pub fn play_from_history(s: SongRef) {
    if with(|p| p.queue.is_empty()) {
        play(vec![s], 0, None);
        return;
    }
    with_mut(|p| {
        let at = p.index + 1;
        p.queue.insert(at, s.clone());
        if let Some(u) = &mut p.unshuffled {
            u.push(s);
        }
        p.index = at;
        p.load(true, None);
        p.save_soon();
        p.queue_changed();
    });
}

pub fn remove_from_up_next(offset: usize) {
    with_mut(|p| {
        let i = p.index + 1 + offset;
        if i >= p.queue.len() {
            return;
        }
        let removed = p.queue.remove(i);
        if let Some(u) = &mut p.unshuffled {
            u.retain(|s| s.id != removed.id);
        }
        p.rebuild_next();
        p.save_soon();
        p.queue_changed();
    });
}

pub fn move_in_up_next(from: usize, to: usize) {
    with_mut(|p| {
        let base = p.index + 1;
        let n = p.queue.len().saturating_sub(base);
        if from >= n || to >= n || from == to {
            return;
        }
        let x = p.queue.remove(base + from);
        p.queue.insert(base + to, x);
        p.rebuild_next();
        p.save_soon();
        p.queue_changed();
    });
}

/// Links the Up Next songs at [offsets] (in the order picked) everywhere, and gathers them in the
/// queue right after the first one picked, as on the Android phone.
pub fn link_in_up_next(offsets: &[usize]) {
    let rest: Vec<SongRef> = with(|p| p.up_next().to_vec());
    let picked: Vec<usize> = crate::core::sync::distinct(offsets.iter().copied()).into_iter().filter(|i| *i < rest.len()).collect();
    if picked.len() < 2 {
        snack("Select at least 2 songs to link");
        return;
    }
    let ids: Vec<String> = picked.iter().map(|i| rest[*i].id.clone()).collect();
    app::with_mut(|a| a.link(&ids, None));
    let gathered = linked::queue_gather_items(&rest, &picked);
    with_mut(|p| {
        p.queue.truncate(p.index + 1);
        p.queue.extend(gathered);
        p.rebuild_next();
        p.save_soon();
        p.queue_changed();
    });
}

// ---------------- Controls ----------------

pub fn toggle() {
    if with(|p| p.playing) {
        pause()
    } else {
        resume()
    }
}

pub fn resume() {
    with_mut(|p| {
        let Some(m) = p.mpv.clone() else { return };
        if p.current().is_none() {
            return;
        }
        if m.get("idle-active").as_deref() == Some("yes") {
            let at = Some(p.position).filter(|t| *t > 1.0);
            p.load(true, at);
            return;
        }
        m.set("pause", "no");
    });
}

pub fn pause() {
    with_mut(|p| p.pause_now());
}

pub fn next() {
    with_mut(|p| {
        if p.queue.is_empty() {
            return;
        }
        let target = if p.index + 1 < p.queue.len() {
            p.index + 1
        } else if p.repeat == Repeat::All {
            0
        } else {
            return;
        };
        p.index = target;
        p.load(true, None);
    });
}

/// Back to the start of the song, or the previous song in its first 3 seconds.
pub fn previous() {
    with_mut(|p| {
        if p.position > 3.0 || p.index == 0 {
            p.seek_to(0.0);
            return;
        }
        p.index -= 1;
        p.load(true, None);
    });
}

pub fn seek(seconds: f64) {
    with_mut(|p| p.seek_to(seconds));
}

pub fn cycle_repeat() {
    with_mut(|p| {
        p.repeat = match p.repeat {
            Repeat::Off => Repeat::All,
            Repeat::All => Repeat::One,
            Repeat::One => Repeat::Off,
        };
        p.rebuild_next();
        p.save_soon();
        notify(changed::PLAYBACK);
    });
}

/// Up Next's shuffle: reshuffles what's after the playing song (the rest of its linked group stays
/// right after it), or puts the queue back.
pub fn change_shuffle(mode: QueueShuffle) {
    let Some(playing) = with(|p| p.current().cloned()) else {
        with_mut(|p| p.shuffle = mode);
        notify(changed::PLAYBACK);
        return;
    };
    if mode == QueueShuffle::Off {
        with_mut(|p| {
            if let Some(original) = p.unshuffled.take() {
                if let Some(at) = original.iter().position(|s| s.id == playing.id) {
                    p.queue = original[at..].to_vec();
                    p.index = 0;
                }
            }
        });
    } else {
        let (rest, pid) = with(|p| (p.up_next().to_vec(), p.playlist_id.clone()));
        let group_rest: Vec<String> = app::with(|a| {
            a.group(&playing.id, pid.as_deref())
                .map(|g| g.song_ids.iter().skip_while(|id| **id != playing.id).skip(1).cloned().collect())
                .unwrap_or_default()
        });
        let mut stay: Vec<SongRef> = rest.iter().filter(|s| group_rest.contains(&s.id)).cloned().collect();
        stay.sort_by_key(|s| group_rest.iter().position(|id| *id == s.id));
        let others: Vec<SongRef> = rest.iter().filter(|s| !group_rest.contains(&s.id)).cloned().collect();
        let shuffled = app::with(|a| a.linked_shuffle(&others, mode == QueueShuffle::Smart, pid.as_deref()));
        with_mut(|p| {
            if p.unshuffled.is_none() {
                p.unshuffled = Some(p.queue.clone());
            }
            let mut q = vec![playing.clone()];
            q.extend(stay);
            q.extend(shuffled);
            p.queue = q;
            p.index = 0;
        });
    }
    with_mut(|p| {
        p.shuffle = mode;
        p.rebuild_next();
        p.save_soon();
        p.queue_changed();
        notify(changed::PLAYBACK);
    });
}

// Sleep timer and A–B loop
pub fn sleep(minutes: i64) {
    with_mut(|p| {
        p.clear_sleep();
        p.sleep_at = Some(now_ms() + minutes * 60_000);
    });
    notify(changed::PLAYBACK);
}
pub fn sleep_at_end_of_song() {
    with_mut(|p| {
        p.clear_sleep();
        p.sleep_at_end_of_song = true;
    });
    notify(changed::PLAYBACK);
}
pub fn sleep_at_end_of_group(song_ids: Vec<String>) {
    with_mut(|p| {
        p.clear_sleep();
        p.sleep_at_end_of_group = Some(song_ids);
    });
    notify(changed::PLAYBACK);
}
pub fn cancel_sleep() {
    with_mut(|p| {
        p.clear_sleep();
        p.set_volume_now();
    });
    notify(changed::PLAYBACK);
}

pub fn set_loop_point() {
    with_mut(|p| {
        let Some(m) = p.mpv.clone() else { return };
        if p.loop_a.is_none() {
            p.loop_a = Some(p.position);
            m.set("ab-loop-a", &fmt3(p.position));
        } else if p.loop_b.is_none() && p.position > p.loop_a.unwrap_or(0.0) + 1.0 {
            p.loop_b = Some(p.position);
            m.set("ab-loop-b", &fmt3(p.position));
        } else {
            p.clear_loop();
        }
    });
    notify(changed::PLAYBACK);
}

pub fn clear_loop() {
    with_mut(|p| p.clear_loop());
    notify(changed::PLAYBACK);
}

pub fn set_minimized(on: bool) {
    with_mut(|p| {
        if p.minimized != on {
            p.minimized = on;
            p.update_ticker();
        }
    });
}

// ---------------- mpv's events ----------------

fn event_loop(m: &Mpv) {
    loop {
        match m.wait_event(-1.0) {
            Event::Shutdown => return,
            Event::None | Event::Other => {}
            Event::Flag(1, paused) => ui(move || {
                with_mut(|p| {
                    // mpv starts out "not paused" with nothing to play.
                    p.playing = !paused && p.current().is_some();
                    if paused {
                        p.save();
                        p.last_tick = p.position;
                    }
                    p.update_ticker();
                });
                notify(changed::PLAYBACK);
            }),
            Event::Double(2, dur) => ui(move || {
                with_mut(|p| {
                    if dur > 0.0 {
                        p.duration = dur
                    }
                });
                notify(changed::POSITION);
            }),
            Event::Flag(..) | Event::Double(..) => {}
            Event::StartFile(entry) => ui(move || started_entry(entry)),
            Event::FileLoaded => ui(file_loaded),
            Event::AudioReconfig => ui(read_formats),
            Event::EndFile { entry, reason } => ui(move || ended_entry(entry, reason)),
        }
    }
}

/// Whether mpv already has the right song behind the playing one. The place alone isn't enough: a
/// song put in with Play Next takes the place of the one that was next (the old one then played).
fn next_is_ready(loaded: &Option<(usize, String)>, next: Option<(usize, &str)>) -> bool {
    match (loaded, next) {
        (Some((i, id)), Some((n, song))) => *i == n && id == song,
        _ => false,
    }
}

/// mpv moved on to the entry behind the playing one: the next song started, with no gap.
fn started_entry(entry: i64) {
    with_mut(|p| {
        if Some(entry) == p.current_entry {
            return; // the song loadfile just started
        }
        let Some(&i) = p.entries.get(&entry) else { return };
        if p.next_loaded.as_ref().map(|n| n.0) != Some(i) {
            return;
        }
        p.current_entry = Some(entry);
        let group_ends = p.sleep_at_end_of_group.as_ref().is_some_and(|g| {
            p.current().is_none_or(|cur| crate::core::linked::stops_after(&cur.id, p.queue.get(i).map(|s| &s.id), g))
        });
        if p.sleep_at_end_of_song || group_ends {
            p.clear_sleep();
            if let Some(m) = &p.mpv {
                m.set("pause", "yes");
            }
        }
        p.index = i;
        let Some(s) = p.current().cloned() else { return };
        p.current_resolved = Player::resolve(&s, p.tried_fallback.contains(&s.id));
        p.next_loaded = None;
        p.entries.retain(|k, _| *k == entry);
        p.started_song(&s);
        if let Some(m) = &p.mpv {
            m.command(&["playlist-clear"]);
        }
        p.append_next();
        p.save_soon();
    });
}

/// Whether this libmpv takes per-file options (0.38+); cleared the first time it refuses them.
static PER_FILE_OPTIONS: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(true);

/// Loads a song into mpv. A stream loads up to 10 minutes ahead (capped at 200 MB), so the network
/// can rest between bursts and seeking back is instant; a file on the PC uses the 10 s default.
/// Per-file options need mpv 0.38 (`loadfile <url> <flags> <index> <options>`); an older libmpv
/// refuses them, and then the song loads without. Every song also gets its own
/// `replaygain-fallback` (see `Player::fallback_gain`), so one song's never carries over.
fn load_file(m: &mpv::Mpv, url: &str, flag: &str, gain: f64) {
    let stream = url.starts_with("http://") || url.starts_with("https://");
    let mut options = format!("replaygain-fallback={gain:.2}");
    if stream {
        options.push_str(",demuxer-readahead-secs=600");
    }
    if m.command(&["loadfile", url, flag, "-1", &options]) >= 0 {
        return;
    }
    PER_FILE_OPTIONS.store(false, std::sync::atomic::Ordering::Relaxed);
    m.command(&["loadfile", url, flag]);
}

fn file_loaded() {
    let seek = with_mut(|p| {
        p.failed_in_a_row = 0;
        if let Some(s) = p.starting_song.take() {
            let ms = p.starting_at.elapsed().as_millis();
            if p.playing {
                debug_log::info("player", &format!("Playing {s}, started in {ms} ms"));
            } else {
                debug_log::info("player", &format!("Loaded {s} paused, ready in {ms} ms"));
            }
        }
        p.pending_seek.take()
    });
    if let Some(t) = seek {
        seek_now(t);
    }
    read_formats();
}

fn seek_now(t: f64) {
    with_mut(|p| p.seek_to(t));
}

fn khz(rate: i64) -> String {
    let k = rate as f64 / 1000.0;
    if k.fract() == 0.0 { format!("{} kHz", k as i64) } else { format!("{k} kHz") }
}

fn read_formats() {
    with_mut(|p| {
        let Some(m) = p.mpv.clone() else { return };
        let codec = m.get("audio-codec-name").unwrap_or_default().to_uppercase();
        let rate: i64 = m.get("audio-params/samplerate").and_then(|x| x.parse().ok()).unwrap_or(0);
        let fmt = m.get("audio-params/format").unwrap_or_default();
        let out_rate: i64 = m.get("audio-out-params/samplerate").and_then(|x| x.parse().ok()).unwrap_or(0);
        let out_fmt = m.get("audio-out-params/format").unwrap_or_default();
        let parts: Vec<String> = [codec, if rate > 0 { khz(rate) } else { String::new() }, fmt].into_iter().filter(|x| !x.trim().is_empty()).collect();
        p.format_info = parts.join(" · ");
        p.output_info = if out_rate > 0 { format!("{} · {} · {out_fmt}", if p.bit_perfect { "Exclusive" } else { "Shared" }, khz(out_rate)) } else { String::new() };
    });
    notify(changed::PLAYBACK);
}

/// Songs that can fail one after another before the player stops. (The server went away: without
/// this, it ran through the whole queue, and round and round with Repeat All.)
const MAX_FAILED: u32 = 5;

fn ended_entry(entry: i64, reason: i32) {
    let skip = with_mut(|p| {
        let i = p.entries.get(&entry).copied();
        // A stream that stopped well before the end (connection dropped): worth knowing.
        if reason == mpv::END_EOF && i == Some(p.index) && p.source == Source::Streaming {
            if let Some(s) = p.queue.get(p.index) {
                if s.duration > 30.0 && p.position > 3.0 && p.position < s.duration - 10.0 {
                    debug_log::warn("player", &format!("Stream of \"{}\" ended early at {} of {}", s.title, format_time(p.position), format_time(s.duration)));
                }
            }
        }
        if reason == mpv::END_ERROR {
            let Some(i) = i else { return false };
            let Some(s) = p.queue.get(i).cloned() else { return false };
            let can_fall_back = !p.tried_fallback.contains(&s.id) && !s.is_local();
            debug_log::warn("player", &format!("\"{}\" couldn't play{}", s.title, if can_fall_back { "; trying MP3 instead" } else { "" }));
            if can_fall_back {
                p.tried_fallback.insert(s.id.clone());
                if i == p.index {
                    p.load(true, None)
                } else {
                    p.next_loaded = None; // the same song again, but as MP3
                    p.rebuild_next()
                }
            } else if i == p.index {
                crate::offline::check();
                p.failed_in_a_row += 1;
                let more = p.index + 1 < p.queue.len() || p.repeat == Repeat::All;
                if more && p.failed_in_a_row < MAX_FAILED {
                    snack(format!("Couldn't play {}", s.title));
                    return true;
                }
                snack(if p.failed_in_a_row > 1 { "Stopped: several songs in a row couldn't play".to_string() } else { format!("Couldn't play {}", s.title) });
                p.failed_in_a_row = 0;
                p.stopped();
            }
            return false;
        }
        // The last song ended with nothing behind it: stay on it, ready to play again. A sleep
        // timer for the end of the song (or its group) has done its job.
        if reason == mpv::END_EOF && i == Some(p.index) && p.next_loaded.is_none() {
            p.sleep_at_end_of_song = false;
            p.sleep_at_end_of_group = None;
            p.load(false, None);
            notify(changed::PLAYBACK);
        }
        false
    });
    if skip {
        next();
    }
}

// ---------------- Twice a second, while playing ----------------

fn tick() {
    enum After {
        Nothing,
        /// A play to count and/or send to Last.fm.
        Count { song: SongRef, at: i64, length: f64, count: bool, scrobble: bool },
    }
    let mut history: Option<SongRef> = None;
    let mut now_playing: Option<SongRef> = None;
    let after = with_mut(|p| {
        let Some(m) = p.mpv.clone() else { return After::Nothing };
        let Some(s) = p.current().cloned() else { return After::Nothing };
        let Some(t) = m.get_f64("time-pos") else { return After::Nothing };
        p.position = t;
        if p.source == Source::Streaming {
            if let Some(b) = m.get_f64("demuxer-cache-time") {
                p.buffered = b;
            }
        }
        notify(changed::POSITION);
        if !p.playing {
            p.last_tick = t;
            return After::Nothing;
        }
        let delta = t - p.last_tick;
        if delta > 0.0 && delta < if p.minimized { 6.0 } else { 2.0 } {
            p.played_seconds += delta;
        }
        p.last_tick = t;
        if !p.in_history && p.played_seconds >= 10.0 {
            p.in_history = true;
            history = Some(s.clone());
        }
        if !p.now_playing_sent && p.played_seconds >= 2.0 {
            p.now_playing_sent = true;
            now_playing = Some(s.clone());
        }
        if let Some(at) = p.sleep_at {
            let left = at - now_ms();
            if left <= 0 {
                p.sleep_at = None;
                p.pause_now();
                p.set_volume_now();
                notify(changed::PLAYBACK);
            } else if left < 10_000 && !p.bit_perfect {
                m.set("volume", &format!("{}", (p.volume * left as f64 / 10_000.0) as i64));
            }
        }
        if now_ms() - p.last_saved > 30_000 {
            p.save();
        }
        let length = if p.duration > 0.0 { p.duration } else { s.duration };
        let (played_ms, length_ms) = ((p.played_seconds * 1000.0) as i64, (length * 1000.0) as i64);
        let count = !p.counted && counts_as_play(played_ms, length_ms);
        let (percent, minutes, shortest) = scrobble_rule();
        let scrobble = !p.scrobbled && counts_as_scrobble(played_ms, length_ms, percent, minutes, shortest);
        if count || scrobble {
            p.counted |= count;
            p.scrobbled |= scrobble;
            return After::Count { song: s, at: p.started_at, length, count, scrobble };
        }
        After::Nothing
    });
    if let Some(s) = history {
        app::with_mut(|a| a.add_history(&s));
    }
    if let Some(s) = now_playing {
        crate::lastfm::now_playing(&s);
    }
    if let After::Count { song, at, length, count, scrobble } = after {
        if count {
            app::with_mut(|a| a.record_play(&song, at, length));
        }
        if scrobble {
            crate::lastfm::scrobble(&song, at, length);
        }
    }
}

/// Settings → Last.fm: when a song is scrobbled (percent of the song, minutes, shortest song in seconds).
pub fn scrobble_rule() -> (i64, i64, i64) {
    (prefs::long("scrobblePercent", 50), prefs::long("scrobbleMinutes", 4), prefs::long("scrobbleMinLength", 30))
}

// ---------------- Resume where you left off ----------------

/// Puts the last queue back, paused, once the library is loaded.
pub fn restore() {
    if with(|p| p.restored || !p.queue.is_empty()) {
        return;
    }
    with_mut(|p| p.restored = true);
    let Some(saved) = store::load::<Saved>("queue.json") else { return };
    let list: Vec<SongRef> = app::with(|a| saved.ids.iter().filter_map(|id| a.song(id)).collect());
    if list.is_empty() {
        return;
    }
    // Songs that are gone from the library shift the rest: find the saved song's place again, and
    // its position only counts for that song.
    let here = app::with(|a| linked::resume_at(&saved.ids, saved.index, |id| a.song(id).is_some()));
    let original = saved.original.map(|ids| app::with(|a| ids.iter().filter_map(|id| a.song(id)).collect()));
    with_mut(|p| {
        p.index = here.0;
        p.queue = list;
        p.repeat = match saved.repeat.as_str() {
            "All" => Repeat::All,
            "One" => Repeat::One,
            _ => Repeat::Off,
        };
        p.shuffle = match saved.shuffle.as_str() {
            "Shuffle" => QueueShuffle::Shuffle,
            "Smart" => QueueShuffle::Smart,
            _ => QueueShuffle::Off,
        };
        p.unshuffled = original;
        p.playlist_id = saved.playlist_id;
        p.queue_changed();
        let at = Some(saved.position).filter(|t| here.1 && *t > 1.0);
        p.load(false, at);
        p.position = at.unwrap_or(0.0);
    });
}

/// The library changed: the queue shows its songs as they are now (edited tags, new covers).
pub fn refresh_songs() {
    let changed = with_mut(|p| {
        let mut changed = false;
        let unshuffled = p.unshuffled.iter_mut().flatten();
        app::with(|a| {
            for s in p.queue.iter_mut().chain(unshuffled) {
                if let Some(now) = a.songs_by_id.get(&s.id).filter(|now| **now != *s) {
                    *s = now.clone();
                    changed = true;
                }
            }
        });
        if changed {
            p.queue_changed();
        }
        changed
    });
    if changed {
        notify(changed::PLAYBACK);
    }
}

pub fn shutdown() {
    with_mut(|p| {
        p.last_saved = now_ms();
        store::save(&p.to_save(), "queue.json");
        if let Some(m) = &p.mpv {
            m.command(&["quit"]);
        }
    });
}

/// The window's title: "Title · Artist" while there's a song.
pub fn title() -> String {
    with(|p| p.current().map(|s| format!("{} · {}", s.title, s.artist)).unwrap_or_else(|| "Linked Player".into()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_song_put_in_next_replaces_the_one_that_was_ready() {
        let ready = Some((3, "old".to_string()));
        assert!(next_is_ready(&ready, Some((3, "old"))));
        assert!(!next_is_ready(&ready, Some((3, "put in with Play Next"))));
        assert!(!next_is_ready(&ready, Some((4, "old"))));
        assert!(!next_is_ready(&ready, None));
        assert!(!next_is_ready(&None, Some((0, "a"))));
    }
}
