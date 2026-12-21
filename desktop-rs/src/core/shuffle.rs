//! The app's signature shuffle: each linked group plays back to back in its saved order, as one
//! block. Smart: each artist's blocks are spaced evenly through the list. Port of LinkedShuffleCore.kt.

use rand::seq::SliceRandom;
use rand::Rng;
use std::collections::{HashMap, HashSet};

/// Sort key that ignores case and a leading "The ".
pub fn name_key(s: &str) -> String {
    let t = s.trim().to_lowercase();
    if t.starts_with("the ") && t.chars().count() > 4 {
        t[4..].to_string()
    } else {
        t
    }
}

pub fn song_count(n: usize) -> String {
    if n == 1 { "1 song".into() } else { format!("{n} songs") }
}

pub fn play_count(n: usize) -> String {
    if n == 1 { "1 play".into() } else { format!("{n} plays") }
}

/// Longer than 30 seconds, and played for half its length or 4 minutes, whichever comes first.
pub fn counts_as_play(played_ms: i64, length_ms: i64) -> bool {
    length_ms > 30_000 && played_ms >= (length_ms / 2).min(240_000)
}

/// When a song is sent to Last.fm, as set in Settings: longer than [min_length_s] seconds, and
/// played for [percent]% of it or [minutes] minutes (0 = no time limit), whichever comes first.
/// The defaults (50, 4, 30) are [counts_as_play].
pub fn counts_as_scrobble(played_ms: i64, length_ms: i64, percent: i64, minutes: i64, min_length_s: i64) -> bool {
    if length_ms <= min_length_s.max(0) * 1000 || length_ms <= 0 {
        return false;
    }
    let by_share = length_ms * percent.clamp(1, 100) / 100;
    let need = if minutes > 0 { by_share.min(minutes * 60_000) } else { by_share };
    played_ms >= need
}

/// Smart Shuffle with play times (`ShuffleFreshness` in :core, the same rules; read its notes):
/// weight 1 + 1000·r⁶ where r is the share of the list heard more recently (1 = never played or
/// heard longest ago), a weighted draw u^(1/weight) per block, then artists spaced: an artist with
/// k of the n blocks waits n/(2k) places (at least 1) before playing again.
pub const FRESH_STRENGTH: f64 = 1000.0;
pub const FRESH_POWER: i32 = 6;

pub fn freshness_weight(rank: f64) -> f64 {
    1.0 + FRESH_STRENGTH * rank.clamp(0.0, 1.0).powi(FRESH_POWER)
}

/// For each time in [last] (0 = never): the share of the others heard more recently.
pub fn freshness_rank(last: &[i64]) -> Vec<f64> {
    if last.len() < 2 {
        return vec![1.0; last.len()];
    }
    let mut sorted: Vec<i64> = last.iter().map(|t| (*t).max(0)).collect();
    sorted.sort_unstable();
    let n1 = (sorted.len() - 1) as f64;
    last.iter().map(|t| 1.0 - sorted.partition_point(|x| *x < (*t).max(0)) as f64 / n1).collect()
}

/// Blocks [blocks] (with each one's [last] time and artist key) in Smart Shuffle order.
fn fresh_order<R: Rng>(blocks: Vec<Vec<usize>>, last: &[i64], artist: impl Fn(&Vec<usize>) -> String, rng: &mut R) -> Vec<Vec<usize>> {
    use std::cmp::Reverse;
    use std::collections::BinaryHeap;
    let n = blocks.len();
    let weights: Vec<f64> = freshness_rank(last).into_iter().map(freshness_weight).collect();
    // Each artist's blocks, best draw first. Draws are in 0..1, so their bits sort like the numbers.
    let mut at: HashMap<String, usize> = HashMap::new();
    let mut lists: Vec<Vec<(u64, Vec<usize>)>> = Vec::new();
    for (i, b) in blocks.into_iter().enumerate() {
        let key = rng.random::<f64>().powf(1.0 / weights[i]).to_bits();
        let a = *at.entry(artist(&b)).or_insert_with(|| {
            lists.push(Vec::new());
            lists.len() - 1
        });
        lists[a].push((key, b));
    }
    for l in &mut lists {
        l.sort_by(|x, y| y.0.cmp(&x.0));
        l.reverse(); // pop() takes from the end: best last
    }
    let gaps: Vec<usize> = lists.iter().map(|l| (n / (2 * l.len())).max(1)).collect();
    let mut ready: BinaryHeap<(u64, usize)> = lists.iter().enumerate().map(|(a, l)| (l.last().unwrap().0, a)).collect();
    let mut waiting: BinaryHeap<Reverse<(usize, usize)>> = BinaryHeap::new();
    let mut out = Vec::with_capacity(n);
    while out.len() < n {
        while let Some(Reverse((free, a))) = waiting.peek().copied() {
            if free > out.len() {
                break;
            }
            waiting.pop();
            ready.push((lists[a].last().unwrap().0, a));
        }
        // Nothing else to play: the artist that's free soonest plays again early.
        let a = match ready.pop() {
            Some((_, a)) => a,
            None => waiting.pop().unwrap().0 .1,
        };
        out.push(lists[a].pop().unwrap().1);
        if !lists[a].is_empty() {
            waiting.push(Reverse((out.len() + gaps[a], a)));
        }
    }
    out
}

