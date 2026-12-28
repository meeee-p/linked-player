//! The player (port of Player.kt): a queue of songs played by libmpv, as on the phones. Plays are
//! counted with the shared rule, History and Last.fm follow, and the queue is saved to resume.
//!
//! - `queue`: starting songs, what's in Up Next, shuffle and radio.
//! - `engine`: the playing song and the next one in mpv, and what mpv says back.
//! - `listen`: twice a second while playing: the position, counting plays, the sleep timer.
//! - here: what all of them share, the buttons, the sound settings, and resuming.
//!
//! Sound: WASAPI shared mode by default; bit-perfect turns on WASAPI exclusive mode (volume, EQ
//! and leveling off).

mod engine;
mod listen;
mod queue;

pub use engine::{refresh_devices, start};
pub use listen::{change_sleep, scrobble_rule, set_minimized, Sleep};
pub use queue::*;

use crate::app::{self, App};
use crate::core::linked;
use crate::equalizer;
use crate::model::*;
use crate::mpv::Mpv;
use crate::runtime::{self, changed, notify};
use crate::store::{self, prefs};
use serde::{Deserialize, Serialize};
use slint::{Timer, TimerMode};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::Duration;

choice! {
    pub enum Repeat: Off { Off = "Off", All = "All", One = "One" }
}

choice! {
    pub enum QueueShuffle: Off { Off = "Off", Shuffle = "Shuffle", Smart = "Smart Shuffle" }
}

/// Where the playing song comes from, for the pill in Now Playing.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Source {
    Local,
    Downloaded,
    Streaming,
    YouTube,
}

impl Source {
    pub fn label(self) -> &'static str {
        match self {
            Source::Local => "On this PC",
            Source::Downloaded => "Downloaded",
            Source::Streaming => "Streaming",
            Source::YouTube => "YouTube Music",
        }
    }
    /// It comes over the network as it plays.
    pub fn is_stream(self) -> bool {
        matches!(self, Source::Streaming | Source::YouTube)
    }
}

/// An output device from mpv's list ("wasapi/{id}" and a readable name).
#[derive(Clone, Debug, Deserialize)]
pub struct AudioDevice {
    pub name: String,
    pub description: String,
}

/// What's played for a song: its file, its download, a stream, or its better server copy.
#[derive(Clone)]
pub struct Playable {
    url: String,
    pub song: SongRef,
    pub source: Source,
    /// The quality asked for, when it's streamed.
    pub quality: Option<StreamQuality>,
}

/// A song in the queue. `by_hand`: added with Play Next or Add to Queue, so it's in the Queue, not in Continue Playing
/// (`core::hand_queue`).
#[derive(Clone, Debug)]
pub struct Queued {
    pub song: SongRef,
    pub by_hand: bool,
}

impl std::ops::Deref for Queued {
    type Target = SongRef;
    fn deref(&self) -> &SongRef {
        &self.song
    }
}

pub struct Player {
    mpv: Option<Arc<Mpv>>,
    pub available: bool,

    // The queue: what played, the playing song, the Queue and Continue Playing
    pub queue: Vec<Queued>,
    pub index: usize,
    /// Goes up when the queue changes (Up Next rebuilds its list only then).
    pub queue_rev: u64,
    pub repeat: Repeat,
    pub shuffle: QueueShuffle,
    /// Continue Playing before it was shuffled, for turning shuffle off.
    unshuffled: Option<Vec<SongRef>>,
    /// The playlist the queue came from (its own links count when shuffling).
    pub playlist_id: Option<String>,
    /// The page the queue was started from (set by the UI with [mark_from]), so that page's
    /// Shuffle button can show and change the shuffle; cleared whenever a new queue starts.
    pub from_page: Option<String>,

    // The playing song
    pub playing: bool,
    pub position: f64,
    pub duration: f64,
    /// How far ahead the stream has loaded, in seconds.
    pub buffered: f64,
    pub playable: Option<Playable>,
    pub format_info: String,
    pub output_info: String,

    // Sound
    pub volume: f64,
    pub bit_perfect: bool,
    /// "no", "track" or "album".
    pub leveling: String,
    /// The output device: "auto" or mpv's name for it.
    device: String,
    pub devices: Vec<AudioDevice>,

    // Tools
    pub sleep: Sleep,
    pub loop_a: Option<f64>,
    pub loop_b: Option<f64>,

