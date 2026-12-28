//! The queue: starting songs, Up Next, shuffle and radio. Linked groups stay whole.
//!
//! Up Next has two parts in one list: the Queue (songs added by hand) and Continue Playing. See `core::hand_queue`.

use super::{with, with_mut, Player, Queued, QueueShuffle, Repeat};
use crate::app;
use crate::core::{hand_queue, linked};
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

fn started(songs: Vec<SongRef>) -> Vec<Queued> {
    songs.into_iter().map(|song| Queued { song, by_hand: false }).collect()
}

impl Player {
    /// Plays a new queue from its song [index]. Songs still in the Queue stay in it.
    fn start_queue(&mut self, queue: Vec<SongRef>, index: usize, shuffle: QueueShuffle, unshuffled: Option<Vec<SongRef>>, playlist_id: Option<String>) {
        let by_hand = self.up_next().iter().filter(|q| q.by_hand).cloned().collect();
        self.queue = started(queue);
        self.index = index;
        self.shuffle = shuffle;
        self.unshuffled = unshuffled;
        self.playlist_id = playlist_id;
        self.from_page = None;
        self.put_in_queue(by_hand, true);
        self.queue_changed();
        self.jump(index, None);
    }

    fn ids(&self) -> Vec<String> {
        self.queue.iter().map(|q| q.id.clone()).collect()
    }

    fn marks(&self) -> Vec<bool> {
        self.queue.iter().map(|q| q.by_hand).collect()
    }

    /// The linked group of the queue's song at [index] (its playlist's own links first), or nothing.
    fn group_at(&self, index: usize) -> Vec<String> {
        let list = self.playlist_id.as_deref();
        self.queue.get(index).and_then(|q| app::with(|a| a.group(&q.id, list).map(|g| g.song_ids.clone()))).unwrap_or_default()
    }

    /// The Queue and what's around it, after the playing song.
    pub fn parts(&self) -> hand_queue::Parts {
        hand_queue::parts(&self.marks(), self.index)
    }

    /// Puts songs in the Queue: at its start ([next]) or its end.
    fn put_in_queue(&mut self, songs: Vec<Queued>, next: bool) {
        let at = hand_queue::place(&self.ids(), &self.marks(), self.index, &self.group_at(self.index), next);
        self.queue.splice(at..at, songs);
    }

    /// Plays the queue's song [index] (from [at] seconds in). The Queue comes after it.
    pub(super) fn jump(&mut self, index: usize, at: Option<f64>) {
        if index >= self.queue.len() {
            return;
        }
        let moves = hand_queue::moves(&self.ids(), &self.marks(), self.index, index, &self.group_at(index));
        // The Queue was before this song, and moves after it.
        let before: usize = moves.iter().filter(|(block, _)| block.end <= index).map(|(block, _)| block.len()).sum();
        if !moves.is_empty() {
            hand_queue::apply(&mut self.queue, moves);
            self.queue_changed();
        }
        self.index = index - before;
        self.load(true, at);
    }

    /// On to the song `after` gave. Around again with Repeat All, the songs added by hand are gone: they've been played.
    pub(super) fn go_on(&mut self, next: usize) {
        if next < self.index && self.queue.iter().any(|q| q.by_hand) {
            let mut at = 0..;
            self.queue.retain(|q| at.next() == Some(next) || !q.by_hand);
            self.index = 0;
            self.queue_changed();
        } else {
            self.index = next;
        }
    }

    /// Puts the song at [i] in the Queue, or takes it out. Continue Playing's own order (shuffle off) follows.
    fn mark(&mut self, i: usize, by_hand: bool) {
        let q = &mut self.queue[i];
        if std::mem::replace(&mut q.by_hand, by_hand) == by_hand {
            return;
        }
        if !by_hand {
            self.add_to_order(i);
        } else if let Some(u) = &mut self.unshuffled {
            if let Some(at) = u.iter().position(|s| s.id == q.id) {
                u.remove(at);
            }
        }
    }