/// Shuffles [ids] (with [artists] alongside) keeping [groups] together and in order; earlier groups
/// win. [last_played] (epoch seconds, 0 = never; empty = not known) runs alongside [ids]: Smart
/// Shuffle then leans towards songs not heard in a while (see `fresh_order`).
pub fn linked_shuffle_ids(ids: &[String], artists: &[String], groups: &[Vec<String>], smart: bool, last_played: &[i64]) -> Vec<String> {
    linked_shuffle_with(ids, artists, groups, smart, last_played, &mut rand::rng())
}

pub fn linked_shuffle_with<R: Rng>(
    ids: &[String],
    artists: &[String],
    groups: &[Vec<String>],
    smart: bool,
    last_played: &[i64],
    rng: &mut R,
) -> Vec<String> {
    let index: HashMap<&str, usize> = ids.iter().enumerate().map(|(i, id)| (id.as_str(), i)).collect();
    let mut used: HashSet<usize> = HashSet::new();
    let mut blocks: Vec<Vec<usize>> = Vec::new();
    for g in groups {
        let members: Vec<usize> = g.iter().filter_map(|id| index.get(id.as_str()).copied()).filter(|i| !used.contains(i)).collect();
        let mut seen = HashSet::new();
        let members: Vec<usize> = members.into_iter().filter(|i| seen.insert(*i)).collect();
        if !members.is_empty() {
            used.extend(members.iter().copied());
            blocks.push(members);
        }
    }
    for i in 0..ids.len() {
        if used.insert(i) {
            blocks.push(vec![i]);
        }
    }
    let artist_key = |b: &Vec<usize>| name_key(artists.get(b[0]).map(|s| s.as_str()).unwrap_or(""));
    let order: Vec<usize> = if !smart {
        blocks.shuffle(rng);
        blocks.into_iter().flatten().collect()
    } else if !last_played.is_empty() {
        // A block was last heard when its most recently played song was.
        let last: Vec<i64> = blocks.iter().map(|b| b.iter().map(|&i| last_played.get(i).copied().unwrap_or(0)).max().unwrap_or(0)).collect();
        fresh_order(blocks, &last, artist_key, rng).into_iter().flatten().collect()
    } else {
        let mut by_artist: Vec<(String, Vec<Vec<usize>>)> = Vec::new();
        let mut at: HashMap<String, usize> = HashMap::new();
        for b in blocks {
            let key = artist_key(&b);
            let i = *at.entry(key.clone()).or_insert_with(|| {
                by_artist.push((key, Vec::new()));
                by_artist.len() - 1
            });
            by_artist[i].1.push(b);
        }
        let mut placed: Vec<(f64, Vec<usize>)> = Vec::new();
        for (_, mut list) in by_artist {
            list.shuffle(rng);
            let k = list.len() as f64;
            let offset = rng.random::<f64>() / k;
            for (i, block) in list.into_iter().enumerate() {
                let jitter = (rng.random::<f64>() - 0.5) * 0.2 / k;
                placed.push((i as f64 / k + offset + jitter, block));
            }
        }
        placed.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap_or(std::cmp::Ordering::Equal));
        placed.into_iter().flat_map(|(_, b)| b).collect()
    };
    order.into_iter().map(|i| ids[i].clone()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn groups_stay_together_in_order() {
        let ids: Vec<String> = (1..=20).map(|i| format!("s{i}")).collect();
        let artists: Vec<String> = ids.iter().map(|_| "Artist".to_string()).collect();
        for smart in [false, true] {
            let out = linked_shuffle_ids(&ids, &artists, &[vec!["s3".into(), "s1".into(), "s2".into()]], smart, &[]);
            let mut sorted = out.clone();
            sorted.sort();
            let mut expect = ids.clone();
            expect.sort();
            assert_eq!(sorted, expect);
            let at = out.iter().position(|x| x == "s3").unwrap();
            assert_eq!(&out[at..at + 3], &["s3", "s1", "s2"]);
        }
    }
    #[test]
    fn rank_and_weight() {
        let r = freshness_rank(&[0, 0, 100, 200]);
        assert_eq!(r[0], 1.0);
        assert_eq!(r[1], 1.0);
        assert!((r[2] - 1.0 / 3.0).abs() < 1e-9);
        assert_eq!(r[3], 0.0);
        assert_eq!(freshness_weight(1.0), 1001.0);
        assert_eq!(freshness_weight(0.0), 1.0);
    }
    #[test]
    fn artists_spread_and_big_artists_keep_their_share() {
        use rand::SeedableRng;
        let ids: Vec<String> = (1..=100).map(|i| format!("s{i}")).collect();
        let artists: Vec<String> = (1..=100).map(|i| if i <= 40 { "Big".into() } else { format!("A{i}") }).collect();
        let last = vec![0i64; 100];
        let mut rng = rand::rngs::StdRng::seed_from_u64(4);
        let mut big_early = 0;
        for _ in 0..100 {
            let out = linked_shuffle_with(&ids, &artists, &[], true, &last, &mut rng);
            assert_eq!(out.len(), 100);
            let a = |x: &String| if x[1..].parse::<i32>().unwrap() <= 40 { "Big".to_string() } else { x.clone() };
            for j in 0..59 {
                assert!(a(&out[j]) != a(&out[j + 1]) || out[j..].iter().all(|x| a(x) == "Big"));
            }
            big_early += out[..25].iter().filter(|x| a(x) == "Big").count();
        }
        let share = big_early as f64 / 2500.0;
        assert!((0.25..=0.55).contains(&share), "{share}");
    }
    /// The owner's case: a long playlist, shuffled again after 150 songs each time.
    #[test]
    fn a_long_playlist_comes_round_when_reshuffled_often() {
        use rand::SeedableRng;
        let n = 1000;
        let ids: Vec<String> = (0..n).map(|i| format!("s{i}")).collect();
        let mut artists = Vec::new();
        let mut a = 0;
        while artists.len() < n {
            for _ in 0..((40.0 / ((a + 1) as f64).powf(0.8)) as usize).max(1) {
                if artists.len() < n {
                    artists.push(format!("A{a}"));
                }
            }
            a += 1;
        }
        let mut last = vec![0i64; n];
        let mut rng = rand::rngs::StdRng::seed_from_u64(1);
        let (mut all_heard, mut longest) = (None, 0);
        for round in 1..=40i64 {
            let out = linked_shuffle_with(&ids, &artists, &[vec!["s3".into(), "s900".into()]], true, &last, &mut rng);
            let at = out.iter().position(|x| x == "s3").unwrap();
            assert_eq!(out[at + 1], "s900");
            for id in &out[..150] {
                last[id[1..].parse::<usize>().unwrap()] = round;
            }
            if all_heard.is_none() && last.iter().all(|t| *t > 0) {
                all_heard = Some(round);
            }
            if round > 20 {
                longest = longest.max(last.iter().map(|t| round - t).max().unwrap());
            }
        }
        eprintln!("all heard after {all_heard:?} shuffles, longest wait {longest}");
        assert!(matches!(all_heard, Some(7..=16)), "{all_heard:?}");
        assert!(longest <= 16, "{longest}");
    }
    #[test]
    fn names_and_plays() {
        assert_eq!(name_key("The Beatles"), "beatles");
        assert_eq!(name_key("The"), "the");
        assert!(counts_as_play(120_000, 200_000));
        assert!(!counts_as_play(99_000, 200_000));
        assert!(counts_as_play(240_000, 1_000_000));
        assert!(!counts_as_play(30_000, 30_000));
        assert_eq!(song_count(1), "1 song");
        assert_eq!(play_count(3), "3 plays");
    }

    #[test]
    fn scrobble_rule_follows_the_settings() {
        use super::{counts_as_play, counts_as_scrobble};
        // The defaults are the play rule.
        for (played, len) in [(0, 200_000), (99_999, 200_000), (100_000, 200_000), (239_999, 600_000), (240_000, 600_000), (20_000, 30_000)] {
            assert_eq!(counts_as_scrobble(played, len, 50, 4, 30), counts_as_play(played, len));
        }
        // 90% of a 200 s song, no time limit.
        assert!(!counts_as_scrobble(179_000, 200_000, 90, 0, 30));
        assert!(counts_as_scrobble(180_000, 200_000, 90, 0, 30));
        // 2 minutes is enough on a long song.
        assert!(counts_as_scrobble(120_000, 1_200_000, 50, 2, 30));
        // Short songs are skipped below the minimum length.
        assert!(!counts_as_scrobble(60_000, 60_000, 50, 4, 60));
        assert!(counts_as_scrobble(30_500, 61_000, 50, 4, 60));
    }
}