    in_mpv: engine::InMpv,
    heard: listen::Heard,
    /// Songs whose own file didn't play: they're streamed as MP3.
    tried_fallback: HashSet<String>,
    /// Songs that couldn't play, one after another (`engine::MAX_FAILED`).
    failed_in_a_row: u32,
    /// Whether this libmpv takes per-file options (0.38+); cleared the first time it refuses them.
    per_file_options: bool,

    last_saved: i64,
    restored: bool,
    minimized: bool,
    ticker: Option<Timer>,
    save_timer: Option<Timer>,
}

thread_local! {
    static PLAYER: RefCell<Player> = RefCell::new(Player::new());
}

pub fn with<R>(f: impl FnOnce(&Player) -> R) -> R {
    PLAYER.with_borrow(f)
}

fn with_mut<R>(f: impl FnOnce(&mut Player) -> R) -> R {
    PLAYER.with_borrow_mut(f)
}

impl Player {
    fn new() -> Player {
        Player {
            mpv: None,
            available: true,
            queue: Vec::new(),
            index: 0,
            queue_rev: 0,
            repeat: Repeat::Off,
            shuffle: QueueShuffle::Off,
            unshuffled: None,
            playlist_id: None,
            from_page: None,
            playing: false,
            position: 0.0,
            duration: 0.0,
            buffered: 0.0,
            playable: None,
            format_info: String::new(),
            output_info: String::new(),
            volume: prefs::double("volume", 80.0),
            bit_perfect: prefs::bool("bitPerfect", false),
            leveling: prefs::string("replaygain").unwrap_or_else(|| "no".into()),
            device: prefs::string("audioDevice").unwrap_or_else(|| "auto".into()),
            devices: Vec::new(),
            sleep: Sleep::Off,
            loop_a: None,
            loop_b: None,
            in_mpv: engine::InMpv::default(),
            heard: listen::Heard::default(),
            tried_fallback: HashSet::new(),
            failed_in_a_row: 0,
            per_file_options: true,
            last_saved: 0,
            restored: false,
            minimized: false,
            ticker: None,
            save_timer: None,
        }
    }

    pub fn current(&self) -> Option<&SongRef> {
        self.queue.get(self.index).map(|q| &q.song)
    }

    pub fn up_next(&self) -> &[Queued] {
        self.queue.get(self.index + 1..).unwrap_or_default()
    }

    /// The place after the playing song (around again with Repeat All, past songs added by hand: those play once).
    fn after(&self) -> Option<usize> {
        let next = self.index + 1;
        if next < self.queue.len() {
            return Some(next);
        }
        (self.repeat == Repeat::All && !self.queue.is_empty()).then(|| self.queue.iter().position(|q| !q.by_hand).unwrap_or(0))
    }

    pub fn source(&self) -> Source {
        self.playable.as_ref().map_or(Source::Local, |p| p.source)
    }

    pub fn any_tool_on(&self) -> bool {
        self.sleep_now() != Sleep::Off || self.loop_a.is_some()
    }

    fn queue_changed(&mut self) {
        self.queue_rev += 1;
        notify(changed::QUEUE);
    }

    fn set(&self, property: &str, value: &str) {
        if let Some(m) = &self.mpv {
            m.set(property, value);
        }
    }

    fn set_volume_now(&self) {
        if !self.bit_perfect {
            self.set("volume", &format!("{}", self.volume as i64));
        }
    }

    fn seek_to(&mut self, seconds: f64) {
        let t = seconds.max(0.0);
        if let Some(m) = &self.mpv {
            m.command(&["seek", &format!("{t:.3}"), if self.source().is_stream() { "absolute" } else { "absolute+exact" }]);
        }
        self.position = t;
        self.heard.last_tick = t;
        notify(changed::POSITION);
    }

    fn pause_now(&mut self) {
        self.set("pause", "yes");
        self.save();
    }

    fn clear_loop(&mut self) {
        (self.loop_a, self.loop_b) = (None, None);
        self.set("ab-loop-a", "no");
        self.set("ab-loop-b", "no");
    }

    fn save_soon(&mut self) {
        let t = Timer::default();
        t.start(TimerMode::SingleShot, Duration::from_secs(1), || with_mut(Player::save));
        self.save_timer = Some(t);
    }

