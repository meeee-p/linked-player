//! Songs in libmpv: its own playlist only ever holds the playing song and the next one (preloaded,
//! so songs follow each other without a gap).

use super::listen::Heard;
use super::{with, with_mut, AudioDevice, Playable, Player, Repeat, Sleep, Source};
use crate::core::{leveling, linked};
use crate::model::*;
use crate::mpv::{self, Event, Mpv};
use crate::runtime::{bg, changed, notify, snack, ui};
use crate::{app, debug_log, downloads, equalizer, http, offline, subsonic, youtube};
use std::sync::Arc;
use std::time::Instant;

/// Songs that can fail one after another before the player stops. (The server went away: without
/// this, it ran through the whole queue, and round and round with Repeat All.)
const MAX_FAILED: u32 = 5;

/// What mpv has: the ids it gave the playing song and the one ready behind it.
#[derive(Default)]
pub(super) struct InMpv {
    current: Option<i64>,
    next: Option<Ready>,
    /// Where to start once the file is loaded.
    seek: Option<f64>,
    /// The song that's starting, for the log, and since when.
    starting: Option<(String, Instant)>,
}

struct Ready {
    entry: Option<i64>,
    /// Its place in the queue, and its id.
    index: usize,
    song: String,
}

pub fn start() {
    let fail = |why: &str| {
        debug_log::error("player", why);
        with_mut(|p| p.available = false);
    };
    let Some(m) = Mpv::create() else { return fail("libmpv-2.dll couldn't be loaded: no playback") };
    for (name, value) in [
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
        ("user-agent", http::USER_AGENT),
    ] {
        m.option(name, value);
    }
    if m.initialize() < 0 {
        return fail("libmpv didn't start: no playback");
    }
    m.observe("pause", mpv::FORMAT_FLAG, 1);
    m.observe("duration", mpv::FORMAT_DOUBLE, 2);
    let m = Arc::new(m);
    with_mut(|p| p.mpv = Some(m.clone()));
    super::apply_audio_settings(false);
    bg("mpv-events", move || event_loop(&m));
    refresh_devices();
}

pub fn refresh_devices() {
    let list = with(|p| p.mpv.as_ref()?.get("audio-device-list"));
    if let Some(list) = list {
        with_mut(|p| p.devices = serde_json::from_str::<Vec<AudioDevice>>(&list).unwrap_or_default());
        notify(changed::SETTINGS);
    }
}

/// A PC song plays from its file (unless the server has a better copy); a server song from its
/// download, else streams. [fallback], when that didn't work: the file after all, or MP3.
fn resolve(s: &SongRef, fallback: bool) -> Option<Playable> {
    let file = |url: String, source| Some(Playable { url, song: s.clone(), source, quality: None });
    if s.is_youtube() {
        // The helper has one way to play it.
        return youtube::stream_url(s).filter(|_| !fallback).and_then(|url| file(url, Source::YouTube));
    }
    if s.is_local() {
        let better = if fallback { None } else { app::with(|a| a.better_server_copy(s)) };
        return better.and_then(|b| stream(&b, false)).or_else(|| file(s.path.clone()?, Source::Local));
    }
    match downloads::file_for(&s.id).filter(|_| !fallback) {
        Some(f) => file(f.to_string_lossy().into_owned(), Source::Downloaded),
        None => stream(s, fallback),
    }
}

fn stream(s: &SongRef, fallback: bool) -> Option<Playable> {
    app::with(|a| {
        let quality = if fallback { StreamQuality::High } else { a.quality };
        let url = subsonic::stream_url(a.server.as_ref()?, &s.id, quality);
        Some(Playable { url, song: s.clone(), source: Source::Streaming, quality: Some(quality) })
    })
}

impl Player {
    /// The sound settings mpv needs (also called when they change).
    pub(super) fn apply_options(&self, m: &Mpv) {
        m.set("audio-exclusive", if self.bit_perfect { "yes" } else { "no" });
        m.set("audio-device", &self.device);
        m.set("replaygain", if self.bit_perfect { "no" } else { &self.leveling });
        // The playing song's own fallback gain follows a change at once.
        // (Only with mpv 0.38+, where each song brings its own; else it would stick to later songs.)
        if self.per_file_options {
            m.set("replaygain-fallback", &format!("{:.2}", self.current().map_or(0.0, |s| self.fallback_gain(s))));
        }
        m.set("af", &if self.bit_perfect { String::new() } else { equalizer::filter_chain() });
        if self.bit_perfect {
            m.set("volume", "100");
        }
    }

