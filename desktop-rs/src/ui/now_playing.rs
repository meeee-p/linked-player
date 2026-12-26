//! The player bar and Now Playing: the playing song, its progress and quality, and the linked group
//! it's in, with a progress bar of its own.

use super::{clicks, dialogs, list, look, nav, ss, win, with_ui, Route};
use crate::app;
use crate::artwork;
use crate::core::{audio_format, linked};
use crate::model::{dotted, format_time, Song, SongRef, StreamQuality};
use crate::player::{self, QueueShuffle};
use crate::runtime::snack;
use crate::{GroupPiece, GroupSong, Ui};
use slint::{Color, ComponentHandle, Image, ModelRc};
use std::cell::RefCell;

/// The linked group's songs that are queued together around the playing one, in the group's order
/// (`linked::queue_run`), so its progress bar matches what will actually play.
#[derive(Clone)]
struct GroupRun {
    /// Each song's length, ms.
    lengths: Vec<i64>,
    /// The playing song's place among them.
    at: usize,
    /// The first one's place in the queue.
    first: usize,
}

#[derive(Default)]
struct State {
    title: String,
    /// The cover shown, by its key without a size.
    cover: String,
    /// What the details and the group strip were last built for.
    details_for: String,
    group: Option<GroupRun>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::default();
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with_borrow_mut(f)
}

fn cover_name(s: &Song) -> String {
    artwork::key_of(s, 200).trim_end_matches("@200").to_string()
}

pub fn cover_arrived(key: &str) {
    if with(|s| key.rsplit_once('@').is_some_and(|(name, _)| name == s.cover)) {
        refresh();
    }
}

/// Twice a second while playing: only the bar and the times, nothing that touches covers.
pub fn refresh_position() {
    let (position, duration, loaded) = player::with(|p| (p.position, p.duration, if p.source().is_stream() { p.buffered } else { 0.0 }));
    let part = |x: f64| (x / duration.max(1.0)) as f32;
    with_ui(|ui| {
        ui.set_np_position(part(position));
        ui.set_np_loaded(part(loaded));
        ui.set_np_elapsed(ss(format_time(position)));
        ui.set_np_remaining(ss(format!("-{}", format_time((duration - position).max(0.0)))));
        let Some(mut g) = with(|s| s.group.clone()) else {
            ui.set_np_group_pieces(ModelRc::default());
            return;
        };
        if duration > 0.0 {
            g.lengths[g.at] = (duration * 1000.0) as i64;
        }
        group_bar(ui, &g.lengths, linked::group_fraction(&g.lengths, g.at, (position * 1000.0) as i64));
    });
}

/// The linked group's progress bar: each song's piece (its length and how full it is) and the
/// group's time played and left. Numbers: `core::linked::group_*` (`GroupProgress` on the phones).
fn group_bar(ui: &Ui, lengths: &[i64], fraction: f64) {
    let total = linked::group_total(lengths);
    let played = (fraction * total as f64) as i64;
    let mut before = 0;
    let pieces = lengths.iter().map(|l| {
        let len = (*l).max(0);
        let fill = if len > 0 { ((played - before) as f32 / len as f32).clamp(0.0, 1.0) } else { 0.0 };
        before += len;
        GroupPiece { len: if total > 0 { len as f32 / total as f32 } else { 1.0 }, fill }
    });
    ui.set_np_group_pieces(list(pieces.collect::<Vec<_>>()));
    ui.set_np_group_elapsed(ss(format_time(played as f64 / 1000.0)));
    ui.set_np_group_left(ss(format!("-{}", format_time((total - played).max(0) as f64 / 1000.0))));
}

pub fn refresh() {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let (song, playable, bit_perfect, format) = player::with(|p| {
        ui.set_player_available(p.available);
        ui.set_np_playing(p.playing);
        ui.set_np_shuffle(p.shuffle as i32);
        ui.set_np_repeat(p.repeat as i32);
        ui.set_np_volume((p.volume / 100.0) as f32);
        ui.set_np_bit_perfect(p.bit_perfect);
        ui.set_np_tools_on(p.any_tool_on());
        // "OPUS · 48 kHz · …": what mpv found; only the first part is for the pill.
        let format = p.format_info.split(" · ").next().unwrap_or_default().to_string();
        (p.current().cloned(), p.playable.clone(), p.bit_perfect, format)
    });
    refresh_page_shuffle();
    let title = player::title();
    if with(|s| std::mem::replace(&mut s.title, title.clone())) != title {
        w.set_window_title(ss(&title));
    }
    look::refresh_wash(&w, song.as_ref());
    ui.set_np_has(song.is_some());
    let Some(s) = song else {
        with(|s| s.group = None);
        ui.set_np_image(Image::default());
        ui.set_np_large(Image::default());
        refresh_position();
        return;
    };
    with(|x| x.cover = cover_name(&s));
    ui.set_np_title(ss(&s.title));
    ui.set_np_artist(ss(&s.artist));
    ui.set_np_online(s.is_youtube());
    ui.set_np_album_line(ss(if s.is_youtube() { dotted([&s.artist, "YouTube Music"]) } else { format!("{} — {}", s.artist, s.album) }));
    ui.set_np_favorite(app::with(|a| a.is_favorite(&s.id)));
    ui.set_np_image(artwork::cover(&s, 200).unwrap_or_default());
    let large = ui.get_nowplaying_open().then(|| artwork::cover(&s, 1000)).flatten();
    if let Some(img) = &large {
        look::refresh_backdrop(&s, img);
    }
    ui.set_np_large(large.unwrap_or_default());
    if let Some(p) = playable {
        let (text, color) = if s.is_youtube() { (format, look::opaque(0xc7c7cc)) } else { quality_pill(&p.song, p.quality) };
        ui.set_np_quality(ss(text));
        ui.set_np_quality_color(color);
        ui.set_np_source(ss(format!("{}{}", p.source.label(), if bit_perfect { " · Bit-perfect" } else { "" })));
    }
    refresh_details();
    refresh_position();
}