    fn save(&mut self) {
        self.last_saved = now_ms();
        let (saved, ticket) = (self.to_save(), store::ticket());
        runtime::bg("save-queue", move || store::save_in_order(&saved, "queue.json", ticket));
    }

    fn to_save(&self) -> Saved {
        Saved {
            ids: self.queue.iter().map(|s| s.id.clone()).collect(),
            by_hand: self.queue.iter().enumerate().filter(|(_, q)| q.by_hand).map(|(i, _)| i).collect(),
            index: self.index,
            position: self.position,
            repeat: self.repeat.name().into(),
            shuffle: self.shuffle.name().into(),
            playlist_id: self.playlist_id.clone(),
            original: self.unshuffled.as_ref().map(|songs| songs.iter().map(|s| s.id.clone()).collect()),
            youtube: self.queue.iter().filter(|s| s.is_youtube()).map(|q| (*q.song).clone()).collect(),
        }
    }
}

// ---------------- The buttons ----------------

pub fn toggle() {
    if with(|p| p.playing) {
        pause()
    } else {
        resume()
    }
}

pub fn resume() {
    with_mut(|p| {
        if p.current().is_none() {
            return;
        }
        if p.mpv_is_idle() {
            p.load(true, Some(p.position));
        } else {
            p.set("pause", "no");
        }
    });
}

pub fn pause() {
    with_mut(Player::pause_now);
}

pub fn next() {
    with_mut(|p| {
        if let Some(i) = p.after() {
            p.go_on(i);
            p.load(true, None);
        }
    });
}

/// Back to the start of the song, or the previous song in its first 3 seconds.
pub fn previous() {
    with_mut(|p| {
        if p.position > 3.0 || p.index == 0 {
            p.seek_to(0.0);
        } else {
            p.jump(p.index - 1, None);
        }
    });
}

pub fn seek(seconds: f64) {
    with_mut(|p| p.seek_to(seconds));
}

/// The A–B loop's button: its start, then its end, then off again.
pub fn set_loop_point() {
    with_mut(|p| {
        let at = p.position;
        let (point, property) = match (p.loop_a, p.loop_b) {
            (None, _) => (&mut p.loop_a, "ab-loop-a"),
            (Some(a), None) if at > a + 1.0 => (&mut p.loop_b, "ab-loop-b"),
            _ => return p.clear_loop(),
        };
        *point = Some(at);
        p.set(property, &format!("{at:.3}"));
    });
    notify(changed::PLAYBACK);
}

pub fn clear_loop() {
    with_mut(Player::clear_loop);
    notify(changed::PLAYBACK);
}

// ---------------- Sound ----------------