    /// The song at [i] is new in Continue Playing: in its own order (shuffle off) it goes after the same song as here. (At
    /// the end, turning shuffle off while it plays would leave nothing after it.)
    fn add_to_order(&mut self, i: usize) {
        let Some(u) = &mut self.unshuffled else { return };
        let before = self.queue[..i].iter().rev().filter(|q| !q.by_hand).find_map(|q| u.iter().position(|s| s.id == q.id));
        u.insert(before.map_or(0, |at| at + 1), self.queue[i].song.clone());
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

/// Adds songs to the Queue, at its start or its end. With nothing playing, they play.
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
        p.put_in_queue(songs.into_iter().map(|song| Queued { song, by_hand: true }).collect(), next);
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
        p.queue.insert(at, Queued { song: s, by_hand: false });
        p.add_to_order(at);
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
            if let Some(u) = p.unshuffled.as_mut().filter(|_| !removed.by_hand) {
                u.retain(|s| s.id != removed.id);
            }
            p.queue_edited();
        }
    });
}

/// Empties the Queue; Continue Playing stays.
pub fn clear_queue() {
    with_mut(|p| {
        let first = p.index + 1 + p.parts().lead;
        p.queue.drain(first..first + p.parts().queued);
        p.queue_edited();
    });
    snack("Queue cleared");
}

/// Moves an Up Next song, into the Queue ([by_hand]) or into Continue Playing.
pub fn move_in_up_next(from: usize, to: usize, by_hand: bool) {
    with_mut(|p| {
        let n = p.up_next().len();
        if from < n && to < n {
            let first = p.index + 1;
            let x = p.queue.remove(first + from);
            p.queue.insert(first + to, x);
            p.mark(first + to, by_hand);
            p.queue_edited();
        }
    });
}

/// Links the Up Next songs at [offsets] (in the order picked) everywhere, and gathers them in the
/// queue right after the first one picked (in the Queue, if that one is), as on the Android phone.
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
        let first = p.index + 1;
        let by_hand = rest[picked[0]].by_hand;
        picked.iter().for_each(|i| p.mark(first + i, by_hand));
        let rest = p.queue.split_off(first);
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

/// Up Next's shuffle: reshuffles Continue Playing after the playing song (the rest of its linked group stays
/// right after it), or puts it back in its order. The Queue stays as it is.
pub fn change_shuffle(mode: QueueShuffle) {
    with_mut(|p| {
        p.shuffle = mode;
        let Some(playing) = p.queue.get(p.index).cloned() else { return };
        let (by_hand, rest): (Vec<Queued>, Vec<Queued>) = p.up_next().iter().cloned().partition(|q| q.by_hand);
        let rest: Vec<SongRef> = rest.into_iter().map(|q| q.song).collect();
        let next = if mode != QueueShuffle::Off {
            let before = p.queue.iter().filter(|q| !q.by_hand).map(|q| q.song.clone()).collect();
            p.unshuffled.get_or_insert(before);
            let group = p.group_at(p.index);
            let after = group.iter().position(|id| *id == playing.id).map_or(&[][..], |at| &group[at + 1..]);
            let (mut stay, others): (Vec<SongRef>, Vec<SongRef>) = rest.into_iter().partition(|s| after.contains(&s.id));
            stay.sort_by_key(|s| after.iter().position(|id| *id == s.id));
            stay.extend(app::with(|a| a.linked_shuffle(&others, mode == QueueShuffle::Smart, p.playlist_id.as_deref())));
            stay
        } else if let Some(original) = p.unshuffled.take() {
            let played = &p.queue[..=p.index];
            back_in_order(&original, played, rest)
        } else {
            return p.queue_edited();
        };
        p.queue = std::iter::once(playing).chain(started(next)).collect();
        p.index = 0;
        p.put_in_queue(by_hand, true);
        p.queue_edited();
    });
    notify(changed::PLAYBACK);
}

