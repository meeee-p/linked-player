//! Linked songs in lists: playing from a group's top (LinkedStart), linking from Up Next
//! (QueueLink), moving linked blocks (LinkedBlocks), gathering a dragged song's group, hex colors.

use std::ops::RangeInclusive;

/// Returns the list to play and where to start, so a linked group plays from its first song.
pub fn arrange<T: Clone + PartialEq>(ids: &[T], start: usize, group: impl Fn(&T) -> Option<Vec<T>>) -> (Vec<T>, usize) {
    let Some(id) = ids.get(start) else { return (ids.to_vec(), start) };
    let Some(g) = group(id) else { return (ids.to_vec(), start) };
    let pos = g.iter().position(|x| x == id).unwrap_or(0);
    let before: Vec<T> = g[..pos].iter().filter(|x| ids.contains(x)).cloned().collect();
    if before.is_empty() {
        return (ids.to_vec(), start);
    }
    if start >= before.len() && ids[start - before.len()..start] == before[..] {
        return (ids.to_vec(), start - before.len());
    }
    let mut out = ids.to_vec();
    let mut at = start;
    for b in &before {
        if let Some(i) = out.iter().position(|x| x == b) {
            out.remove(i);
            if i < at {
                at -= 1;
            }
        }
    }
    for (k, b) in before.iter().enumerate() {
        out.insert(at + k, b.clone());
    }
    (out, at)
}

/// Play Next / Add to Queue: each song brings its whole linked group, in the group's order, where
/// the song was; a song already brought in by an earlier one isn't added twice (`LinkedStart.withGroups`).
pub fn with_groups<T: Clone + PartialEq>(ids: &[T], group: impl Fn(&T) -> Option<Vec<T>>) -> Vec<T> {
    let mut out: Vec<T> = Vec::new();
    for id in ids {
        let g = group(id).filter(|g| g.contains(id)).unwrap_or_else(|| vec![id.clone()]);
        for x in g {
            if !out.contains(&x) {
                out.push(x);
            }
        }
    }
    out
}

/// The "End of linked group" sleep timer: stop after `current` when it's the group's last song in
/// the queue, i.e. `next` (None at the end) isn't in the group too; a song outside the group stops
/// at its own end (`LinkedStart.stopsAfter`).
pub fn stops_after<T: PartialEq>(current: &T, next: Option<&T>, group: &[T]) -> bool {
    !group.contains(current) || next.is_none_or(|n| !group.contains(n) || n == current)
}

/// A saved queue put back when some of its songs are gone (`kept` says which are still there):
/// where to start among the songs that are left, and whether that's the saved song itself (else
/// it's the next one left, from its beginning). `SavedPlace.resumeAt` in :core.
pub fn resume_at(ids: &[String], index: usize, kept: impl Fn(&str) -> bool) -> (usize, bool) {
    let before = ids.iter().take(index).filter(|id| kept(id)).count();
    if ids.get(index).is_some_and(|id| kept(id)) {
        return (before, true);
    }
    let left = before + ids.iter().skip(index).filter(|id| kept(id)).count();
    (before.min(left.saturating_sub(1)), false)
}

/// Positions 0..size with [picked] (in pick order) gathered after the first picked.
pub fn queue_gather(size: usize, picked: &[usize]) -> Vec<usize> {
    let mut order: Vec<usize> = (0..size).collect();
    let mut keep: Vec<usize> = Vec::new();
    for &p in picked {
        if p < size && !keep.contains(&p) {
            keep.push(p);
        }
    }
    for k in 1..keep.len() {
        let prev = order.iter().position(|&x| x == keep[k - 1]).unwrap();
        let from = order.iter().position(|&x| x == keep[k]).unwrap();
        let to = if from > prev { prev + 1 } else { prev };
        if from != to {
            let v = order.remove(from);
            order.insert(to, v);
        }
    }
    order
}

pub fn queue_gather_items<T: Clone>(items: &[T], picked: &[usize]) -> Vec<T> {
    queue_gather(items.len(), picked).into_iter().map(|i| items[i].clone()).collect()
}