    /// The server's ReplayGain for a song (dB), handed to mpv as the gain for a file without tags
    /// (a converted stream loses them). 0 while leveling is off: mpv applies the fallback even then.
    /// Only ever turns a song down, like the phones: mpv doesn't know this file's loudest moment, so
    /// a boost could distort it.
    fn fallback_gain(&self, song: &Song) -> f64 {
        if self.bit_perfect {
            return 0.0;
        }
        leveling::pick(&self.leveling, song.track_gain, song.album_gain).unwrap_or(0.0).min(0.0)
    }

    pub(super) fn mpv_is_idle(&self) -> bool {
        self.mpv.as_ref().is_some_and(|m| m.get("idle-active").as_deref() == Some("yes"))
    }

    fn resolve(&self, s: &SongRef) -> Option<Playable> {
        resolve(s, self.tried_fallback.contains(&s.id))
    }

    /// Puts the current song (and the next behind it) into mpv.
    pub(super) fn load(&mut self, play: bool, at: Option<f64>) {
        if self.mpv.is_none() {
            snack("Playback isn't available: libmpv is missing.");
            return;
        }
        let Some(song) = self.current().cloned() else { return };
        self.in_mpv = InMpv { seek: at.filter(|t| *t > 1.0), ..Default::default() };
        let Some(r) = self.resolve(&song) else {
            snack(format!("Can't play {}: {}", song.title, if song.is_youtube() { "YouTube Music is off" } else { "no server connected" }));
            self.started_song(&song, None);
            self.stopped();
            return;
        };
        self.set("pause", if play { "no" } else { "yes" });
        self.in_mpv.current = self.load_file(&r.url, "replace", self.fallback_gain(&song));
        self.load_next();
        self.started_song(&song, Some(r));
        self.save_soon();
        self.playing = play;
        self.update_ticker();
    }

    /// Loads a song into mpv; the id mpv gave it. A stream loads up to 10 minutes ahead (capped at
    /// 200 MB), so the network can rest between bursts and seeking back is instant; a file on the PC
    /// uses the 10 s default. Per-file options need mpv 0.38 (`loadfile <url> <flags> <index>
    /// <options>`); an older libmpv refuses them, and then the song loads without. Every song also
    /// gets its own `replaygain-fallback` (see [Player::fallback_gain]), so one song's never carries
    /// over.
    fn load_file(&mut self, url: &str, how: &str, gain: f64) -> Option<i64> {
        let m = self.mpv.clone()?;
        let stream = url.starts_with("http://") || url.starts_with("https://");
        let options = format!("replaygain-fallback={gain:.2}{}", if stream { ",demuxer-readahead-secs=600" } else { "" });
        if m.command(&["loadfile", url, how, "-1", &options]) < 0 {
            self.per_file_options = false;
            m.command(&["loadfile", url, how]);
        }
        let count: i64 = m.get("playlist-count")?.parse().ok()?;
        m.get(&format!("playlist/{}/id", count - 1))?.parse().ok()
    }

    /// The song that follows the playing one by itself.
    fn next_index(&self) -> Option<usize> {
        if self.repeat == Repeat::One { Some(self.index) } else { self.after() }
    }

    /// Puts the next song behind the playing one.
    fn load_next(&mut self) {
        self.in_mpv.next = None;
        let Some(index) = self.next_index() else { return };
        let Some(s) = self.queue.get(index).map(|q| q.song.clone()) else { return };
        let Some(r) = self.resolve(&s) else { return };
        let entry = self.load_file(&r.url, "append", self.fallback_gain(&s));
        self.in_mpv.next = Some(Ready { entry, index, song: s.id.clone() });
    }

    /// Loads the next song again behind the playing one (another song, or with other settings).
    fn reload_next(&mut self) {
        if let Some(m) = &self.mpv {
            m.command(&["playlist-clear"]);
            self.load_next();
        }
    }

