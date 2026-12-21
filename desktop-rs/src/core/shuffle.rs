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

/// Smart Shuffle's lean towards what you haven't heard in a while (`ShuffleFreshness` in :core): one
/// more for every month since the song last played: 1 today, 2 a month ago, about 13 a year ago or never.
pub fn freshness_weight(last_played_s: i64, now_s: i64) -> f64 {
    const MAX_DAYS: f64 = 365.0;
    let days = if last_played_s <= 0 { MAX_DAYS } else { ((now_s - last_played_s) as f64 / 86_400.0).clamp(0.0, MAX_DAYS) };
    1.0 + days / 30.0
}

/// Shuffles [ids] (with [artists] alongside) keeping [groups] together and in order; earlier groups
/// win. [last_played] (epoch seconds, 0 = never; empty = not known) runs alongside [ids]: Smart
/// Shuffle then leans towards songs and artists not heard in a while (see `linkedShuffle` in :core).
pub fn linked_shuffle_ids(ids: &[String], artists: &[String], groups: &[Vec<String>], smart: bool, last_played: &[i64], now_s: i64) -> Vec<String> {
    linked_shuffle_with(ids, artists, groups, smart, last_played, now_s, &mut rand::rng())
}

pub fn linked_shuffle_with<R: Rng>(
    ids: &[String],
    artists: &[String],
    groups: &[Vec<String>],
    smart: bool,
    last_played: &[i64],
    now_s: i64,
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
    let order: Vec<usize> = if !smart {
        blocks.shuffle(rng);
        blocks.into_iter().flatten().collect()
    } else {
        let mut by_artist: Vec<(String, Vec<Vec<usize>>)> = Vec::new();
        let mut at: HashMap<String, usize> = HashMap::new();
        for b in blocks {
            let key = name_key(artists.get(b[0]).map(|s| s.as_str()).unwrap_or(""));
            let i = *at.entry(key.clone()).or_insert_with(|| {
                by_artist.push((key, Vec::new()));
                by_artist.len() - 1
            });
            by_artist[i].1.push(b);
        }
        let fresh = !last_played.is_empty();
        // A block was last heard when its most recent song played; an artist, likewise.
        let block_last = |b: &Vec<usize>| b.iter().map(|&i| last_played.get(i).copied().unwrap_or(0)).max().unwrap_or(0);
        let artist_weight: Vec<f64> = by_artist
            .iter()
            .map(|(_, bs)| freshness_weight(bs.iter().map(&block_last).max().unwrap_or(0), now_s))
            .collect();
        let mean = if artist_weight.is_empty() { 1.0 } else { artist_weight.iter().sum::<f64>() / artist_weight.len() as f64 };
        let mut placed: Vec<(f64, Vec<usize>)> = Vec::new();
        for (a, (_, mut list)) in by_artist.into_iter().enumerate() {
            if fresh {
                // Heavier blocks tend to come first: each draws u^(1/weight), highest first.
                let mut keyed: Vec<(f64, Vec<usize>)> = list
                    .into_iter()
                    .map(|b| (rng.random::<f64>().powf(1.0 / freshness_weight(block_last(&b), now_s).max(1e-9)), b))
                    .collect();
                keyed.sort_by(|x, y| y.0.partial_cmp(&x.0).unwrap_or(std::cmp::Ordering::Equal));
                list = keyed.into_iter().map(|(_, b)| b).collect();
            } else {
                list.shuffle(rng);
            }
            let k = list.len() as f64;
            // Artists heard less recently than the others lean towards the start of their slot.
            let draw = rng.random::<f64>();
            let offset = (if fresh { draw.powf(artist_weight[a] / mean) } else { draw }) / k;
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
            let out = linked_shuffle_ids(&ids, &artists, &[vec!["s3".into(), "s1".into(), "s2".into()]], smart, &[], 0);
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
    fn smart_leans_towards_songs_not_heard_in_a_while() {
        use rand::SeedableRng;
        let now = 1_800_000_000i64;
        let day = 86_400i64;
        assert_eq!(freshness_weight(now, now), 1.0);
        assert_eq!(freshness_weight(now - 30 * day, now), 2.0);
        assert_eq!(freshness_weight(0, now), freshness_weight(now - 900 * day, now));
        let ids: Vec<String> = (1..=20).map(|i| format!("s{i}")).collect();
        // Songs 11-20 last played over a year ago, 1-10 yesterday.
        let last: Vec<i64> = (1..=20).map(|i| if i > 10 { now - 400 * day } else { now - day }).collect();
        for one_artist in [true, false] {
            let artists: Vec<String> = (1..=20).map(|i| if one_artist { "Same".into() } else { format!("A{i}") }).collect();
            let mut rng = rand::rngs::StdRng::seed_from_u64(3);
            let mut early = 0;
            for _ in 0..400 {
                let out = linked_shuffle_with(&ids, &artists, &[vec!["s12".into(), "s2".into()]], true, &last, now, &mut rng);
                assert_eq!(out.len(), 20);
                let at = out.iter().position(|x| x == "s12").unwrap();
                assert_eq!(out[at + 1], "s2");
                early += out[..10].iter().filter(|x| x[1..].parse::<i32>().unwrap() > 10).count();
            }
            let share = early as f64 / 4000.0;
            eprintln!("old songs in the first half ({}): {share:.2}", if one_artist { "one artist" } else { "an artist each" });
            assert!(share > 0.65 && share < 0.99, "{share}");
        }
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

