//! Songs in the library more than once (port of Duplicates.kt).
use super::shuffle::name_key;
use regex::Regex;
use std::sync::LazyLock;

#[derive(Clone, Debug)]
pub struct Item {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub seconds: i32,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Group {
    pub title: String,
    pub artist: String,
    pub ids: Vec<String>,
    pub same_album: bool,
}

static NOTES: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\s*[(\[][^)\]]*(remaster|deluxe|bonus|expanded|anniversary|mono|stereo)[^)\]]*[)\]]\s*").unwrap());
static DASH_NOTE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\s+-\s+[^-]*(remaster|mono|stereo)[^-]*$").unwrap());
static DIFFERENT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\b(live|remix|mix|demo|edit|acoustic|instrumental|version|karaoke|reprise|session|take)\b").unwrap());
static NON_WORD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[^\p{L}\p{N}]+").unwrap());
static ARTIST_SPLIT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\s+(feat\.?|ft\.?|featuring|with|&|and|x)\s+|,|;|/").unwrap());

pub fn title_key(title: &str) -> String {
    let t = NOTES.replace_all(title, " ");
    let t = DASH_NOTE.replace_all(&t, "");
    NON_WORD.replace_all(&t.to_lowercase(), " ").trim().to_string()
}

pub fn artist_key(artist: &str) -> String {
    let first = ARTIST_SPLIT.split(artist).next().unwrap_or("");
    NON_WORD.replace_all(&name_key(first), " ").trim().to_string()
}

pub fn find(items: &[Item], tolerance: i32) -> Vec<Group> {
    let mut keys: Vec<String> = Vec::new();
    let mut by_key: std::collections::HashMap<String, Vec<&Item>> = std::collections::HashMap::new();
    for it in items.iter().filter(|i| !i.title.trim().is_empty()) {
        let k = format!("{}\u{0}{}", title_key(&it.title), artist_key(&it.artist));
        let e = by_key.entry(k.clone()).or_default();
        if e.is_empty() {
            keys.push(k);
        }
        e.push(it);
    }
    let mut out = Vec::new();
    for k in keys {
        let same = &by_key[&k];
        if same.len() < 2 {
            continue;
        }
        let mut sorted = same.clone();
        sorted.sort_by_key(|i| i.seconds);
        let mut cluster: Vec<&Item> = vec![sorted[0]];
        let flush = |cluster: &Vec<&Item>, out: &mut Vec<Group>| {
            if cluster.len() >= 2 {
                let first = cluster[0];
                let mut albums: Vec<String> = cluster.iter().map(|i| name_key(&i.album)).collect();
                albums.dedup();
                albums.sort();
                albums.dedup();
                out.push(Group { title: first.title.clone(), artist: first.artist.clone(), ids: cluster.iter().map(|i| i.id.clone()).collect(), same_album: albums.len() == 1 });
            }
        };
        for s in sorted.iter().skip(1) {
            let last = cluster.last().unwrap();
            let unknown = s.seconds <= 0 || last.seconds <= 0;
            if unknown || s.seconds - last.seconds <= tolerance {
                cluster.push(s);
            } else {
                flush(&cluster, &mut out);
                cluster = vec![s];
            }
        }
        flush(&cluster, &mut out);
    }
    out.sort_by(|a, b| name_key(&a.title).cmp(&name_key(&b.title)).then(name_key(&a.artist).cmp(&name_key(&b.artist))));
    out
}

pub fn is_variant(title: &str) -> bool {
    DIFFERENT.is_match(title)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn i(id: &str, t: &str, a: &str, al: &str, s: i32) -> Item {
        Item { id: id.into(), title: t.into(), artist: a.into(), album: al.into(), seconds: s }
    }
    #[test]
    fn remasters_are_duplicates_live_is_not() {
        let g = find(&[i("1", "Heroes", "David Bowie", "Heroes", 200), i("2", "Heroes (2017 Remaster)", "David Bowie", "Best Of", 201), i("3", "Heroes - Live", "David Bowie", "Live", 202), i("4", "Heroes", "Someone Else", "X", 200)], 3);
        assert_eq!(g.len(), 1);
        assert_eq!(g[0].ids, vec!["1", "2"]);
        assert!(!g[0].same_album);
    }
    #[test]
    fn lengths_far_apart() {
        let g = find(&[i("1", "Song", "A", "X", 180), i("2", "Song", "A", "X", 182), i("3", "Song", "A", "X", 300), i("4", "Song", "A", "X", 301)], 3);
        assert_eq!(g.iter().map(|x| x.ids.clone()).collect::<Vec<_>>(), vec![vec!["1", "2"], vec!["3", "4"]]);
        assert!(g.iter().all(|x| x.same_album));
    }
    #[test]
    fn featured_and_the() {
        let g = find(&[i("1", "Hello", "The Band feat. Guest", "X", 200), i("2", "hello!", "Band", "X", 200)], 3);
        assert_eq!(g.len(), 1);
        assert_eq!(title_key("Heroes [Remastered]"), "heroes");
        assert!(is_variant("Heroes - Live at Wembley"));
    }
}