pub fn device() -> String {
    with(|p| p.device.clone())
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

pub fn change_bit_perfect(on: bool) {
    with_mut(|p| p.bit_perfect = on);
    prefs::set("bitPerfect", on);
    apply_audio_settings(true);
    with_mut(Player::level_next);
    notify(changed::SETTINGS | changed::PLAYBACK);
}

pub fn change_device(name: &str) {
    with_mut(|p| p.device = name.to_string());
    prefs::set("audioDevice", name);
    // Its own EQ, if "Equalizer per output" is on.
    equalizer::switch_device(name);
    apply_audio_settings(true);
    notify(changed::SETTINGS);
}

pub fn change_leveling(mode: &str) {
    with_mut(|p| p.leveling = mode.to_string());
    prefs::set("replaygain", mode);
    apply_audio_settings(false);
    with_mut(Player::level_next);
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
    prefs::set("volume", with(|p| p.volume));
}

// ---------------- Resume where you left off ----------------

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Saved {
    ids: Vec<String>,
    /// The places of the songs added by hand.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    by_hand: Vec<usize>,
    index: usize,
    position: f64,
    repeat: String,
    shuffle: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    playlist_id: Option<String>,
    /// The queue before it was shuffled.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    original: Option<Vec<String>>,
    /// The queue's songs from YouTube Music, whole: they aren't in the library to be found again.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    youtube: Vec<Song>,
}

impl Saved {
    /// The queue, the queue before shuffling, and where it was: songs that are gone from the library
    /// shift the rest, so the saved song's place is found again (its position only counts if it's
    /// that song). A song that's in the queue twice stays in it twice.
    fn songs(&self, a: &App) -> (Vec<Queued>, Option<Vec<SongRef>>, (usize, bool)) {
        let youtube: HashMap<&str, SongRef> = self.youtube.iter().map(|s| (s.id.as_str(), Arc::new(s.clone()))).collect();
        let song = |id: &str| a.song(id).or_else(|| youtube.get(id).cloned());
        let songs = |ids: &[String]| ids.iter().filter_map(|id| song(id)).collect();
        let place = linked::resume_at(&self.ids, self.index, |id| song(id).is_some());
        let queue = self.ids.iter().enumerate().filter_map(|(i, id)| Some(Queued { song: song(id)?, by_hand: self.by_hand.contains(&i) })).collect();
        (queue, self.original.as_deref().map(songs), place)
    }
}

/// Puts the last queue back, paused, once the library is loaded.
pub fn restore() {
    if with_mut(|p| std::mem::replace(&mut p.restored, true) || !p.queue.is_empty()) {
        return;
    }
    let Some(mut saved) = store::load::<Saved>("queue.json") else { return };
    if !crate::youtube::on() {
        saved.youtube.clear();
    }
    let (queue, unshuffled, (index, same_song)) = app::with(|a| saved.songs(a));
    if queue.is_empty() {
        return;
    }
    with_mut(|p| {
        p.index = index;
        p.queue = queue;
        p.repeat = Repeat::parse(&saved.repeat);
        p.shuffle = QueueShuffle::parse(&saved.shuffle);
        p.unshuffled = unshuffled;
        p.playlist_id = saved.playlist_id;
        p.queue_changed();
        let at = if same_song && saved.position > 1.0 { saved.position } else { 0.0 };
        p.load(false, Some(at));
        p.position = at;
    });
}

/// The library changed: the queue shows its songs as they are now (edited tags, new covers).
pub fn refresh_songs() {
    with_mut(|p| {
        let mut any = false;
        app::with(|a| {
            for s in p.queue.iter_mut().map(|q| &mut q.song).chain(p.unshuffled.iter_mut().flatten()) {
                if let Some(now) = a.songs_by_id.get(&s.id).filter(|now| **now != *s) {
                    *s = now.clone();
                    any = true;
                }
            }
        });
        if any {
            p.queue_changed();
            notify(changed::PLAYBACK);
        }
    });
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
    with(|p| p.current().map_or("Linked Player".into(), |s| format!("{} · {}", s.title, s.artist)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    #[test]
    fn a_song_thats_queued_twice_comes_back_twice() {
        let mut a = App::load();
        a.local_songs = ["a", "b", "d"].map(|t| Arc::new(Song { id: format!("file:{t}"), title: t.into(), ..Default::default() })).to_vec();
        a.rebuild_library();
        // "c" is gone from the library; the second "a" was playing.
        let ids = ["a", "b", "c", "a", "d"].map(|t| format!("file:{t}")).to_vec();
        let saved = Saved { ids: ids.clone(), by_hand: vec![2, 4], index: 3, position: 90.0, repeat: "Off".into(), shuffle: "Off".into(), playlist_id: None, original: Some(ids), youtube: Vec::new() };
        let (queue, before, place) = saved.songs(&a);
        let titles: Vec<&str> = queue.iter().map(|s| s.title.as_str()).collect();
        assert_eq!((titles, place), (vec!["a", "b", "a", "d"], (2, true)));
        assert_eq!(queue.iter().map(|q| q.by_hand).collect::<Vec<_>>(), [false, false, false, true]);
        assert_eq!(before.unwrap().len(), 4);
    }

    #[test]
    fn youtube_songs_come_back_with_the_queue() {
        let a = App::load();
        let song = Song { id: "youtube:abcdefghij1".into(), title: "Slow Orbit".into(), ..Default::default() };
        let mut saved = Saved { ids: vec!["gone".into(), song.id.clone()], by_hand: Vec::new(), index: 1, position: 9.0, repeat: "Off".into(), shuffle: "Off".into(), playlist_id: None, original: None, youtube: vec![song] };
        let (queue, _, place) = saved.songs(&a);
        assert_eq!((queue[0].title.as_str(), queue.len(), place), ("Slow Orbit", 1, (0, true)));
        saved.youtube.clear(); // turned off meanwhile
        assert!(saved.songs(&a).0.is_empty());
    }
}
