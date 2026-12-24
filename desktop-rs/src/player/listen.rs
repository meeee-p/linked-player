//! While a song plays, twice a second (every 2 s while minimized): the position, whether it counts
//! as a play or a scrobble by now, and the sleep timer.

use super::{with_mut, Player, Source};
use crate::app;
use crate::core::shuffle::{counts_as_play, counts_as_scrobble};
use crate::lastfm;
use crate::model::now_ms;
use crate::runtime::{changed, notify};
use crate::store::prefs;
use slint::{Timer, TimerMode};
use std::time::Duration;

/// How much of the playing song was heard, and what was done about it.
pub(super) struct Heard {
    started_at: i64,
    seconds: f64,
    pub last_tick: f64,
    counted: bool,
    scrobbled: bool,
    in_history: bool,
    now_playing_sent: bool,
}

impl Default for Heard {
    /// A song that starts now.
    fn default() -> Heard {
        Heard { started_at: now_ms() / 1000, seconds: 0.0, last_tick: 0.0, counted: false, scrobbled: false, in_history: false, now_playing_sent: false }
    }
}

/// When the sleep timer stops the music.
#[derive(Clone, Debug, Default, PartialEq)]
pub enum Sleep {
    #[default]
    Off,
    /// At a time (ms).
    At(i64),
    EndOfSong,
    /// After the last of these songs (a linked group) in the queue.
    EndOfGroup(Vec<String>),
}

pub fn change_sleep(sleep: Sleep) {
    with_mut(|p| {
        p.sleep = sleep;
        p.set_volume_now(); // it may have been fading out
    });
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

/// Settings → Last.fm: when a song is scrobbled (percent of the song, minutes, shortest song in seconds).
pub fn scrobble_rule() -> (i64, i64, i64) {
    (prefs::long("scrobblePercent", 50), prefs::long("scrobbleMinutes", 4), prefs::long("scrobbleMinLength", 30))
}

impl Player {
    /// The sleep timer. One that ran out while nothing played is over: it used to stop the music
    /// the moment it was played again, a day later even.
    pub fn sleep_now(&self) -> Sleep {
        match self.sleep {
            Sleep::At(at) if !self.playing && at <= now_ms() => Sleep::Off,
            _ => self.sleep.clone(),
        }
    }

    pub(super) fn update_ticker(&mut self) {
        if !self.playing {
            self.ticker = None;
            return;
        }
        if self.ticker.is_none() && matches!(self.sleep, Sleep::At(at) if at <= now_ms()) {
            self.sleep = Sleep::Off;
            self.set_volume_now(); // it may have been fading out
        }
        let every = Duration::from_millis(if self.minimized { 2000 } else { 500 });
        if self.ticker.as_ref().is_none_or(|t| t.interval() != every) {
            let t = Timer::default();
            t.start(TimerMode::Repeated, every, tick);
            self.ticker = Some(t);
        }
    }

    fn tick_sleep(&mut self) {
        let Sleep::At(at) = self.sleep else { return };
        let left = at - now_ms();
        if left <= 0 {
            self.sleep = Sleep::Off;
            self.pause_now();
            self.set_volume_now();
            notify(changed::PLAYBACK);
        } else if left < 10_000 && !self.bit_perfect {
            // The last 10 seconds fade out.
            self.set("volume", &format!("{}", (self.volume * left as f64 / 10_000.0) as i64));
        }
    }

    /// The position now; None when nothing is playing.
    fn tick_position(&mut self) -> Option<()> {
        let m = self.mpv.clone()?;
        let t = m.get_f64("time-pos")?;
        self.position = t;
        if self.source() == Source::Streaming {
            self.buffered = m.get_f64("demuxer-cache-time").unwrap_or(self.buffered);
        }
        notify(changed::POSITION);
        // A jump (a seek, or the PC slept) isn't listening.
        let heard = t - std::mem::replace(&mut self.heard.last_tick, t);
        if self.playing && heard > 0.0 && heard < if self.minimized { 6.0 } else { 2.0 } {
            self.heard.seconds += heard;
        }
        self.playing.then_some(())
    }
}

fn tick() {
    let due = with_mut(|p| {
        let song = p.current()?.clone();
        p.tick_position()?;
        p.tick_sleep();
        if now_ms() - p.last_saved > 30_000 {
            p.save();
        }
        let length = if p.duration > 0.0 { p.duration } else { song.duration };
        let h = &mut p.heard;
        let (heard_ms, length_ms) = ((h.seconds * 1000.0) as i64, (length * 1000.0) as i64);
        let (percent, minutes, shortest) = scrobble_rule();
        // Each of these happens once for a song.
        let once = |done: &mut bool, now: bool| now && !std::mem::replace(done, true);
        let due = (
            once(&mut h.now_playing_sent, h.seconds >= 2.0),
            once(&mut h.in_history, h.seconds >= 10.0),
            once(&mut h.counted, counts_as_play(heard_ms, length_ms)),
            once(&mut h.scrobbled, counts_as_scrobble(heard_ms, length_ms, percent, minutes, shortest)),
        );
        Some((song, h.started_at, length, due))
    });
    let Some((song, at, length, (now_playing, history, play, scrobble))) = due else { return };
    if now_playing {
        lastfm::now_playing(&song);
    }
    if history {
        app::with_mut(|a| a.add_history(&song));
    }
    if play {
        app::with_mut(|a| a.record_play(&song, at, length));
    }
    if scrobble {
        lastfm::scrobble(&song, at, length);
    }
}
