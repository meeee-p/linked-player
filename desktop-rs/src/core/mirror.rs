//! "Copy to Navidrome": favorites as stars, playlists as ordinary server playlists (port of NavidromeMirror.kt).
use super::sync::SyncData;
use std::collections::{HashMap, HashSet};

pub const MARK: &str = "Linked Player playlist ";

#[derive(Clone, Debug, PartialEq)]
pub struct ServerPlaylist {
    pub id: String,
    pub name: String,
    pub comment: String,
    pub song_count: usize,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Write {
    pub server_id: Option<String>,
    pub app_id: String,
    pub name: String,
    pub songs: Vec<String>,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Plan {
    pub star: Vec<String>,
    pub unstar: Vec<String>,
    pub star_albums: Vec<String>,
    pub unstar_albums: Vec<String>,
    pub writes: Vec<Write>,
    pub renames: Vec<(String, String)>,
    pub deletes: Vec<String>,
}

impl Plan {
    pub fn is_empty(&self) -> bool {
        self.star.is_empty() && self.unstar.is_empty() && self.star_albums.is_empty() && self.unstar_albums.is_empty() && self.writes.is_empty() && self.renames.is_empty() && self.deletes.is_empty()
    }
}

/// FNV-1a over UTF-16 code units (as Kotlin's Char.code), the same text as the Android app.
pub fn songs_hash(songs: &[String]) -> String {
    let mut h: i32 = 0x811c9dc5u32 as i32;
    for s in songs {
        for ch in s.encode_utf16() {
            h = (h ^ ch as i32).wrapping_mul(0x01000193);
        }
        h = (h ^ 0x2c).wrapping_mul(0x01000193);
    }
    format!("{}:{:x}", songs.len(), h as u32)
}

pub fn data_hash(data: &SyncData) -> String {
    let mut all: Vec<String> = data.favorites.clone();
    all.push("|".into());
    all.extend(data.favorite_albums.iter().cloned());
    all.push("|".into());
    for p in &data.playlists {
        all.push(p.id.clone());
        all.push(p.name.clone());
        all.extend(p.songs.iter().cloned());
        all.push("|".into());
    }
    songs_hash(&all)
}

pub fn app_id_of(comment: &str) -> Option<String> {
    let rest = comment.strip_prefix(MARK)?.trim();
    (!rest.is_empty()).then(|| rest.to_string())
}

pub fn plan(
    data: &SyncData,
    starred: &HashSet<String>,
    starred_albums: &HashSet<String>,
    last_songs: &HashSet<String>,
    last_albums: &HashSet<String>,
    server: &[ServerPlaylist],
    written: &HashMap<String, String>,
) -> Plan {
    let favs: HashSet<&String> = data.favorites.iter().collect();
    let albums: HashSet<&String> = data.favorite_albums.iter().collect();
    let mut by_app: Vec<(String, Vec<&ServerPlaylist>)> = Vec::new();
    for p in server {
        if let Some(a) = app_id_of(&p.comment) {
            match by_app.iter_mut().find(|(k, _)| *k == a) {
                Some((_, v)) => v.push(p),
                None => by_app.push((a, vec![p])),
            }
        }
    }
    let app_ids: HashSet<&String> = data.playlists.iter().map(|p| &p.id).collect();
    let mut out = Plan::default();
    for p in &data.playlists {
        let mine: Vec<&ServerPlaylist> = by_app.iter().find(|(k, _)| *k == p.id).map(|(_, v)| v.clone()).unwrap_or_default();
        for extra in mine.iter().skip(1) {
            out.deletes.push(extra.id.clone());
        }
        let Some(copy) = mine.first() else {
            out.writes.push(Write { server_id: None, app_id: p.id.clone(), name: p.name.clone(), songs: p.songs.clone() });
            continue;
        };
        if copy.name != p.name {
            out.renames.push((copy.id.clone(), p.name.clone()));
        }
        if copy.song_count != p.songs.len() || written.get(&p.id) != Some(&songs_hash(&p.songs)) {
            out.writes.push(Write { server_id: Some(copy.id.clone()), app_id: p.id.clone(), name: p.name.clone(), songs: p.songs.clone() });
        }
    }
    for (app_id, list) in &by_app {
        if !app_ids.contains(app_id) {
            out.deletes.extend(list.iter().map(|p| p.id.clone()));
        }
    }
    out.star = data.favorites.iter().filter(|x| !starred.contains(*x)).cloned().collect();
    out.unstar = sorted(last_songs.iter().filter(|x| !favs.contains(x) && starred.contains(*x)).cloned());
    out.star_albums = data.favorite_albums.iter().filter(|x| !starred_albums.contains(*x)).cloned().collect();
    out.unstar_albums = sorted(last_albums.iter().filter(|x| !albums.contains(x) && starred_albums.contains(*x)).cloned());
    out
}

fn sorted(it: impl Iterator<Item = String>) -> Vec<String> {
    let mut v: Vec<String> = it.collect();
    v.sort();
    v
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::core::sync::SyncPlaylist;
    fn s(v: &[&str]) -> Vec<String> {
        v.iter().map(|x| x.to_string()).collect()
    }
    fn set(v: &[&str]) -> HashSet<String> {
        v.iter().map(|x| x.to_string()).collect()
    }
    fn sp(id: &str, name: &str, songs: &[&str]) -> SyncPlaylist {
        SyncPlaylist { id: id.into(), name: name.into(), songs: s(songs), ..Default::default() }
    }
    fn srv(id: &str, name: &str, comment: String, n: usize) -> ServerPlaylist {
        ServerPlaylist { id: id.into(), name: name.into(), comment, song_count: n }
    }
    #[test]
    fn stars_only_what_is_missing() {
        let data = SyncData { favorites: s(&["a", "b"]), favorite_albums: s(&["x"]), ..Default::default() };
        let p = plan(&data, &set(&["a", "c", "d"]), &set(&["y"]), &set(&["a", "c"]), &set(&["y"]), &[], &HashMap::new());
        assert_eq!(p.star, s(&["b"]));
        assert_eq!(p.unstar, s(&["c"]));
        assert_eq!(p.star_albums, s(&["x"]));
        assert_eq!(p.unstar_albums, s(&["y"]));
    }
    #[test]
    fn playlists_made_renamed_rewritten_deleted() {
        let data = SyncData { playlists: vec![sp("p1", "Road", &["a", "b"]), sp("p2", "New", &["c"]), sp("p3", "Same", &["d"])], ..Default::default() };
        let server = vec![
            srv("s1", "Old name", format!("{MARK}p1"), 1),
            srv("s3", "Same", format!("{MARK}p3"), 1),
            srv("s4", "Gone", format!("{MARK}p4"), 3),
            srv("s5", "Someone's own", String::new(), 9),
            srv("s6", "Same", format!("{MARK}p3"), 1),
        ];
        let written: HashMap<String, String> = [("p3".to_string(), songs_hash(&s(&["d"])))].into();
        let p = plan(&data, &set(&[]), &set(&[]), &set(&[]), &set(&[]), &server, &written);
        assert_eq!(p.writes, vec![Write { server_id: Some("s1".into()), app_id: "p1".into(), name: "Road".into(), songs: s(&["a", "b"]) }, Write { server_id: None, app_id: "p2".into(), name: "New".into(), songs: s(&["c"]) }]);
        assert_eq!(p.renames, vec![("s1".to_string(), "Road".to_string())]);
        assert_eq!(p.deletes.iter().cloned().collect::<HashSet<_>>(), set(&["s6", "s4"]));
    }
    #[test]
    fn nothing_to_do_when_all_matches() {
        let data = SyncData { favorites: s(&["a"]), playlists: vec![sp("p1", "A", &["a"])], ..Default::default() };
        let written: HashMap<String, String> = [("p1".to_string(), songs_hash(&s(&["a"])))].into();
        let p = plan(&data, &set(&["a"]), &set(&[]), &set(&["a"]), &set(&[]), &[srv("s1", "A", format!("{MARK}p1"), 1)], &written);
        assert!(p.is_empty());
        assert_ne!(songs_hash(&s(&["ab", "c"])), songs_hash(&s(&["a", "bc"])));
    }
}
