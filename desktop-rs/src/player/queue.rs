//! The queue: starting songs, Up Next, shuffle and radio. Linked groups stay whole.

use super::{with, with_mut, Player, QueueShuffle, Repeat};
use crate::app;
use crate::core::linked;
use crate::core::shuffle::name_key;
use crate::core::sync::distinct;
use crate::model::{count, SongRef};
use crate::offline;
use crate::runtime::{bg_then, changed, notify, snack};
use crate::subsonic;
use rand::seq::SliceRandom;
use std::collections::HashMap;

/// The songs that can play now; says so when offline mode leaves none.
fn playable(all: Vec<SongRef>) -> Option<Vec<SongRef>> {
    let any = !all.is_empty();
    let songs = offline::playable(all);
    if any && songs.is_empty() {
        snack("Offline: none of these songs are on this PC.");
    }
    (!songs.is_empty()).then_some(songs)
}

impl Player {
    /// Plays a new queue from its song [index].
    fn start_queue(&mut self, queue: Vec<SongRef>, index: usize, shuffle: QueueShuffle, unshuffled: Option<Vec<SongRef>>, playlist_id: Option<String>) {
        self.queue = queue;
        self.shuffle = shuffle;
        self.unshuffled = unshuffled;
        self.playlist_id = playlist_id;
        self.from_page = None;
        self.queue_changed();
        self.jump(index, None);
    }

    /// Plays the queue's song [index] (from [at] seconds in).
    pub(super) fn jump(&mut self, index: usize, at: Option<f64>) {
        if index < self.queue.len() {
            self.index = index;
            self.load(true, at);
        }
    }

    /// Puts songs into the queue at [at].
    fn insert(&mut self, at: usize, songs: Vec<SongRef>) {
        if let Some(u) = &mut self.unshuffled {
            u.extend(songs.iter().cloned());
        }
        self.queue.splice(at..at, songs);
    }

    /// What comes after the playing song changed.
    fn queue_edited(&mut self) {
        self.rebuild_next();
        self.save_soon();
        self.queue_changed();
    }
}

// ---------------- Starting ----------------

/// Plays [all] from its song [start_at]; true if something started.
pub fn play(all: Vec<SongRef>, start_at: usize, playlist_id: Option<String>) -> bool {
    play_from(all, start_at, playlist_id, true)
}

/// `play`, where `group_from_top` false starts right at the song even in the middle of a linked
/// group ("Play from Here").
pub fn play_from(all: Vec<SongRef>, start_at: usize, playlist_id: Option<String>, group_from_top: bool) -> bool {
    // Offline: leave out what can't play now, starting from the song that was clicked (or the next
    // one that can play).
    let start_at = all.iter().take(start_at).filter(|s| offline::can_play(s)).count();
    let Some(songs) = playable(all) else { return false };
    let start_at = start_at.min(songs.len() - 1);
    let (queue, from) = if group_from_top {
        // A linked group always plays from its first song (as on the phones).
        let ids: Vec<String> = songs.iter().map(|s| s.id.clone()).collect();
        let (order, from) = app::with(|a| linked::arrange(&ids, start_at, |id| a.group(id, playlist_id.as_deref()).map(|g| g.song_ids.clone())));
        let by_id: HashMap<&str, &SongRef> = songs.iter().map(|s| (s.id.as_str(), s)).collect();
        (order.iter().filter_map(|id| by_id.get(id.as_str()).map(|s| (*s).clone())).collect(), from)
    } else {
        (songs, start_at)
    };
    with_mut(|p| p.start_queue(queue, from, QueueShuffle::Off, None, playlist_id));
    true
}

/// Shuffles keeping linked songs together ([smart]: artists spread out) and plays; true if
/// something started.
pub fn shuffle_play(all: Vec<SongRef>, smart: bool, playlist_id: Option<String>) -> bool {
    let Some(songs) = playable(all) else { return false };
    let queue = app::with(|a| a.linked_shuffle(&songs, smart, playlist_id.as_deref()));
    let mode = if smart { QueueShuffle::Smart } else { QueueShuffle::Shuffle };
    with_mut(|p| p.start_queue(queue, 0, mode, Some(songs), playlist_id));
    true
}

/// Notes that the queue just started came from the page [key] (see `Player::from_page`).
pub fn mark_from(key: String) {
    with_mut(|p| p.from_page = Some(key));
    notify(changed::PLAYBACK);
}

/// Song radio: songs like this one (from the server, which asks Last.fm), linked groups kept whole.
pub fn radio(seed: SongRef) {
    let (server, copy) = app::with(|a| (a.server.clone(), a.server_song(&seed)));
    let ask = move || match (server, copy) {
        (Some(c), Some(s)) => subsonic::similar_songs(&c, &s.id, 60).unwrap_or_default(),
        _ => Vec::new(),
    };
    bg_then("radio", ask, move |ids| {
        let songs = app::with(|a| {
            let others = |same: &dyn Fn(&SongRef) -> bool| {
                let mut songs: Vec<SongRef> = a.songs.iter().filter(|s| same(s)).cloned().collect();
                songs.shuffle(&mut rand::rng());
                songs
            };
            let mut found = a.songs_for(&ids);
            found.retain(|s| s.id != seed.id);
            if found.len() < 5 {
                // The server knows too few: more of the artist, then of the genre.
                let artist = name_key(seed.library_artist());
                found.extend(others(&|s| name_key(s.library_artist()) == artist));
                found.extend(others(&|s| !seed.genre.trim().is_empty() && s.genre == seed.genre));
                found.retain(|s| s.id != seed.id);
                found.truncate(60);
            }
            if found.is_empty() { found } else { a.with_groups(&[vec![seed.clone()], found].concat(), None) }
        });
        if songs.is_empty() {
            snack("No songs like this one were found");
        } else if play(songs, 0, None) {
            snack(format!("Radio from {}", seed.title));
        }
    });
}