    /// The queue changed after the playing song: make sure the right song is loaded behind it.
    pub(super) fn rebuild_next(&mut self) {
        let next = self.next_index().and_then(|i| Some((i, self.queue.get(i)?.id.as_str())));
        if self.mpv.is_some() && !self.mpv_is_idle() && !next_is_ready(&self.in_mpv.next, next) {
            self.reload_next();
        }
    }

    /// The next song is already loaded behind the playing one, with the leveling it had then.
    pub(super) fn level_next(&mut self) {
        if self.in_mpv.next.is_some() {
            self.reload_next();
        }
    }

    /// Another song is on: [playable] None if it can't play.
    fn started_song(&mut self, s: &SongRef, playable: Option<Playable>) {
        let can_play = playable.is_some();
        let source = if s.is_youtube() { Source::YouTube } else if s.is_local() { Source::Local } else { Source::Streaming };
        let r = playable.unwrap_or_else(|| Playable { url: String::new(), song: s.clone(), source, quality: None });
        // Logged once the file is loaded, with how long that took.
        let quality = r.quality.map(|q| format!(", {}", q.name())).unwrap_or_default();
        self.in_mpv.starting = can_play.then(|| (format!("\"{}\" ({}{quality})", s.title, r.source.label()), Instant::now()));
        self.playable = Some(r);
        self.heard = Heard::default();
        self.position = 0.0;
        self.duration = s.duration;
        self.buffered = 0.0;
        self.format_info.clear();
        self.output_info.clear();
        self.clear_loop();
        notify(changed::PLAYBACK | changed::POSITION | changed::QUEUE);
    }

    /// The song on show can't play. mpv stops too: it would go on with the song before, or with
    /// the next one, which it already has.
    fn stopped(&mut self) {
        if let Some(m) = &self.mpv {
            m.command(&["stop"]);
        }
        self.in_mpv = InMpv::default();
        self.playing = false;
        self.update_ticker();
        notify(changed::PLAYBACK);
    }

    // ---------------- What mpv says ----------------

    /// mpv moved on to the entry behind the playing one: the next song started, with no gap.
    fn entry_started(&mut self, entry: i64) {
        // Anything else is the song `load` just started, or one that's no longer wanted.
        let Some(next) = self.in_mpv.next.take_if(|n| n.entry == Some(entry)) else { return };
        let Some(s) = self.queue.get(next.index).map(|q| q.song.clone()) else { return };
        let sleep = match &self.sleep {
            Sleep::EndOfSong => true,
            Sleep::EndOfGroup(ids) => self.current().is_none_or(|cur| linked::stops_after(&cur.id, Some(&s.id), ids)),
            _ => false,
        };
        if sleep {
            self.sleep = Sleep::Off;
            self.set("pause", "yes");
        }
        self.go_on(next.index);
        self.in_mpv.current = Some(entry);
        self.started_song(&s, self.resolve(&s));
        self.reload_next();
        self.save_soon();
    }

    fn file_loaded(&mut self) {
        self.failed_in_a_row = 0;
        if let Some((song, since)) = self.in_mpv.starting.take() {
            let ms = since.elapsed().as_millis();
            debug_log::info("player", &if self.playing { format!("Playing {song}, started in {ms} ms") } else { format!("Loaded {song} paused, ready in {ms} ms") });
        }
        if let Some(t) = self.in_mpv.seek.take() {
            self.seek_to(t);
        }
        self.read_formats();
    }

    /// The song's format as it's decoded, and as it goes to the device.
    fn read_formats(&mut self) {
        let Some(m) = &self.mpv else { return };
        let get = |name: &str| m.get(name).unwrap_or_default();
        let khz = |name: &str| m.get_f64(name).filter(|rate| *rate > 0.0).map(|rate| format!("{} kHz", rate / 1000.0)).unwrap_or_default();
        self.format_info = dotted([get("audio-codec-name").to_uppercase(), khz("audio-params/samplerate"), get("audio-params/format")]);
        let out = khz("audio-out-params/samplerate");
        let mode = if self.bit_perfect { "Exclusive" } else { "Shared" };
        self.output_info = if out.is_empty() { out } else { dotted([mode, &out, &get("audio-out-params/format")]) };
        notify(changed::PLAYBACK);
    }