/// The block (index range) holding [index]: neighbours in the same group.
pub fn block_at(ids: &[String], index: usize, group_of: &dyn Fn(&str) -> Option<String>) -> RangeInclusive<usize> {
    let Some(g) = group_of(&ids[index]) else { return index..=index };
    let mut s = index;
    while s > 0 && group_of(&ids[s - 1]).as_ref() == Some(&g) {
        s -= 1;
    }
    let mut e = index;
    while e + 1 < ids.len() && group_of(&ids[e + 1]).as_ref() == Some(&g) {
        e += 1;
    }
    s..=e
}

pub fn blocks(ids: &[String], group_of: &dyn Fn(&str) -> Option<String>) -> Vec<RangeInclusive<usize>> {
    let mut out = Vec::new();
    let mut i = 0;
    while i < ids.len() {
        let b = block_at(ids, i, group_of);
        i = b.end() + 1;
        out.push(b);
    }
    out
}

/// Moves [song_id]'s block past [target_id]'s block, toward it.
pub fn move_block(ids: &[String], song_id: &str, target_id: &str, group_of: &dyn Fn(&str) -> Option<String>) -> Vec<String> {
    let from = ids.iter().position(|x| x == song_id);
    let to = ids.iter().position(|x| x == target_id);
    let (Some(from), Some(to)) = (from, to) else { return ids.to_vec() };
    if from == to {
        return ids.to_vec();
    }
    let own = block_at(ids, from, group_of);
    let target = block_at(ids, to, group_of);
    if own == target || own.contains(&to) {
        return ids.to_vec();
    }
    let moving: Vec<String> = ids[*own.start()..=*own.end()].to_vec();
    let mut rest: Vec<String> = ids.iter().enumerate().filter(|(i, _)| !own.contains(i)).map(|(_, x)| x.clone()).collect();
    let insert_at = if *target.start() > *own.end() { target.end() + 1 - moving.len() } else { *target.start() };
    for (k, m) in moving.into_iter().enumerate() {
        rest.insert(insert_at + k, m);
    }
    rest
}

/// How many rows a dragged block has passed, moved [rows] rows (down when positive): [after] are
/// the lengths of the blocks below it, nearest first, [before] those above it, nearest first. A
/// block is passed once the dragged block's edge reaches its middle, so a linked group is jumped
/// over whole, the way it will land.
pub fn drag_rows(after: &[usize], before: &[usize], rows: f32) -> i32 {
    let (blocks, dist) = if rows >= 0.0 { (after, rows) } else { (before, -rows) };
    let mut passed = 0usize;
    for &len in blocks {
        if dist >= passed as f32 + len as f32 / 2.0 {
            passed += len;
        } else {
            break;
        }
    }
    if rows >= 0.0 { passed as i32 } else { -(passed as i32) }
}

/// [order] with the rest of [moved]'s linked [group] brought next to it, in the group's order.
pub fn gather_group(order: &[String], moved: &str, group: &[String]) -> Vec<String> {
    if !group.iter().any(|x| x == moved) || !order.iter().any(|x| x == moved) {
        return order.to_vec();
    }
    let members: Vec<String> = group.iter().filter(|x| order.contains(x)).cloned().collect();
    if members.len() < 2 {
        return order.to_vec();
    }
    let rest: Vec<String> = order.iter().filter(|x| !members.contains(x) || x.as_str() == moved).cloned().collect();
    let at = rest.iter().position(|x| x == moved).unwrap();
    let mut out = rest[..at].to_vec();
    out.extend(members);
    out.extend(rest[at + 1..].iter().cloned());
    out
}

/// "#RRGGBB" text to ARGB (signed, like Kotlin's Int) and back.
/// A linked group's automatic name, from its song titles in play order: "Intro → Song" for two,
/// "Intro → … → Finale" for more. Same as `LinkedNames.auto` in :core (Android, iPhone).
pub fn auto_name(titles: &[&str]) -> String {
    let t: Vec<&str> = titles.iter().map(|x| x.trim()).filter(|x| !x.is_empty()).collect();
    match t.len() {
        0 => "Linked songs".to_string(),
        1 => t[0].to_string(),
        2 => format!("{} → {}", t[0], t[1]),
        _ => format!("{} → … → {}", t[0], t[t.len() - 1]),
    }
}

/// The name shown: the one given by hand, else the automatic one.
pub fn shown_name(name: Option<&str>, titles: &[&str]) -> String {
    match name.map(str::trim).filter(|n| !n.is_empty()) {
        Some(n) => n.to_string(),
        None => auto_name(titles),
    }
}

