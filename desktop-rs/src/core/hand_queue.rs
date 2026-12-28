//! Up Next in two parts (`HandQueue` in :core): the Queue, songs added by hand (Play Next, Add to Queue), each played
//! once; and Continue Playing, what you started, in its order or shuffled.
//!
//! Both are one list, with a mark on the songs added by hand (`by_hand`). After the playing song come first the rest of its
//! linked group ("lead"), so linked songs stay together, then the Queue, then the rest of Continue Playing.

use std::ops::Range;

/// After the playing song: `lead` songs of Continue Playing come before the Queue, which has `queued`.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Parts {
    pub lead: usize,
    pub queued: usize,
}

/// These songs move together, so that the first ends up at the second (counted without them).
pub type Move = (Range<usize>, usize);

pub fn parts(by_hand: &[bool], index: usize) -> Parts {
    let after = by_hand.get(index + 1..).unwrap_or_default();
    let Some(lead) = after.iter().position(|x| *x) else { return Parts::default() };
    Parts { lead, queued: after[lead..].iter().take_while(|x| **x).count() }
}

/// How many songs right after the one at `index` go on with its linked `group`, in the group's order.
pub fn linked_rest<T: PartialEq>(ids: &[T], index: usize, group: &[T]) -> usize {
    let place = |id: &T| group.iter().position(|g| g == id);
    let Some(mut at) = ids.get(index).and_then(place) else { return 0 };
    let goes_on = |id: &&T| place(id).filter(|next| *next > at).map(|next| at = next).is_some();
    ids[index + 1..].iter().take_while(goes_on).count()
}

/// Where songs go in: at the start of the Queue (`next`), else at its end. `group`: the playing song's.
pub fn place<T: PartialEq>(ids: &[T], by_hand: &[bool], index: usize, group: &[T], next: bool) -> usize {
    if ids.is_empty() {
        return 0;
    }
    let after_group = index + 1 + linked_rest(ids, index, group);
    let p = parts(by_hand, index);
    if p.queued == 0 {
        return after_group;
    }
    after_group.max(index + 1 + p.lead + if next { 0 } else { p.queued })
}

/// Another song plays: it was `from`, now it's `to`. What to move, one after the other, so that the Queue comes next again:
/// it isn't skipped by jumping to a song after it, and going back doesn't put songs before it.
/// `group`: the linked group of the song at `to`.
pub fn moves<T: PartialEq>(ids: &[T], by_hand: &[bool], from: usize, to: usize, group: &[T]) -> Vec<Move> {
    if from >= ids.len() || to >= ids.len() || from == to {
        return Vec::new();
    }
    let rest = linked_rest(ids, to, group);
    if to > from {
        let p = parts(by_hand, from);
        let start = from + 1 + p.lead;
        if p.queued == 0 || to < start + p.queued {
            return Vec::new();
        }
        return vec![(start..start + p.queued, to - p.queued + 1 + rest)];
    }
    let mut out = Vec::new();
    let Some(mut i) = (to + 1..ids.len()).find(|i| by_hand[*i]) else { return out };
    let mut at = i.min(to + 1 + rest);
    while i < ids.len() {
        if !by_hand[i] {
            i += 1;
            continue;
        }
        let until = (i..ids.len()).find(|k| !by_hand[*k]).unwrap_or(ids.len());
        if i != at {
            out.push((i..until, at));
        }
        at += until - i;
        i = until;
    }
    out
}

/// Does `moves` in `items`.
pub fn apply<T>(items: &mut Vec<T>, moves: Vec<Move>) {
    for (block, to) in moves {
        let block: Vec<T> = items.drain(block).collect();
        items.splice(to..to, block);
    }
}

/// Dragging in Up Next. Its rows are the songs after the playing one, and while there's a Queue two titles: "Queue" before its
/// first song, "Continue Playing" after its last. The song at `song` is dropped as row `row` (counted without it): its new
/// place among the songs, and whether that's in the Queue.
pub fn landing(p: Parts, song: usize, row: usize) -> (usize, bool) {
    if p.queued == 0 {
        return (row, false);
    }
    let before = if song < p.lead { p.lead - 1 } else { p.lead };
    let in_queue = if (p.lead..p.lead + p.queued).contains(&song) { p.queued - 1 } else { p.queued };
    // Nothing goes above "Queue", unless linked songs are there already.
    let at = if p.lead == 0 { row.max(1) } else { row };
    if at <= before {
        (at, false)
    } else if at <= before + 1 + in_queue {
        (at - 1, true)
    } else {
        (at - 2, false)
    }
}

/// The row of the song at `song`, titles counted (`landing`).
pub fn row(p: Parts, song: usize) -> usize {
    match song {
        _ if p.queued == 0 || song < p.lead => song,
        _ if song < p.lead + p.queued => song + 1,
        _ => song + 2,
    }
}

