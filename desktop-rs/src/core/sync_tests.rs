//! The Kotlin LibrarySyncTest cases, ported: the merge must behave exactly as on the phones.
use super::sync::*;
use std::collections::{BTreeMap, HashMap};

fn s(v: &[&str]) -> Vec<String> {
    v.iter().map(|x| x.to_string()).collect()
}
fn pl(id: &str, name: &str, songs: &[&str]) -> SyncPlaylist {
    SyncPlaylist { id: id.into(), name: name.into(), songs: s(songs), ..Default::default() }
}
fn d() -> SyncData {
    SyncData::default()
}

#[test]
fn first_sync_combines_both_sides() {
    let local = SyncData { favorites: s(&["a", "b"]), favorite_artists: s(&["x"]), ..d() };
    let remote = SyncData { favorites: s(&["c", "a"]), favorite_artists: s(&["y"]), ..d() };
    let out = merge(&d(), &local, &remote);
    assert_eq!(out.favorites, s(&["c", "a", "b"]));
    assert_eq!(out.favorite_artists, s(&["x", "y"]));
}

#[test]
fn removals_win_on_either_side() {
    let base = SyncData { favorites: s(&["a", "b"]), ..d() };
    assert_eq!(merge(&base, &SyncData { favorites: s(&["b"]), ..d() }, &base).favorites, s(&["b"]));
    let base = SyncData { favorites: s(&["a", "b"]), favorite_albums: s(&["al"]), ..d() };
    let out = merge(&base, &base, &SyncData { favorites: s(&["a"]), ..d() });
    assert_eq!(out.favorites, s(&["a"]));
    assert!(out.favorite_albums.is_empty());
}

#[test]
fn nothing_changed_stays_the_same() {
    let data = SyncData {
        favorites: s(&["a"]),
        favorite_albums: s(&["al"]),
        groups: vec![SyncGroup { id: "g".into(), songs: s(&["a", "b"]), color: None, name: None }],
        playlists: vec![pl("p", "Mix", &["a", "b"])],
        plays: vec![SyncPlay { song: "a".into(), start: 10, length: 0 }],
        history: vec![SyncHistoryEntry { song: "a".into(), at: 1000 }],
        ..d()
    };
    assert_eq!(merge(&data, &data, &data), data);
}

#[test]
fn playlist_deletes_and_edits() {
    let p = pl("p", "Mix", &["a"]);
    let base = SyncData { playlists: vec![p.clone()], ..d() };
    assert!(merge(&base, &d(), &base).playlists.is_empty());
    let edited = SyncPlaylist { songs: s(&["a", "b"]), ..p.clone() };
    assert_eq!(merge(&base, &d(), &SyncData { playlists: vec![edited.clone()], ..d() }).playlists, vec![edited]);
}

#[test]
fn playlist_edited_on_both_sides_combines_changes() {
    let base = pl("p", "Mix", &["a", "b", "c"]);
    let local = SyncPlaylist { name: "Road trip".into(), songs: s(&["c", "a", "b"]), ..base.clone() };
    let remote = SyncPlaylist { favorite: true, songs: s(&["a", "b", "c", "d"]), ..base.clone() };
    let out = merge(&SyncData { playlists: vec![base], ..d() }, &SyncData { playlists: vec![local], ..d() }, &SyncData { playlists: vec![remote], ..d() });
    let o = &out.playlists[0];
    assert_eq!(o.name, "Road trip");
    assert!(o.favorite);
    assert_eq!(o.songs, s(&["c", "a", "b", "d"]));
}

#[test]
fn song_removed_from_playlist_elsewhere_goes() {
    let base = pl("p", "Mix", &["a", "b", "c"]);
    let local = SyncPlaylist { name: "New name".into(), ..base.clone() };
    let remote = SyncPlaylist { songs: s(&["a", "c"]), ..base.clone() };
    let out = merge(&SyncData { playlists: vec![base], ..d() }, &SyncData { playlists: vec![local], ..d() }, &SyncData { playlists: vec![remote], ..d() });
    assert_eq!(out.playlists[0].songs, s(&["a", "c"]));
    assert_eq!(out.playlists[0].name, "New name");
}

#[test]
fn a_song_stays_in_one_group() {
    let local = SyncData { groups: vec![SyncGroup { id: "g1".into(), songs: s(&["a", "b"]), color: None, name: None }], ..d() };
    let remote = SyncData { groups: vec![SyncGroup { id: "g2".into(), songs: s(&["b", "c"]), color: None, name: None }], ..d() };
    assert_eq!(merge(&d(), &local, &remote).groups, local.groups);
}