/// The Linked page's search: every typed word is in the group's name or one of its songs' titles
/// or artists (any case). Same as `LinkedNames.matches`.
pub fn group_matches(query: &str, name: Option<&str>, titles: &[&str], artists: &[&str]) -> bool {
    let words: Vec<String> = query.to_lowercase().split_whitespace().map(str::to_string).collect();
    if words.is_empty() {
        return true;
    }
    let text = std::iter::once(shown_name(name, titles)).chain(titles.iter().map(|x| x.to_string())).chain(artists.iter().map(|x| x.to_string())).collect::<Vec<_>>().join(" ").to_lowercase();
    words.iter().all(|w| text.contains(w.as_str()))
}

pub fn hex_parse(text: &str) -> Option<i32> {
    let mut t: String = text.trim().trim_start_matches('#').to_string();
    if t.len() == 3 {
        t = t.chars().flat_map(|c| [c, c]).collect();
    }
    if t.len() == 8 {
        t = t[2..].to_string();
    }
    if t.len() != 6 || !t.chars().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    Some((0xFF00_0000u32 | u32::from_str_radix(&t, 16).ok()?) as i32)
}

pub fn hex_format(argb: i32) -> String {
    format!("#{:06X}", (argb as u32) & 0xFFFFFF)
}

/// Now Playing's second bar while a linked group plays (`GroupProgress` in :core): lengths in ms,
/// one per song of the group in order; an unknown length (0 or less) takes no room.
pub fn group_total(lengths: &[i64]) -> i64 {
    lengths.iter().map(|l| (*l).max(0)).sum()
}

/// The group's songs playing together around `current` in `queue` (`GroupProgress.queueRun`):
/// the longest stretch of neighbouring entries holding `current` that are songs of `group` in the
/// group's order. None when fewer than two are together.
pub fn queue_run<T: PartialEq>(queue: &[T], current: usize, group: &[T]) -> Option<(usize, usize)> {
    let at = |i: usize| group.iter().position(|g| *g == queue[i]);
    if current >= queue.len() {
        return None;
    }
    at(current)?;
    let mut from = current;
    while from > 0 {
        match (at(from - 1), at(from)) {
            (Some(a), Some(b)) if a < b => from -= 1,
            _ => break,
        }
    }
    let mut to = current;
    while to + 1 < queue.len() {
        match (at(to), at(to + 1)) {
            (Some(a), Some(b)) if b > a => to += 1,
            _ => break,
        }
    }
    (to > from).then_some((from, to))
}

/// Time played in the group: the songs before `playing`, then `position` into it.
pub fn group_elapsed(lengths: &[i64], playing: usize, position: i64) -> i64 {
    if playing >= lengths.len() {
        return 0;
    }
    group_total(&lengths[..playing]) + position.clamp(0, lengths[playing].max(0))
}

/// 0…1 through the group.
pub fn group_fraction(lengths: &[i64], playing: usize, position: i64) -> f64 {
    let total = group_total(lengths);
    if total <= 0 {
        return 0.0;
    }
    (group_elapsed(lengths, playing, position) as f64 / total as f64).clamp(0.0, 1.0)
}

/// Where `fraction` (0…1) of the group falls: (song in the group, ms into it). The very end lands
/// just before the last song ends.
pub fn group_spot(lengths: &[i64], fraction: f64) -> (usize, i64) {
    let total = group_total(lengths);
    if lengths.is_empty() || total <= 0 {
        return (0, 0);
    }
    let mut at = (fraction.clamp(0.0, 1.0) * total as f64) as i64;
    for (i, raw) in lengths.iter().enumerate() {
        let len = (*raw).max(0);
        if len <= 0 {
            continue;
        }
        if at < len {
            return (i, at);
        }
        at -= len;
    }
    let last = lengths.iter().rposition(|l| *l > 0).unwrap_or(0);
    (last, (lengths[last] - 1000).max(0))
}