/// Shuffle off: what follows in Continue Playing's [original] order, from the last song of it that played ([played] ends
/// with the playing one, which can be from the Queue). If none of it did, the [rest] in that order.
fn back_in_order(original: &[SongRef], played: &[Queued], mut rest: Vec<SongRef>) -> Vec<SongRef> {
    let place = |id: &str| original.iter().position(|s| s.id == id);
    match played.iter().rev().filter(|q| !q.by_hand).find_map(|q| place(&q.id)) {
        Some(at) => original[at + 1..].to_vec(),
        None => {
            rest.sort_by_key(|s| place(&s.id).unwrap_or(usize::MAX));
            rest
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::Song;
    use std::sync::Arc;

    /// A capital is a song added by hand.
    fn player(songs: &str, index: usize) -> Player {
        let mut p = Player::new();
        p.queue = songs.chars().map(|c| Queued { song: song(c), by_hand: c.is_uppercase() }).collect();
        p.index = index;
        p
    }
    fn song(c: char) -> SongRef {
        Arc::new(Song { id: c.to_lowercase().to_string(), ..Default::default() })
    }
    fn shown(p: &Player) -> String {
        p.queue.iter().map(|q| if q.by_hand { q.id.to_uppercase() } else { q.id.clone() }).collect()
    }

    #[test]
    fn songs_added_by_hand_play_once_with_repeat_all() {
        let mut p = player("aXbY", 3);
        assert_eq!(p.after(), None);
        p.repeat = Repeat::All;
        p.go_on(p.after().unwrap());
        assert_eq!((shown(&p).as_str(), p.index), ("ab", 0));
        // The playing song was from the Queue, and first since shuffle was turned on.
        let mut p = player("Xab", 2);
        p.repeat = Repeat::All;
        assert_eq!(p.after(), Some(1));
        p.go_on(1);
        assert_eq!((shown(&p).as_str(), p.index), ("ab", 0));
        let mut p = player("X", 0);
        p.repeat = Repeat::All;
        p.go_on(p.after().unwrap());
        assert_eq!((shown(&p).as_str(), p.index), ("X", 0));
    }

    #[test]
    fn starting_something_else_keeps_the_queue() {
        let mut p = player("aXYb", 0);
        p.start_queue("cde".chars().map(song).collect(), 1, QueueShuffle::Off, None, None);
        assert_eq!((shown(&p).as_str(), p.index), ("cdXYe", 1));
    }

    #[test]
    fn jumping_keeps_the_queue_next() {
        let mut p = player("aXYbcd", 0);
        p.jump(4, None); // c
        assert_eq!((shown(&p).as_str(), p.index), ("abcXYd", 2));
        p.jump(1, None);
        assert_eq!((shown(&p).as_str(), p.index), ("abXYcd", 1));
    }

    #[test]
    fn shuffle_off_goes_on_after_the_last_song_of_the_playlist() {
        let original: Vec<SongRef> = "abcde".chars().map(song).collect();
        let ids = |songs: Vec<SongRef>| songs.iter().map(|s| s.id.clone()).collect::<String>();
        assert_eq!(ids(back_in_order(&original, &player("db", 1).queue, Vec::new())), "cde");
        assert_eq!(ids(back_in_order(&original, &player("dcX", 2).queue, Vec::new())), "de");
        // Nothing of it played since: what's left, in order.
        assert_eq!(ids(back_in_order(&original, &player("X", 0).queue, "ecz".chars().map(song).collect())), "cez");
    }

    #[test]
    fn a_song_dragged_out_of_the_queue_stays_when_shuffle_goes_off() {
        let order = |p: &Player| p.unshuffled.iter().flatten().map(|s| s.id.clone()).collect::<String>();
        let mut p = player("cXab", 0);
        p.unshuffled = Some("abc".chars().map(song).collect());
        p.queue.swap(1, 2); // dragged to after a
        p.mark(2, false);
        assert_eq!((shown(&p).as_str(), order(&p).as_str()), ("caxb", "axbc"));
        p.mark(3, true);
        assert_eq!(order(&p), "axc");
        // Nothing of the playlist before it.
        let mut p = player("XYa", 0);
        p.unshuffled = Some("a".chars().map(song).collect());
        p.mark(1, false);
        assert_eq!(order(&p), "ya");
    }
}