    /// A song ended, by itself or because it couldn't play.
    fn entry_ended(&mut self, entry: i64, reason: i32) {
        if self.in_mpv.current != Some(entry) {
            return;
        }
        if reason == mpv::END_ERROR {
            self.current_failed();
        } else if reason == mpv::END_EOF {
            // A stream that stopped well before the end (connection dropped): worth knowing.
            if let Some(s) = self.current().filter(|s| self.source().is_stream() && s.duration > 30.0 && self.position > 3.0 && self.position < s.duration - 10.0) {
                debug_log::warn("player", &format!("Stream of \"{}\" ended early at {} of {}", s.title, format_time(self.position), format_time(s.duration)));
            }
            // The last song ended with nothing behind it: stay on it, ready to play again. A sleep
            // timer for the end of the song (or its group) has done its job.
            if self.in_mpv.next.is_none() {
                if !matches!(self.sleep, Sleep::At(_)) {
                    self.sleep = Sleep::Off;
                }
                self.load(false, None);
                notify(changed::PLAYBACK);
            }
        }
    }

    fn current_failed(&mut self) {
        let Some(s) = self.current().cloned() else { return };
        // Not its own file: there's still another way to play it.
        let can_fall_back = !matches!(self.source(), Source::Local | Source::YouTube) && self.tried_fallback.insert(s.id.clone()) && self.resolve(&s).is_some();
        let instead = match (can_fall_back, s.is_local()) {
            (false, _) => "",
            (_, true) => "; trying the file on this PC instead",
            (_, false) => "; trying MP3 instead",
        };
        debug_log::warn("player", &format!("\"{}\" couldn't play{instead}", s.title));
        if can_fall_back {
            self.load(true, None);
            return;
        }
        if s.is_youtube() {
            youtube::log_why(&s);
        }
        offline::check();
        self.failed_in_a_row += 1;
        if let Some(next) = self.after().filter(|_| self.failed_in_a_row < MAX_FAILED) {
            snack(format!("Couldn't play {}", s.title));
            self.go_on(next);
            self.load(true, None);
            return;
        }
        snack(if self.failed_in_a_row > 1 { "Stopped: several songs in a row couldn't play".into() } else { format!("Couldn't play {}", s.title) });
        self.failed_in_a_row = 0;
        self.stopped();
    }
}

fn event_loop(m: &Mpv) {
    let tell = |f: fn(&mut Player)| ui(move || with_mut(f));
    loop {
        match m.wait_event(-1.0) {
            Event::Shutdown => return,
            Event::Flag(1, paused) => ui(move || {
                with_mut(|p| {
                    // mpv starts out "not paused" with nothing to play.
                    p.playing = !paused && p.current().is_some();
                    if paused {
                        p.save();
                        p.heard.last_tick = p.position;
                    }
                    p.update_ticker();
                });
                notify(changed::PLAYBACK);
            }),
            Event::Double(2, duration) if duration > 0.0 => ui(move || {
                with_mut(|p| p.duration = duration);
                notify(changed::POSITION);
            }),
            Event::StartFile(entry) => ui(move || with_mut(|p| p.entry_started(entry))),
            Event::FileLoaded => tell(Player::file_loaded),
            Event::AudioReconfig => tell(Player::read_formats),
            Event::EndFile { entry, reason } => ui(move || with_mut(|p| p.entry_ended(entry, reason))),
            _ => {}
        }
    }
}

/// Whether mpv already has the right song behind the playing one. The place alone isn't enough: a
/// song put in with Play Next takes the place of the one that was next (the old one then played).
fn next_is_ready(ready: &Option<Ready>, next: Option<(usize, &str)>) -> bool {
    ready.as_ref().map(|r| (r.index, r.song.as_str())) == next
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_song_put_in_next_replaces_the_one_that_was_ready() {
        let ready = Some(Ready { entry: Some(1), index: 3, song: "old".into() });
        assert!(next_is_ready(&ready, Some((3, "old"))));
        assert!(!next_is_ready(&ready, Some((3, "put in with Play Next"))));
        assert!(!next_is_ready(&ready, Some((4, "old"))));
        assert!(!next_is_ready(&ready, None));
        assert!(!next_is_ready(&None, Some((0, "a"))));
        assert!(next_is_ready(&None, None));
    }
}