#[cfg(test)]
mod tests {
    #[test]
    fn a_saved_queue_resumes_at_its_song() {
        let ids: Vec<String> = ["a", "b", "c", "d"].map(String::from).to_vec();
        let at = |index: usize, gone: &str| super::resume_at(&ids, index, |x| !gone.contains(x));
        assert_eq!(at(2, ""), (2, true));
        assert_eq!(at(2, "a"), (1, true)); // a song before it is gone
        assert_eq!(at(2, "d"), (2, true));
        assert_eq!(at(2, "c"), (2, false)); // it's gone itself: the next one left
        assert_eq!(at(3, "d"), (2, false)); // it was the last one
        assert_eq!(at(9, ""), (3, false));
        assert_eq!(at(1, "abcd"), (0, false));
    }

    #[test]
    fn group_progress_counts_earlier_songs() {
        let l = [60_000, 120_000, 60_000];
        assert_eq!(group_fraction(&l, 0, 0), 0.0);
        assert_eq!(group_fraction(&l, 1, 0), 0.25);
        assert_eq!(group_fraction(&l, 1, 60_000), 0.5);
        assert_eq!(group_fraction(&l, 2, 60_000), 1.0);
        assert_eq!(group_fraction(&l, 0, 500_000), 0.25);
        assert_eq!(group_spot(&l, 0.0), (0, 0));
        assert_eq!(group_spot(&l, 0.25), (1, 0));
        assert_eq!(group_spot(&l, 0.5), (1, 60_000));
        assert_eq!(group_spot(&l, 1.0), (2, 59_000));
        let g = ["a1", "a2", "a3"];
        assert_eq!(queue_run(&["x", "a1", "a2", "a3", "y"], 3, &g), Some((1, 3)));
        assert_eq!(queue_run(&["a2", "a3", "y"], 1, &g), Some((0, 1)));
        assert_eq!(queue_run(&["a1", "a3"], 0, &g), Some((0, 1)));
        assert_eq!(queue_run(&["a2", "a1"], 0, &g), None);
        assert_eq!(queue_run(&["a1", "x", "a2"], 0, &g), None);
        assert_eq!(queue_run(&["a1", "a1", "a2", "a3"], 2, &g), Some((1, 3)));
        assert_eq!(queue_run(&["a1", "a2", "a3", "a1", "a2", "a3"], 4, &g), Some((3, 5)));
        assert_eq!(queue_run(&["a1"], 5, &g), None);
        let gaps = [60_000, 0, 60_000];
        assert_eq!(group_fraction(&gaps, 2, 0), 0.5);
        assert_eq!(group_spot(&gaps, 0.5), (2, 0));
        assert_eq!(group_spot(&[], 0.7), (0, 0));
    }

    #[test]
    fn sleep_timer_stops_at_the_groups_end() {
        let g = ["a1", "a2", "a3"];
        assert!(!stops_after(&"a1", Some(&"a2"), &g));
        assert!(stops_after(&"a3", Some(&"x"), &g));
        assert!(stops_after(&"a2", Some(&"x"), &g));
        assert!(stops_after(&"a3", None, &g));
        assert!(stops_after(&"x", Some(&"a1"), &g));
    }

    #[test]
    fn queuing_brings_whole_groups() {
        let groups = [vec!["a1", "a2", "a3"], vec!["b1", "b2"]];
        let g = |x: &&str| groups.iter().find(|g| g.contains(x)).cloned();
        assert_eq!(with_groups(&["a2"], g), vec!["a1", "a2", "a3"]);
        assert_eq!(with_groups(&["x", "b2", "a3", "a1", "y"], g), vec!["x", "b1", "b2", "a1", "a2", "a3", "y"]);
        assert_eq!(with_groups(&["x"], g), vec!["x"]);
    }