/// Lists as text: a capital is a song added by hand. The same cases as `HandQueueTest` in :core.
#[cfg(test)]
mod tests {
    use super::*;

    fn read(s: &str) -> (Vec<char>, Vec<bool>) {
        (s.to_lowercase().chars().collect(), s.chars().map(|c| c.is_uppercase()).collect())
    }
    fn group(s: &str) -> Vec<char> {
        s.chars().collect()
    }
    fn put(s: &str, playing: char, g: &str, next: bool) -> usize {
        let (ids, hand) = read(s);
        place(&ids, &hand, s.find(playing).unwrap(), &group(g), next)
    }
    fn go(s: &str, from: char, to: char, g: &str) -> String {
        let (ids, hand) = read(s);
        let mut all: Vec<char> = s.chars().collect();
        apply(&mut all, moves(&ids, &hand, s.find(from).unwrap(), s.find(to).unwrap(), &group(g)));
        all.into_iter().collect()
    }

    #[test]
    fn next_goes_first_and_last_goes_last_in_the_queue() {
        assert_eq!((put("abc", 'a', "", true), put("abc", 'a', "", false)), (1, 1));
        assert_eq!((put("aXYbc", 'a', "", true), put("aXYbc", 'a', "", false)), (1, 3));
        assert_eq!(put("a", 'a', "", false), 1);
        assert_eq!(place::<char>(&[], &[], 0, &[], true), 0);
        assert_eq!(put("aXbc", 'b', "", false), 3);
    }

    #[test]
    fn linked_songs_finish_first() {
        assert_eq!(put("abcde", 'a', "abc", true), 3);
        assert_eq!((put("abcXde", 'a', "abc", true), put("abcXde", 'a', "abc", false)), (3, 4));
        assert_eq!((put("aXYZWb", 'X', "xyz", true), put("aXYZWb", 'X', "xyz", false)), (4, 5));
        assert_eq!(put("acbd", 'c', "abc", true), 2);
    }

    #[test]
    fn jumping_ahead_keeps_the_queue() {
        assert_eq!(go("aXYbcde", 'a', 'd', ""), "abcdXYe");
        assert_eq!(go("aXYbcde", 'a', 'd', "abc"), "abcdXYe");
        assert_eq!(go("aXYbcdef", 'a', 'd', "de"), "abcdeXYf");
        assert_eq!(go("abXYcd", 'a', 'b', "ab"), "abXYcd");
        assert_eq!(go("aXYbc", 'a', 'X', ""), "aXYbc");
        assert_eq!(go("aXYbc", 'a', 'Y', ""), "aXYbc");
        assert_eq!(go("aXYbc", 'Y', 'b', ""), "aXYbc");
    }

    #[test]
    fn going_back_keeps_the_queue_next() {
        assert_eq!(go("abXYc", 'b', 'a', ""), "aXYbc");
        assert_eq!(go("aXYbc", 'X', 'a', ""), "aXYbc");
        assert_eq!(go("aXbYc", 'b', 'a', ""), "aXYbc");
        assert_eq!(go("abcXd", 'b', 'a', "abc"), "abcXd");
        assert_eq!(go("abc", 'c', 'a', ""), "abc");
    }

    #[test]
    fn the_two_parts() {
        let of = |s: &str, i| parts(&read(s).1, i);
        assert_eq!(of("aXYb", 0), Parts { lead: 0, queued: 2 });
        assert_eq!(of("abXc", 0), Parts { lead: 1, queued: 1 });
        assert_eq!(of("Xab", 1), Parts::default());
        assert_eq!(of("XY", 0), Parts { lead: 0, queued: 1 });
        assert_eq!(of("", 0), Parts::default());
    }

    #[test]
    fn dropping_in_either_part() {
        // Rows: Queue, X, Y, Continue Playing, a, b
        let p = Parts { lead: 0, queued: 2 };
        assert_eq!([0, 1, 2, 3].map(|i| row(p, i)), [1, 2, 4, 5]);
        assert_eq!((landing(p, 2, 0), landing(p, 2, 1)), ((0, true), (0, true)));
        assert_eq!((landing(p, 2, 3), landing(p, 2, 4)), ((2, true), (2, false)));
        assert_eq!((landing(p, 1, 3), landing(p, 0, 5)), ((1, false), (3, false)));
        // Rows: a, b, Queue, X, Continue Playing, c
        let led = Parts { lead: 2, queued: 1 };
        assert_eq!([0, 1, 2, 3].map(|i| row(led, i)), [0, 1, 3, 5]);
        assert_eq!((landing(led, 3, 0), landing(led, 3, 3), landing(led, 0, 2)), ((0, false), (2, true), (1, true)));
        assert_eq!(landing(Parts::default(), 1, 4), (4, false));
        for p in [p, led] {
            for i in 0..4 {
                assert_eq!(landing(p, i, row(p, i)), (i, (p.lead..p.lead + p.queued).contains(&i)));
            }
        }
    }
}