/// Now Playing's details: where the music plays from, this song's plays, and its linked group
/// (each song, the playing one lit). Built again only when the song, queue or plays change.
pub fn refresh_details() {
    let Some((song, from, rev, index)) = player::with(|p| Some((p.current()?.clone(), p.playlist_id.clone(), p.queue_rev, p.index))) else { return };
    app::with(|a| {
        let group = a.group(&song.id, from.as_deref()).filter(|g| g.song_ids.len() > 1);
        // The group's color can come in later (from its cover), or be changed.
        let color = group.map(|g| look::group_color(a, g));
        let details_for = format!("{}|{rev}|{index}|{}|{}|{color:?}", song.id, a.state_rev, a.library_rev);
        if with(|s| std::mem::replace(&mut s.details_for, details_for.clone())) == details_for {
            return;
        }
        let shown = group.map(|g| {
            let ids = &g.song_ids;
            // The queue around the playing song: each one's id (as the group has it) and length.
            let start = index.saturating_sub(ids.len());
            let near: Vec<(String, i64)> = player::with(|p| {
                let near = p.queue.iter().skip(start).take(2 * ids.len() + 1);
                let id = |s: &SongRef| if ids.contains(&s.id) { s.id.clone() } else { a.canonical(&s.id).to_string() };
                near.map(|s| (id(s), (s.duration * 1000.0) as i64)).collect()
            });
            let (queue, lengths): (Vec<String>, Vec<i64>) = near.into_iter().unzip();
            let songs = ids.iter().map(|id| GroupSong {
                title: a.song(id).map_or("Missing song".into(), |s| ss(&s.title)),
                queued: queue.iter().position(|q| q == id).map_or(-1, |i| (start + i) as i32),
            });
            let at = ids.iter().position(|id| *id == song.id || *id == a.canonical(&song.id));
            let run = linked::queue_run(&queue, index - start, ids);
            let run = run.map(|(from, to)| GroupRun { lengths: lengths[from..=to].to_vec(), at: index - start - from, first: start + from });
            (a.group_name(g), list(songs.collect::<Vec<_>>()), at.map_or(-1, |i| i as i32), run)
        });
        let plays = match a.play_count(&song) {
            _ if song.is_youtube() => String::new(), // not counted
            0 => "1st play".into(),
            1 => "Played once".into(),
            n => format!("Played {n} times"),
        };
        with_ui(|ui| {
            ui.set_np_from(ss(from.as_deref().and_then(|id| a.list_name(id)).unwrap_or_default()));
            ui.set_np_plays(ss(plays));
            let color = color.unwrap_or_default();
            let (name, songs, at, run) = shown.unwrap_or((String::new(), ModelRc::default(), -1, None));
            ui.set_np_group_name(ss(name));
            ui.set_np_group(songs);
            ui.set_np_group_at(at);
            ui.set_np_group_color(color);
            ui.set_np_group_lit(look::opaque(crate::core::glass::accent_fill(color.as_argb_encoded() & 0xFF_FFFF)));
            with(|s| s.group = run);
        });
    });
}

/// The quality pill: "FLAC · 24/96", colored by quality.
fn quality_pill(from: &Song, quality: Option<StreamQuality>) -> (String, Color) {
    const GREEN: u32 = 0xff34c759;
    if let Some(q) = quality.filter(|q| *q != StreamQuality::Original) {
        return (format!("MP3 · {}", q.kbps()), Color::from_argb_encoded(GREEN));
    }
    let codec = audio_format::codec(&from.suffix, from.bit_depth, from.bit_rate);
    let detail = if from.bit_depth > 0 && from.sample_rate > 0 {
        format!(" · {}/{}", from.bit_depth, from.sample_rate as f64 / 1000.0)
    } else if from.bit_rate > 0 {
        format!(" · {}", from.bit_rate)
    } else {
        String::new()
    };
    let color = match from.bit_rate {
        _ if app::App::is_lossless(from) => 0xffffcc00,
        1..=159 => 0xffff3b30,
        160..=255 => 0xffff9500,
        _ => GREEN,
    };
    (codec + &detail, Color::from_argb_encoded(color))
}