    use super::*;
    fn s(v: &[&str]) -> Vec<String> {
        v.iter().map(|x| x.to_string()).collect()
    }
    #[test]
    fn drag_jumps_whole_blocks() {
        // Below: a song, then a group of three, then a song.
        let after = [1, 3, 1];
        assert_eq!(drag_rows(&after, &[], 0.0), 0);
        assert_eq!(drag_rows(&after, &[], 0.4), 0);
        assert_eq!(drag_rows(&after, &[], 0.5), 1);
        assert_eq!(drag_rows(&after, &[], 2.4), 1);
        assert_eq!(drag_rows(&after, &[], 2.5), 4);
        assert_eq!(drag_rows(&after, &[], 9.0), 5);
        // Above: a group of two nearest.
        let before = [2, 1];
        assert_eq!(drag_rows(&[], &before, -0.9), 0);
        assert_eq!(drag_rows(&[], &before, -1.0), -2);
        assert_eq!(drag_rows(&[], &before, -3.0), -3);
    }
    #[test]
    fn linked_groups_start_from_the_top() {
        let g = |x: &i64| if [2, 3, 4].contains(x) { Some(vec![2, 3, 4]) } else { None };
        assert_eq!(arrange(&[1, 2, 3, 4, 5], 3, g), (vec![1, 2, 3, 4, 5], 1));
        assert_eq!(arrange(&[3, 1, 4, 5, 2], 2, g), (vec![1, 2, 3, 4, 5], 1));
        assert_eq!(arrange(&[3, 5, 1, 2], 0, g), (vec![2, 3, 5, 1], 0));
        assert_eq!(arrange(&[1, 2, 3], 1, g), (vec![1, 2, 3], 1));
        assert_eq!(arrange(&[1, 5], 1, g), (vec![1, 5], 1));
        assert_eq!(arrange(&[4, 9], 0, g), (vec![4, 9], 0));
    }
    #[test]
    fn queue_link() {
        assert_eq!(queue_gather_items(&s(&["a", "b", "c", "d", "e"]), &[1, 4, 3]), s(&["a", "b", "e", "d", "c"]));
        assert_eq!(queue_gather_items(&s(&["a", "b", "c", "d", "e"]), &[3, 0]), s(&["b", "c", "d", "a", "e"]));
        assert_eq!(queue_gather(3, &[0, 2, 2, 9]), vec![0, 2, 1]);
        assert_eq!(queue_gather(3, &[1]), vec![0, 1, 2]);
    }
    #[test]
    fn dragged_song_brings_its_linked_songs() {
        assert_eq!(gather_group(&s(&["c", "a", "b", "d"]), "c", &s(&["b", "c"])), s(&["b", "c", "a", "d"]));
        assert_eq!(gather_group(&s(&["a", "c", "d", "b"]), "b", &s(&["b", "c"])), s(&["a", "d", "b", "c"]));
        let order = s(&["a", "b", "c"]);
        assert_eq!(gather_group(&order, "a", &s(&["x", "y"])), order);
        assert_eq!(gather_group(&order, "b", &s(&["b", "z"])), order);
    }
    #[test]
    fn linked_blocks_move_whole() {
        let f = |id: &str| match id {
            "2" | "3" | "4" => Some("a".to_string()),
            "6" | "7" => Some("b".to_string()),
            _ => None,
        };
        let ids = s(&["1", "2", "3", "4", "5", "6", "7", "8"]);
        assert_eq!(blocks(&ids, &f), vec![0..=0, 1..=3, 4..=4, 5..=6, 7..=7]);
        assert_eq!(move_block(&ids, "2", "5", &f), s(&["1", "5", "2", "3", "4", "6", "7", "8"]));
        assert_eq!(move_block(&ids, "6", "2", &f), s(&["1", "6", "7", "2", "3", "4", "5", "8"]));
        assert_eq!(hex_parse("#ff9500"), Some(0xFFFF9500u32 as i32));
        assert_eq!(hex_parse("nope"), None);
        assert_eq!(hex_format(0xFFFF9500u32 as i32), "#FF9500");
    }

    #[test]
    fn group_names_and_search() {
        assert_eq!(auto_name(&["Intro", "Song"]), "Intro → Song");
        assert_eq!(auto_name(&["One", "Two", "Three"]), "One → … → Three");
        assert_eq!(auto_name(&[]), "Linked songs");
        assert_eq!(shown_name(Some(" Mine "), &["A", "B"]), "Mine");
        assert_eq!(shown_name(Some(" "), &["A", "B"]), "A → B");
        let titles = ["Shovel", "None Shall Pass"];
        let artists = ["Aesop Rock", "Aesop Rock"];
        assert!(group_matches("none shall", None, &titles, &artists));
        assert!(group_matches("aesop shovel", None, &titles, &artists));
        assert!(group_matches("opener", Some("The Opener"), &titles, &artists));
        assert!(!group_matches("opener", None, &titles, &artists));
    }
}