// ---------------- Up Next ----------------

pub fn play_next(all: Vec<SongRef>) {
    add(all, true);
}

pub fn add_to_queue(all: Vec<SongRef>) {
    add(all, false);
}

/// Adds songs right after the playing one, or at the end. With nothing in the queue, they play.
fn add(all: Vec<SongRef>, next: bool) {
    let Some(songs) = playable(all) else { return };
    if with(|p| p.queue.is_empty()) {
        play(songs, 0, None);
        return;
    }
    let songs_text = count(songs.len(), "song");
    snack(match (songs.len(), next) {
        (1, true) => "Playing next".into(),
        (1, false) => "Added to queue".into(),
        (_, true) => format!("{songs_text} playing next"),
        (_, false) => format!("Added {songs_text} to queue"),
    });
    with_mut(|p| {
        let at = if next { p.index + 1 } else { p.queue.len() };
        p.insert(at, songs);
        p.queue_edited();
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
        p.insert(at, vec![s]);
        p.queue_changed();
        p.jump(at, None);
    });
}

pub fn jump_to_up_next(offset: usize) {
    with_mut(|p| p.jump(p.index + 1 + offset, None));
}

/// Plays the queue's song at [i] (Now Playing's linked group strip).
pub fn jump_to_index(i: usize) {
    with_mut(|p| {
        if i != p.index {
            p.jump(i, None);
        }
    });
}

/// Plays the queue's song at [i] from `seconds` in (dragging Now Playing's linked group bar).
pub fn jump_to_index_at(i: usize, seconds: f64) {
    with_mut(|p| if i == p.index { p.seek_to(seconds) } else { p.jump(i, Some(seconds)) });
}

pub fn remove_from_up_next(offset: usize) {
    with_mut(|p| {
        let i = p.index + 1 + offset;
        if i < p.queue.len() {
            let removed = p.queue.remove(i);
            if let Some(u) = &mut p.unshuffled {
                u.retain(|s| s.id != removed.id);
            }
            p.queue_edited();
        }
    });
}

pub fn move_in_up_next(from: usize, to: usize) {
    with_mut(|p| {
        let n = p.up_next().len();
        if from < n && to < n && from != to {
            let first = p.index + 1;
            let x = p.queue.remove(first + from);
            p.queue.insert(first + to, x);
            p.queue_edited();
        }
    });
}

/// Links the Up Next songs at [offsets] (in the order picked) everywhere, and gathers them in the
/// queue right after the first one picked, as on the Android phone.
pub fn link_in_up_next(offsets: &[usize]) {
    let rest = with(|p| p.up_next().to_vec());
    let picked: Vec<usize> = distinct(offsets.iter().copied()).into_iter().filter(|i| *i < rest.len()).collect();
    if picked.len() < 2 {
        snack("Select at least 2 songs to link");
        return;
    }
    if picked.iter().any(|i| rest[*i].is_youtube()) {
        snack("Songs from YouTube Music can't be linked yet");
        return;
    }
    let ids: Vec<String> = picked.iter().map(|i| rest[*i].id.clone()).collect();
    app::with_mut(|a| a.link(&ids, None));
    with_mut(|p| {
        p.queue.truncate(p.index + 1);
        p.queue.extend(linked::queue_gather_items(&rest, &picked));
        p.queue_edited();
    });
}

// ---------------- Repeat and shuffle ----------------

pub fn cycle_repeat() {
    with_mut(|p| {
        p.repeat = match p.repeat {
            Repeat::Off => Repeat::All,
            Repeat::All => Repeat::One,
            Repeat::One => Repeat::Off,
        };
        p.rebuild_next();
        p.save_soon();
    });
    notify(changed::PLAYBACK);
}

/// Up Next's shuffle: reshuffles what's after the playing song (the rest of its linked group stays
/// right after it), or puts the queue back.
pub fn change_shuffle(mode: QueueShuffle) {
    with_mut(|p| {
        p.shuffle = mode;
        let Some(playing) = p.current().cloned() else { return };
        if mode != QueueShuffle::Off {
            let queue = app::with(|a| {
                let list = p.playlist_id.as_deref();
                let group = a.group(&playing.id, list).map_or(&[][..], |g| &g.song_ids);
                let after = group.iter().position(|id| *id == playing.id).map_or(&[][..], |at| &group[at + 1..]);
                let (mut stay, others): (Vec<SongRef>, Vec<SongRef>) = p.up_next().iter().cloned().partition(|s| after.contains(&s.id));
                stay.sort_by_key(|s| after.iter().position(|id| *id == s.id));
                [vec![playing], stay, a.linked_shuffle(&others, mode == QueueShuffle::Smart, list)].concat()
            });
            let before = std::mem::replace(&mut p.queue, queue);
            p.unshuffled.get_or_insert(before);
            p.index = 0;
        } else if let Some(original) = p.unshuffled.take() {
            if let Some(at) = original.iter().position(|s| s.id == playing.id) {
                p.queue = original[at..].to_vec();
                p.index = 0;
            }
        }
        p.queue_edited();
    });
    notify(changed::PLAYBACK);
}