// ---------------- Shuffle ----------------

/// One button, three steps: Shuffle, then Smart Shuffle, then off.
fn cycle_shuffle() {
    let (next, text) = match player::with(|p| p.shuffle) {
        QueueShuffle::Off => (QueueShuffle::Shuffle, "Shuffle on"),
        QueueShuffle::Shuffle => (QueueShuffle::Smart, "Smart shuffle on: artists spread out, favoring songs not heard lately"),
        QueueShuffle::Smart => (QueueShuffle::Off, "Shuffle off"),
    };
    player::change_shuffle(next);
    snack(text);
}

/// The queue came from the open page.
fn from_open_page() -> bool {
    let (key, playlist) = (nav::key(), nav::with_page(|p| p.playlist_id.clone()));
    player::with(|p| {
        !p.queue.is_empty()
            && match &p.from_page {
                Some(from) => *from == key,
                // A queue put back at start has no page, but still knows its playlist.
                None => playlist.is_some() && p.playlist_id == playlist,
            }
    })
}

/// The page's round Shuffle button: grey when its songs aren't shuffling, accent when they are.
pub fn refresh_page_shuffle() {
    let mode = if from_open_page() { player::with(|p| p.shuffle) } else { QueueShuffle::Off };
    with_ui(|ui| ui.set_hero_shuffle(mode as i32));
}

/// It works like the player's: Shuffle, Smart Shuffle, off. When this page isn't what's playing,
/// the first click starts it shuffled.
pub fn page_shuffle() {
    if from_open_page() {
        cycle_shuffle();
    } else {
        clicks::shuffle_page(false);
    }
}

// ---------------- Wiring ----------------

/// The group bar was let go at [fraction]: goes there.
fn seek_in_group(fraction: f32) {
    let Some(g) = with(|s| s.group.clone()) else { return };
    let (i, ms) = linked::group_spot(&g.lengths, fraction as f64);
    let seconds = ms as f64 / 1000.0;
    if i == g.at {
        player::seek(seconds);
    } else {
        player::jump_to_index_at(g.first + i, seconds);
    }
}

pub fn start(ui: &Ui) {
    ui.on_toggle_play(player::toggle);
    ui.on_next(player::next);
    ui.on_previous(player::previous);
    ui.on_seek(|f| player::seek(f as f64 * player::with(|p| p.duration)));
    ui.on_volume(|v| player::change_volume(v as f64 * 100.0));
    ui.on_volume_done(player::save_volume);
    ui.on_toggle_shuffle(cycle_shuffle);
    ui.on_cycle_repeat(player::cycle_repeat);
    ui.on_toggle_favorite(|| {
        if let Some(s) = player::with(|p| p.current().cloned()) {
            app::with_mut(|a| a.toggle_favorite(&s));
        }
    });
    ui.on_open_now_playing(|| {
        with_ui(|ui| ui.set_nowplaying_open(true));
        if let Some(w) = win() {
            look::paint_glass(&w);
        }
        refresh();
    });
    // The cover opens the album, the title the album with the song pointed out, the artist the
    // artist's page. Now Playing slides away first.
    ui.on_np_go(|what| {
        let Some(s) = player::with(|p| p.current().cloned()) else { return };
        if s.is_youtube() {
            return; // no pages for these
        }
        with_ui(|ui| ui.set_nowplaying_open(false));
        match what.as_str() {
            "song" => nav::open_album_at(&s.album_id, &s.id),
            "artist" => nav::open(Route::Artist(s.library_artist().into())),
            _ => nav::open(Route::Album(s.album_id.clone())),
        }
    });
    ui.on_np_group_jump(|i| {
        if i >= 0 {
            player::jump_to_index(i as usize);
        }
    });
    // Dragging the group bar shows where it would land.
    ui.on_np_group_drag(|f| {
        if let Some(g) = with(|s| s.group.clone()) {
            with_ui(|ui| group_bar(ui, &g.lengths, f as f64));
        }
    });
    ui.on_np_group_seek(seek_in_group);
    ui.on_quality_details(dialogs::quality);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn quality_pills() {
        let song = |suffix: &str, bit_depth, sample_rate, bit_rate| Song { suffix: suffix.into(), bit_depth, sample_rate, bit_rate, ..Default::default() };
        let text = |s: &Song, q| quality_pill(s, q).0;
        let flac = song("flac", 24, 96000, 3000);
        assert_eq!(text(&flac, Some(StreamQuality::Original)), "FLAC · 24/96");
        assert_eq!(text(&song("flac", 16, 44100, 900), None), "FLAC · 16/44.1");
        assert_eq!(text(&flac, Some(StreamQuality::Medium)), "MP3 · 192");
        assert_eq!(text(&song("mp3", 0, 44100, 320), None), "MP3 · 320");
    }
}