#[test]
fn group_name_and_songs_changed_on_different_devices_both_stay() {
    let g = |songs: &[&str], name: Option<&str>| SyncGroup { id: "g".into(), songs: s(songs), color: None, name: name.map(str::to_string) };
    let base = SyncData { groups: vec![g(&["a", "b"], None)], ..d() };
    let local = SyncData { groups: vec![g(&["a", "b", "c"], None)], ..d() };
    let remote = SyncData { groups: vec![g(&["a", "b"], Some("Suite"))], ..d() };
    assert_eq!(merge(&base, &local, &remote).groups, vec![g(&["a", "b", "c"], Some("Suite"))]);
    // The same JSON as the phones: no name written for an unnamed group.
    assert!(!serde_json::to_string(&base).unwrap().contains("name"));
    let back: SyncData = serde_json::from_str(&serde_json::to_string(&remote).unwrap()).unwrap();
    assert_eq!(back.groups[0].name.as_deref(), Some("Suite"));
}

#[test]
fn plays_and_history() {
    let p = |song: &str, start: i64| SyncPlay { song: song.into(), start, length: 0 };
    let local = SyncData { plays: vec![p("a", 100), p("b", 300)], ..d() };
    let remote = SyncData { plays: vec![p("a", 100), p("c", 200)], ..d() };
    assert_eq!(merge(&d(), &local, &remote).plays.iter().map(|x| x.start).collect::<Vec<_>>(), vec![100, 200, 300]);
    let h = |song: &str, at: i64| SyncHistoryEntry { song: song.into(), at };
    let out = merge(&SyncData { history: vec![h("a", 1000)], ..d() }, &SyncData { history_cleared_at: 2000, ..d() }, &SyncData { history: vec![h("a", 1000), h("b", 5000)], ..d() });
    assert_eq!(out.history, vec![h("b", 5000)]);
    assert_eq!(out.history_cleared_at, 2000);
    let many: Vec<SyncHistoryEntry> = (1..=600).map(|i| h(&format!("s{i}"), i)).collect();
    let out = merge(&d(), &SyncData { history: many, ..d() }, &d());
    assert_eq!(out.history.len(), 500);
    assert_eq!(out.history[0].at, 101);
}

#[test]
fn a_playlist_is_never_mostly_wiped_out() {
    let all: Vec<String> = (1..=400).map(|i| format!("s{i}")).collect();
    let base = SyncPlaylist { id: "p".into(), name: "Big".into(), songs: all.clone(), ..Default::default() };
    let remote = SyncPlaylist { songs: all[..83].to_vec(), ..base.clone() };
    let b = SyncData { playlists: vec![base.clone()], ..d() };
    let r = SyncData { playlists: vec![remote], ..d() };
    assert_eq!(merge(&b, &b, &r).playlists[0].songs.len(), 400);
    assert_eq!(merge(&b, &r, &b).playlists[0].songs.len(), 400);
    let few = SyncData { playlists: vec![SyncPlaylist { songs: all[10..].to_vec(), ..base }], ..d() };
    assert_eq!(merge(&b, &b, &few).playlists[0].songs.len(), 390);
}

#[test]
fn json_matches_kotlin() {
    let env = SyncEnvelope {
        format: 1,
        rev: 3,
        writer: "w".into(),
        data: SyncData {
            favorites: s(&["a"]),
            groups: vec![SyncGroup { id: "g".into(), songs: s(&["a", "b"]), color: Some(-65536), name: None }],
            playlists: vec![SyncPlaylist { id: "p".into(), name: "Mix".into(), summary: "desc".into(), favorite: true, songs: s(&["a"]), groups: vec![], art: Some("AAAA".into()) }],
            plays: vec![SyncPlay { song: "a".into(), start: 5, length: 200 }],
            history: vec![SyncHistoryEntry { song: "a".into(), at: 9 }],
            history_cleared_at: 1,
            ..d()
        },
    };
    let text = sync_json::encode(&env);
    assert_eq!(sync_json::decode(&text).unwrap(), env);
    // What kotlinx writes (defaults and nulls left out), field for field.
    assert_eq!(
        text,
        r#"{"rev":3,"writer":"w","data":{"favorites":["a"],"groups":[{"id":"g","songs":["a","b"],"color":-65536}],"playlists":[{"id":"p","name":"Mix","description":"desc","favorite":true,"songs":["a"],"art":"AAAA"}],"plays":[{"song":"a","start":5,"length":200}],"history":[{"song":"a","at":9}],"historyClearedAt":1}}"#
    );
    assert_eq!(sync_json::decode_data(r#"{"favorites":["a"],"somethingNew":1}"#).unwrap(), SyncData { favorites: s(&["a"]), ..d() });
    assert_eq!(sync_json::encode(&SyncEnvelope::default()), "{}");
}

#[test]
fn songs_with_new_server_ids_are_found_by_path() {
    let paths: HashMap<String, String> = [("1", "Lossless/A/2001 - X/01 - One.flac"), ("2", "Lossless/A/2001 - X/02 - Two.flac"), ("3", "Lossless/B/1999 - Y/01 - Three.flac")].iter().map(|(a, b)| (a.to_string(), b.to_string())).collect();
    let current: HashMap<String, String> = [("9".to_string(), "lossless\\A\\2001 - X\\01 - One.flac".to_string()), ("3".to_string(), paths["3"].clone())].into();
    assert_eq!(path_match::renames(&paths, &current), [("1".to_string(), "9".to_string())].into());
    let mut playlist = pl("p", "Mix", &["1", "2", "3"]);
    playlist.groups = vec![SyncGroup { id: "g".into(), songs: s(&["1", "3"]), color: None, name: None }];
    let base = SyncData { favorites: s(&["1"]), playlists: vec![playlist], paths: paths.clone().into_iter().collect(), ..d() };
    let local = SyncData { paths: BTreeMap::new(), ..base.clone() };
    let merged = merge_keeping_paths(&base, &local, &base, &current);
    assert_eq!(merged.favorites, s(&["9"]));
    assert_eq!(merged.playlists[0].songs, s(&["9", "2", "3"]));
    assert_eq!(merged.playlists[0].groups[0].songs, s(&["9", "3"]));
    assert_eq!(merged.paths["9"], current["9"]);
    assert_eq!(merged.paths["2"], paths["2"]);
    let none = path_match::renames(&[("1".to_string(), "a/b.flac".to_string())].into(), &[("8".to_string(), "a/b.flac".to_string()), ("9".to_string(), "A/B.flac".to_string())].into());
    assert!(none.is_empty());
}

fn rm(list: &str, song: &str, at: i64) -> SyncRemoval {
    SyncRemoval { list: list.into(), song: song.into(), at }
}

#[test]
fn many_songs_removed_by_hand_stay_removed() {
    let all: Vec<String> = (1..=80).map(|i| format!("s{i}")).collect();
    let base = SyncPlaylist { id: "p".into(), name: "Road".into(), songs: all.clone(), ..Default::default() };
    let removals: Vec<SyncRemoval> = all[..30].iter().map(|x| rm("p", x, 1000)).collect();
    let mine = SyncData { playlists: vec![SyncPlaylist { songs: all[30..].to_vec(), ..base.clone() }], removed: removals, ..d() };
    let server = SyncData { playlists: vec![base.clone()], ..d() };
    let b = SyncData { playlists: vec![base.clone()], ..d() };
    let out = merge(&b, &mine, &server);
    assert_eq!(out.playlists[0].songs.len(), 50);
    assert_eq!(out.removed.len(), 30);
    let there = merge(&b, &server, &out);
    assert_eq!(there.playlists[0].songs.len(), 50);
}

#[test]
fn removals_by_hand_only_explain_their_own_songs() {
    let all: Vec<String> = (1..=80).map(|i| format!("s{i}")).collect();
    let base = SyncPlaylist { id: "p".into(), name: "Road".into(), songs: all.clone(), ..Default::default() };
    let local = SyncPlaylist { songs: all[40..].to_vec(), ..base.clone() };
    let removals: Vec<SyncRemoval> = all[..10].iter().map(|x| rm("p", x, 5)).collect();
    let b = SyncData { playlists: vec![base.clone()], ..d() };
    let out = merge(&b, &SyncData { playlists: vec![local], removed: removals, ..d() }, &b);
    assert_eq!(out.playlists[0].songs.len(), 70);
    assert!(out.playlists[0].songs.iter().all(|x| !all[..10].contains(x)));
}

#[test]
fn favorites_removed_by_hand_stay_removed() {
    let all: Vec<String> = (1..=40).map(|i| format!("f{i}")).collect();
    let local = SyncData { favorites: all[25..].to_vec(), removed: all[..25].iter().map(|x| rm(FAVORITES_LIST, x, 9)).collect(), ..d() };
    let both = SyncData { favorites: all.clone(), ..d() };
    assert_eq!(merge(&both, &local, &both).favorites.len(), 15);
}

#[test]
fn old_or_undone_removals_are_dropped() {
    let day = 24 * 3600 * 1000i64;
    let removals = vec![rm("p", "a", 0), rm("p", "b", 40 * day), rm("p", "c", 40 * day), rm("gone", "d", 40 * day)];
    let p = pl("p", "Mix", &["c", "x"]);
    let out = merge(&d(), &SyncData { playlists: vec![p.clone()], removed: removals, ..d() }, &d());
    assert_eq!(out.removed, vec![rm("p", "b", 40 * day)]);
    let again = merge(&d(), &SyncData { playlists: vec![p], removed: vec![rm("p", "b", 41 * day)], ..d() }, &out);
    assert_eq!(again.removed, vec![rm("p", "b", 41 * day)]);
    let map: HashMap<String, String> = [("b".to_string(), "B".to_string())].into();
    assert_eq!(out.renamed_songs(&map).removed[0].song, "B");
}

#[test]
fn removals_json_matches_kotlin() {
    let data = SyncData { removed: vec![rm("favorites", "a", 7)], ..d() };
    assert_eq!(sync_json::encode_data(&data), r#"{"removed":[{"list":"favorites","song":"a","at":7}]}"#);
}

/// The library was changed during a sync, so its result couldn't be put in.
#[test]
fn changes_made_during_a_sync_lose_nothing() {
    let base = SyncData { favorites: s(&["a"]), playlists: vec![pl("p", "Mix", &["a", "b"])], ..d() };
    let before = SyncData { favorites: s(&["mine", "a"]), playlists: vec![pl("p", "Mix", &["a", "b"])], ..d() };
    let server = SyncData { favorites: s(&["theirs", "a"]), playlists: vec![pl("p", "Mix", &["a", "b", "new"]), pl("q", "Theirs", &["x", "y"])], ..d() };
    let result = merge(&base, &before, &server);
    let now = SyncData { favorites: s(&["a"]), playlists: vec![pl("p", "Mix", &["a", "b", "c"])], ..d() };
    let next = merge(&base_until_applied(&base, &before, &result), &now, &result);
    assert_eq!(next.favorites, s(&["theirs", "a"]));
    assert_eq!(next.playlists[0].songs, s(&["a", "b", "c", "new"]));
    assert_eq!(next.playlists[1], pl("q", "Theirs", &["x", "y"]));
    // What went wrong before: with the result as "last synced", their songs look removed here.
    assert_eq!(merge(&result, &now, &result).favorites, s(&["a"]));
}

#[test]
fn songs_keep_their_own_copy_while_its_server_copy_isnt_matched() {
    // "P" is this PC's copy of the server's "k"; "Q" is its copy of "q".
    let name = |id: &str| match id {
        "P" => Some("k".to_string()),
        "Q" => Some("q".to_string()),
        "only here" => None,
        _ => Some(id.to_string()),
    };
    let copy = |k: &str| (k == "q").then(|| "Q".to_string());
    // The copy that's known wins; one that isn't matched right now stays as it was here.
    assert_eq!(songs_here(&s(&["a", "k", "q"]), &s(&["P", "only here"]), name, copy), s(&["a", "P", "Q"]));
    // Both versions in the list: both stay.
    assert_eq!(songs_here(&s(&["k"]), &s(&["P", "k"]), name, copy), s(&["P", "k"]));
    // Not in the list here: the server's song.
    assert_eq!(songs_here(&s(&["k"]), &[], name, copy), s(&["k"]));
}

#[test]
fn a_second_group_of_the_same_songs_other_copies_stays_on_this_device() {
    let only_here = |groups: &[&[&str]]| {
        let groups: Vec<Vec<String>> = groups.iter().map(|g| s(g)).collect();
        let groups: Vec<&[String]> = groups.iter().map(|g| g.as_slice()).collect();
        let mut here: Vec<usize> = groups_only_here(&groups, |id| match id {
            "P" => Some("k".into()),
            "Q" => Some("q".into()),
            "only here" => None,
            _ => Some(id.into()),
        })
        .into_iter()
        .collect();
        here.sort_unstable();
        here
    };
    assert_eq!(only_here(&[&["P", "Q"], &["k", "q"], &["a", "b"]]), [1]);
    assert_eq!(only_here(&[&["only here", "P"], &["k", "q"]]), [0]);
    assert!(only_here(&[&["P", "Q"], &["a", "b"]]).is_empty());
}
