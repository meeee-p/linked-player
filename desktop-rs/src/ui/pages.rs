//! The list pages: what each route shows, as rows, and the lazy model that turns a row into what
//! Slint draws only when it's on screen (covers are asked for then, too).

use super::{accent_color, Route};
use crate::app::{self, AlbumSort, App, SongSort, FAVORITES};
use crate::artwork;
use crate::core::linked;
use crate::downloads;
use crate::model::{format_time, index_letter, length_text, match_key, Album, Artist, SongRef};
use crate::offline;
use crate::player;
use crate::{Item, Tile};
use slint::{Color, Image, Model, ModelNotify, ModelRc, ModelTracker, SharedString, VecModel};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::sync::Arc;

/// Row kinds (the numbers rows.slint switches on).
pub mod kind {
    pub const SONG: i32 = 1;
    pub const TRACK: i32 = 2;
    pub const LETTER: i32 = 3;
    pub const TILES: i32 = 4;
    pub const ARTIST: i32 = 5;
    pub const SECTION: i32 = 6;
    pub const NOTE: i32 = 7;
    pub const FOOTER: i32 = 8;
    pub const HEADING: i32 = 9;
    pub const GROUP_SONG: i32 = 10;
    pub const GROUP_TOP: i32 = 11;
    pub const HEADER: i32 = 12;
    pub const HERO: i32 = 13;
    pub const ARTIST_HERO: i32 = 14;
    pub const ADD_MUSIC: i32 = 15;
    pub const LIST_ROW: i32 = 16;
    pub const SPACER: i32 = 17;
    pub const STAT_ENTRY: i32 = 19;
    pub const PLAY_ROW: i32 = 20;
    pub const COLUMN_HEADS: i32 = 22;
    pub const STATS_HEADER: i32 = 50;
    pub const RECAP: i32 = 51;
    pub const CHART: i32 = 52;
    pub const HEAT: i32 = 53;
    pub const HABITS: i32 = 54;
    pub const LASTFM: i32 = 55;
    pub const SHARE: i32 = 56;
    pub const ENTITY: i32 = 57;
}

/// A cover a row shows.
#[derive(Clone)]
pub enum Cover {
    None,
    Song(SongRef, u32),
    Playlist(String, u32),
}

#[derive(Clone)]
pub struct TileData {
    pub title: String,
    pub subtitle: String,
    pub cover: Cover,
    pub favorite: bool,
    pub open: Route,
    pub songs: Vec<SongRef>,
    pub album_id: Option<String>,
}

/// One row of a page, before it becomes an `Item`.
#[derive(Clone)]
pub enum Row {
    Plain { kind: i32, title: String, subtitle: String, detail: String },
    Song { song: SongRef, pos: usize, track: bool, sub: String, detail: String, handle: bool, spacer: bool },
    Tiles(Vec<TileData>),
    Artist(Arc<Artist>),
    Link { title: String, subtitle: String, cover: Cover, round: bool, open: Route, songs: Vec<SongRef>, favorite: bool },
    Heading { key: String, title: String, count: String, expanded: bool },
    GroupTop { group: String, playlist: Option<String>, title: String, detail: String, color: Color },
    GroupSong { group: String, playlist: Option<String>, i: usize, n: usize, song: SongRef, songs: Vec<SongRef> },
    StatEntry { rank: usize, title: String, subtitle: String, cover: Cover, round: bool, open: String },
    PlayRow { title: String, subtitle: String, cover: Cover, right: String, from_app: bool, song: Option<SongRef> },
    Entity { subtitle: String, button: String, round: bool },
    Stats { kind: i32, title: String, expanded: bool },
}

/// What a page is: its rows, and the songs Play / Shuffle and the selection use.
#[derive(Default)]
pub struct Page {
    pub rows: Vec<Row>,
    pub songs: Vec<SongRef>,
    pub playlist_id: Option<String>,
    /// Rows can be reordered by dragging (playlists, Favorite Songs).
    pub reorder: bool,
    /// Songs can be selected (and linked) on this page.
    pub selectable: bool,
    pub header: Header,
}

/// The page's header: a plain one (title, chips) or a hero (album, playlist, artist).
#[derive(Default, Clone)]
pub struct Header {
    pub title: String,
    pub subtitle: String,
    pub actions: Vec<(String, String, i32, bool, bool, bool)>,
    pub play: bool,
    pub hero_cover: Option<Cover>,
    pub hero_art: i32,
    pub hero_subtitle_link: bool,
    pub hero_detail: String,
    pub hero_description: String,
    pub hero_favorite: Option<bool>,
    /// "3 songs can't be found" under a playlist's details (click for the list).
    pub hero_missing: String,
}

/// Per-page filter state that survives going back to the page.
#[derive(Default)]
pub struct Filters {
    pub songs_favorites: bool,
    pub songs_where: usize,
    pub songs_artist: Option<String>,
    pub albums_favorites: bool,
    pub artists_favorites: bool,
    pub linked_collapsed: HashSet<String>,
    pub duplicates: Option<Vec<Vec<SongRef>>>,
    pub duplicates_rev: u64,
    pub duplicates_busy: bool,
}

pub const WHERE: [&str; 3] = ["Everything", "On This PC", "From the Server"];

fn song_count(n: usize) -> String {
    if n == 1 {
        "1 song".into()
    } else {
        format!("{} songs", group_digits(n))
    }
}

pub fn group_digits(n: usize) -> String {
    let s = n.to_string();
    let mut out = String::new();
    for (i, c) in s.chars().enumerate() {
        if i > 0 && (s.len() - i) % 3 == 0 {
            out.push(',');
        }
        out.push(c);
    }
    out
}

pub fn plays_text(n: usize) -> String {
    if n == 1 {
        "1 play".into()
    } else {
        format!("{} plays", group_digits(n))
    }
}

fn plain(kind: i32, title: impl Into<String>) -> Row {
    Row::Plain { kind, title: title.into(), subtitle: String::new(), detail: String::new() }
}

fn note(text: &str) -> Row {
    plain(kind::NOTE, text)
}

/// Splits a sorted list into runs by [label]: letter rows between them.
fn with_letters<T>(list: &[T], label: impl Fn(&T) -> String, mut row: impl FnMut(usize, &T) -> Row, rows: &mut Vec<Row>) {
    let mut last: Option<String> = None;
    for (i, x) in list.iter().enumerate() {
        let l = label(x);
        if last.as_deref() != Some(l.as_str()) {
            rows.push(plain(kind::LETTER, l.clone()));
            last = Some(l);
        }
        rows.push(row(i, x));
    }
}

fn song_row(song: &SongRef, pos: usize) -> Row {
    Row::Song { song: song.clone(), pos, track: false, sub: song.artist.clone(), detail: song.album.clone(), handle: false, spacer: false }
}

fn album_tile(a: &Arc<Album>, show_year: bool, favorite: bool) -> TileData {
    TileData {
        title: a.title.clone(),
        subtitle: if show_year { if a.year > 0 { a.year.to_string() } else { " ".into() } } else { a.artist.clone() },
        cover: a.songs.first().map(|s| Cover::Song(s.clone(), 400)).unwrap_or(Cover::None),
        favorite,
        open: Route::Album(a.id.clone()),
        songs: a.songs.clone(),
        album_id: Some(a.id.clone()),
    }
}

/// Albums as rows of tiles, with optional section labels.
fn tile_rows(sections: Vec<(String, Vec<TileData>)>, columns: usize, rows: &mut Vec<Row>) {
    for (label, tiles) in sections {
        if !label.is_empty() {
            rows.push(plain(kind::LETTER, label));
        }
        for chunk in tiles.chunks(columns.max(1)) {
            rows.push(Row::Tiles(chunk.to_vec()));
        }
    }
}

fn album_sections(list: &[Arc<Album>], sort: AlbumSort, a: &App) -> Vec<(String, Vec<TileData>)> {
    let mut out: Vec<(String, Vec<TileData>)> = Vec::new();
    for al in list {
        let label = match sort {
            AlbumSort::Artist => index_letter(&al.artist).to_string(),
            AlbumSort::Newest | AlbumSort::Oldest => {
                if al.year > 0 {
                    al.year.to_string()
                } else {
                    "Unknown Year".into()
                }
            }
            AlbumSort::Recent => String::new(),
        };
        let t = album_tile(al, false, a.is_favorite_album(&al.id));
        match out.last_mut() {
            Some((l, v)) if *l == label => v.push(t),
            _ => out.push((label, vec![t])),
        }
    }
    out
}

/// Builds what [route] shows.
pub fn build(route: &Route, filters: &mut Filters, columns: usize, search: &str, filter: &str) -> Page {
    app::with(|a| match route {
        Route::Recent => recent(a, columns),
        Route::Songs => songs(a, filters),
        Route::Albums => albums(a, filters, columns),
        Route::Artists => artists(a, filters),
        Route::Album(id) => album(a, id),
        Route::Artist(name) => artist(a, name, columns),
        Route::Playlist(id) => playlist(a, id, filter),
        Route::Favorites => favorites(a, filter),
        Route::Smart(k) => smart(a, k),
        Route::Linked => linked_page(a, filters, filter),
        Route::Duplicates => duplicates(a, filters),
        Route::Search => search_page(a, search),
        _ => Page::default(),
    })
}

fn recent(a: &App, columns: usize) -> Page {
    let mut albums: Vec<Arc<Album>> = a.albums.iter().filter(|al| al.songs.iter().any(|s| offline::can_play(s))).cloned().collect();
    albums.sort_by(|x, y| y.created.cmp(&x.created));
    albums.truncate(60);
    let mut rows = vec![plain(kind::HEADER, "")];
    if a.songs.is_empty() {
        rows.push(note(if a.server.is_none() && a.local_songs.is_empty() {
            "Connect your music server on the Server page, or choose your music folders in Settings → Library."
        } else {
            "Loading your library…"
        }));
    }
    let tiles = albums.iter().map(|al| album_tile(al, false, a.is_favorite_album(&al.id))).collect();
    tile_rows(vec![(String::new(), tiles)], columns, &mut rows);
    Page { rows, header: Header { title: "Recently Added".into(), ..Default::default() }, ..Default::default() }
}

fn songs(a: &App, f: &Filters) -> Page {
    let base = if f.songs_favorites { a.favorite_songs() } else { a.songs.clone() };
    let base = app::sort_songs(offline::playable(base), a.song_sort);
    let placed: Vec<SongRef> = match f.songs_where {
        1 => base.into_iter().filter(|s| s.is_local()).collect(),
        2 => base.into_iter().filter(|s| !s.is_local()).collect(),
        _ => base,
    };
    let list: Vec<SongRef> = match &f.songs_artist {
        Some(name) => {
            let k = match_key(name);
            placed.into_iter().filter(|s| match_key(s.library_artist()) == k || match_key(&s.artist) == k).collect()
        }
        None => placed,
    };
    let mut rows = vec![plain(kind::HEADER, "")];
    if a.song_sort == SongSort::Recent {
        rows.extend(list.iter().enumerate().map(|(i, s)| song_row(s, i)));
    } else {
        let by_title = a.song_sort == SongSort::Title;
        with_letters(&list, |s| index_letter(if by_title { &s.title } else { s.library_artist() }).to_string(), |i, s| song_row(s, i), &mut rows);
    }
    let mut actions = vec![
        ("sort".to_string(), a.song_sort.label().to_string(), 0, false, true, true),
        ("favorites".to_string(), "Favorites".to_string(), 6, f.songs_favorites, false, true),
        ("artist".to_string(), f.songs_artist.clone().unwrap_or_else(|| "All Artists".into()), if f.songs_artist.is_some() { 24 } else { 0 }, f.songs_artist.is_some(), f.songs_artist.is_none(), true),
    ];
    if !a.local_songs.is_empty() && a.server.is_some() {
        actions.push(("where".into(), WHERE[f.songs_where].into(), 0, false, true, true));
    }
    Page {
        rows,
        header: Header { title: "Songs".into(), subtitle: song_count(list.len()), actions, play: true, ..Default::default() },
        songs: list,
        selectable: true,
        ..Default::default()
    }
}

fn albums(a: &App, f: &Filters, columns: usize) -> Page {
    let list: Vec<Arc<Album>> = a
        .albums
        .iter()
        .filter(|al| !f.albums_favorites || a.is_favorite_album(&al.id))
        .filter(|al| al.songs.iter().any(|s| offline::can_play(s)))
        .cloned()
        .collect();
    let list = app::sort_albums(&list, a.album_sort);
    let mut rows = vec![plain(kind::HEADER, "")];
    tile_rows(album_sections(&list, a.album_sort, a), columns, &mut rows);
    Page {
        rows,
        header: Header {
            title: "Albums".into(),
            subtitle: if list.len() == 1 { "1 album".into() } else { format!("{} albums", group_digits(list.len())) },
            actions: vec![
                ("albumsort".into(), a.album_sort.label().into(), 0, false, true, true),
                ("albumfavorites".into(), "Favorites".into(), 6, f.albums_favorites, false, true),
            ],
            ..Default::default()
        },
        ..Default::default()
    }
}

fn artists(a: &App, f: &Filters) -> Page {
    let list: Vec<Arc<Artist>> = a
        .artists
        .iter()
        .filter(|ar| !f.artists_favorites || a.is_favorite_artist(&ar.name))
        .filter(|ar| ar.songs.iter().any(|s| offline::can_play(s)))
        .cloned()
        .collect();
    let mut rows = vec![plain(kind::HEADER, "")];
    with_letters(&list, |ar| index_letter(&ar.name).to_string(), |_, ar| Row::Artist(ar.clone()), &mut rows);
    Page {
        rows,
        header: Header {
            title: "Artists".into(),
            subtitle: format!("{} artists", group_digits(list.len())),
            actions: vec![("artistfavorites".into(), "Favorites".into(), 6, f.artists_favorites, false, true)],
            ..Default::default()
        },
        ..Default::default()
    }
}

fn missing(title: &str, text: &str) -> Page {
    Page { rows: vec![plain(kind::HEADER, ""), note(text)], header: Header { title: title.into(), ..Default::default() }, ..Default::default() }
}

fn album(a: &App, id: &str) -> Page {
    let Some(al) = a.albums_by_id.get(id) else { return missing("Album", "This album isn't in your library any more.") };
    let mut rows = vec![plain(kind::HERO, "")];
    let album_key = match_key(&al.artist);
    for (i, s) in al.songs.iter().enumerate() {
        // The artist only shows when it isn't the album's own (a guest, a compilation).
        let sub = if match_key(&s.artist) == album_key { String::new() } else { s.artist.clone() };
        rows.push(Row::Song { song: s.clone(), pos: i, track: true, sub, detail: String::new(), handle: false, spacer: false });
    }
    rows.push(plain(kind::FOOTER, length_text(&al.songs)));
    let genre = al.songs.first().map(|s| s.genre.clone()).unwrap_or_default();
    let detail: Vec<String> = [genre, if al.year > 0 { al.year.to_string() } else { String::new() }].into_iter().filter(|x| !x.is_empty()).collect();
    let mut actions = vec![("more".to_string(), "More".to_string(), 22, false, false, true)];
    if al.songs.iter().any(|s| !s.is_local()) {
        actions.insert(0, ("download".into(), "Download".into(), 8, false, false, true));
    }
    Page {
        rows,
        songs: al.songs.clone(),
        selectable: true,
        header: Header {
            title: al.title.clone(),
            subtitle: al.artist.clone(),
            hero_subtitle_link: true,
            hero_detail: detail.join(" · "),
            hero_cover: al.songs.first().map(|s| Cover::Song(s.clone(), 600)),
            hero_favorite: Some(a.is_favorite_album(&al.id)),
            actions,
            ..Default::default()
        },
        ..Default::default()
    }
}

fn artist(a: &App, name: &str, columns: usize) -> Page {
    let k = match_key(name);
    let Some(ar) = a.artists.iter().find(|x| match_key(&x.name) == k) else {
        return missing(name, "This artist isn't in your library any more.");
    };
    let mut albums = ar.albums.clone();
    albums.sort_by(|x, y| y.year.cmp(&x.year).then(y.created.cmp(&x.created)));
    let songs: Vec<SongRef> = albums.iter().rev().flat_map(|al| al.songs.iter().cloned()).collect();
    let mut rows = vec![plain(kind::ARTIST_HERO, "")];
    let tiles = albums.iter().map(|al| album_tile(al, true, a.is_favorite_album(&al.id))).collect();
    tile_rows(vec![(String::new(), tiles)], columns, &mut rows);
    let albums_text = if albums.len() == 1 { "1 album".to_string() } else { format!("{} albums", albums.len()) };
    Page {
        rows,
        songs,
        header: Header {
            title: ar.name.clone(),
            subtitle: format!("{albums_text} · {}", song_count(ar.songs.len())),
            hero_cover: ar.songs.first().map(|s| Cover::Song(s.clone(), 500)),
            hero_favorite: Some(a.is_favorite_artist(&ar.name)),
            ..Default::default()
        },
        ..Default::default()
    }
}

/// The songs matching the playlist search box: every word in the title, artist or album.
pub fn filtered(songs: Vec<SongRef>, filter: &str) -> Vec<SongRef> {
    let words: Vec<String> = filter.split_whitespace().map(str::to_lowercase).collect();
    if words.is_empty() {
        return songs;
    }
    songs
        .into_iter()
        .filter(|s| {
            let text = format!("{} {} {} {}", s.title, s.artist, s.album, s.album_artist).to_lowercase();
            words.iter().all(|w| text.contains(w.as_str()))
        })
        .collect()
}

/// A playlist or Favorite Songs: songs with one drag handle per linked block, then Add Music.
/// While the search box has text, only the matching songs show, without drag handles.
fn song_list(a: &App, songs: Vec<SongRef>, playlist_id: &str, empty: &str, filter: &str) -> Vec<Row> {
    let mut rows = vec![plain(kind::HERO, "")];
    if !songs.is_empty() {
        rows.push(plain(kind::COLUMN_HEADS, ""));
    }
    if !filter.trim().is_empty() {
        if songs.is_empty() {
            rows.push(note("No songs here match your search."));
        }
        for (i, s) in songs.iter().enumerate() {
            rows.push(Row::Song { song: s.clone(), pos: i, track: false, sub: s.artist.clone(), detail: s.album.clone(), handle: false, spacer: false });
        }
        return rows;
    }
    if songs.is_empty() {
        rows.push(note(empty));
    }
    let gid = if playlist_id == FAVORITES { None } else { Some(playlist_id) };
    let ids: Vec<String> = songs.iter().map(|s| s.id.clone()).collect();
    let group_of = |id: &str| a.group(id, gid).map(|g| g.id.clone());
    for block in linked::blocks(&ids, &group_of) {
        let first = *block.start();
        for i in block {
            let s = &songs[i];
            rows.push(Row::Song { song: s.clone(), pos: i, track: false, sub: s.artist.clone(), detail: s.album.clone(), handle: i == first, spacer: true });
        }
    }
    rows.push(plain(kind::ADD_MUSIC, "Add Music"));
    rows
}

fn playlist(a: &App, id: &str, filter: &str) -> Page {
    let Some(p) = a.playlist(id) else { return missing("Playlist", "This playlist was deleted.") };
    let all = a.songs_for(&p.song_ids);
    let missing_n = missing_ids(a, &p.song_ids).len();
    let detail = length_text(&all);
    let songs = filtered(all, filter);
    Page {
        rows: song_list(a, songs.clone(), id, "This playlist is empty. Use Add Music to fill it.", filter),
        songs,
        playlist_id: Some(id.to_string()),
        reorder: filter.trim().is_empty(),
        selectable: true,
        header: Header {
            title: p.name.clone(),
            hero_description: p.description.clone(),
            hero_detail: detail,
            hero_missing: if missing_n > 0 { format!("{} can't be found", song_count(missing_n)) } else { String::new() },
            hero_cover: Some(Cover::Playlist(p.id.clone(), 600)),
            hero_favorite: Some(p.favorite),
            actions: vec![
                ("edit".into(), "Edit".into(), 18, false, false, true),
                ("more".into(), "More".into(), 22, false, false, true),
            ],
            ..Default::default()
        },
        ..Default::default()
    }
}

/// A playlist's song ids that no song in the library answers to (each once).
pub fn missing_ids(a: &App, ids: &[String]) -> Vec<String> {
    let mut seen = HashSet::new();
    ids.iter().filter(|id| a.song(id).is_none() && seen.insert(id.as_str())).cloned().collect()
}

fn favorites(a: &App, filter: &str) -> Page {
    let all = a.favorite_songs();
    let detail = length_text(&all);
    let songs = filtered(all, filter);
    Page {
        rows: song_list(a, songs.clone(), FAVORITES, "Star songs anywhere (or use Add Music) to keep them here.", filter),
        header: Header {
            title: "Favorite Songs".into(),
            hero_detail: detail,
            hero_art: 1,
            actions: vec![("more".into(), "More".into(), 22, false, false, true)],
            ..Default::default()
        },
        songs,
        playlist_id: Some(FAVORITES.into()),
        reorder: filter.trim().is_empty(),
        selectable: true,
        ..Default::default()
    }
}

fn smart(a: &App, k: &str) -> Page {
    let (title, mut songs) = match k {
        "most" => ("Most Played", a.most_played()),
        "recent" => ("Recently Played", a.recently_played()),
        _ => ("Never Played", a.never_played()),
    };
    if k != "never" {
        songs.truncate(100);
    }
    let mut rows = vec![plain(kind::HEADER, "")];
    for (i, s) in songs.iter().enumerate() {
        let sub = if k == "most" { format!("{} · {}", s.artist, plays_text(a.play_count(s))) } else { s.artist.clone() };
        rows.push(Row::Song { song: s.clone(), pos: i, track: false, sub, detail: s.album.clone(), handle: false, spacer: false });
    }
    if songs.is_empty() {
        rows.push(note("Nothing here yet."));
    }
    Page {
        rows,
        header: Header { title: title.into(), subtitle: song_count(songs.len()), play: true, ..Default::default() },
        songs,
        selectable: true,
        ..Default::default()
    }
}

fn duplicates(_a: &App, f: &mut Filters) -> Page {
    let mut rows = vec![plain(kind::HEADER, "")];
    rows.push(Row::Plain {
        kind: kind::NOTE,
        title: "Songs that are here more than once: the same title and artist, within 3 seconds. Remasters count; live versions and remixes don't.".into(),
        subtitle: "small".into(),
        detail: String::new(),
    });
    let mut songs = Vec::new();
    let subtitle = match &f.duplicates {
        None => "Looking…".to_string(),
        Some(groups) => {
            for g in groups {
                for (j, s) in g.iter().enumerate() {
                    let pos = songs.len();
                    songs.push(s.clone());
                    let place = if s.is_local() { "On this PC" } else if downloads::is_downloaded(&s.id) { "Downloaded" } else { "Server" };
                    let detail: Vec<String> = [s.album.clone(), format_time(s.duration), place.to_string()].into_iter().filter(|x| !x.is_empty()).collect();
                    if j == 0 && pos > 0 {
                        rows.push(plain(kind::SPACER, ""));
                    }
                    rows.push(Row::Song { song: s.clone(), pos, track: false, sub: detail.join(" · "), detail: String::new(), handle: false, spacer: false });
                }
            }
            if groups.is_empty() {
                rows.push(note("No duplicates found. Every song is in your library once."));
            }
            format!("{} sets · {}", groups.len(), song_count(songs.len()))
        }
    };
    Page { rows, header: Header { title: "Duplicates".into(), subtitle, ..Default::default() }, songs, selectable: true, ..Default::default() }
}

/// The duplicates of [songs], worked out off the window's thread.
pub fn find_duplicates(songs: &[SongRef]) -> Vec<Vec<SongRef>> {
    let by_id: HashMap<&str, &SongRef> = songs.iter().map(|s| (s.id.as_str(), s)).collect();
    let items: Vec<crate::core::duplicates::Item> = songs
        .iter()
        .map(|s| crate::core::duplicates::Item { id: s.id.clone(), title: s.title.clone(), artist: s.artist.clone(), album: s.album.clone(), seconds: s.duration as i32 })
        .collect();
    crate::core::duplicates::find(&items, 3)
        .into_iter()
        .map(|g| g.ids.iter().filter_map(|id| by_id.get(id.as_str()).map(|s| (*s).clone())).collect())
        .collect()
}

/// A linked group's bar color: the one picked for it; else its first song's cover color (Settings
/// → "Link colors from album art"; the accent until the cover is in); else the accent color.
pub fn group_color(a: &App, g: &crate::model::LinkGroup) -> Color {
    if let Some(c) = g.color {
        return Color::from_argb_encoded(c as u32);
    }
    if a.art_colors {
        if let Some(c) = a.songs_for(&g.song_ids).first().and_then(|s| artwork::art_color(s)) {
            return Color::from_argb_encoded(c);
        }
    }
    accent_color()
}

/// A group's name as shown: its own, else made from its songs' titles.
pub fn group_name(a: &App, g: &crate::model::LinkGroup) -> String {
    let songs = a.songs_for(&g.song_ids);
    let titles: Vec<&str> = songs.iter().map(|s| s.title.as_str()).collect();
    crate::core::linked::shown_name(g.name.as_deref(), &titles)
}

fn linked_page(a: &App, f: &Filters, query: &str) -> Page {
    let mut rows = vec![plain(kind::HEADER, "")];
    let searching = !query.trim().is_empty();
    // The search box: groups whose name, song titles or artists have every typed word.
    let matching = |list: &[crate::model::LinkGroup]| -> Vec<crate::model::LinkGroup> {
        list.iter()
            .filter(|g| {
                let songs = a.songs_for(&g.song_ids);
                let titles: Vec<&str> = songs.iter().map(|s| s.title.as_str()).collect();
                let artists: Vec<&str> = songs.iter().map(|s| s.artist.as_str()).collect();
                crate::core::linked::group_matches(query, g.name.as_deref(), &titles, &artists)
            })
            .cloned()
            .collect()
    };
    let groups = matching(&a.state.groups);
    let with_groups: Vec<_> = a.state.playlists.iter().filter(|p| !p.groups.is_empty()).map(|p| (p, matching(&p.groups))).filter(|(_, g)| !g.is_empty()).collect();
    if groups.is_empty() && with_groups.is_empty() {
        rows.push(note(if searching {
            "No linked groups match. The search looks at group names, song titles and artists."
        } else {
            "Link songs that belong together (an intro and the next track, a suite): click them in order on Songs or in a playlist, then Link in the bar at the bottom."
        }));
    }
    let section = |key: &str, title: String, list: &[crate::model::LinkGroup], pid: Option<&str>, place: &str, rows: &mut Vec<Row>| {
        // While searching, every section with a match is open.
        let expanded = searching || !f.linked_collapsed.contains(key);
        rows.push(Row::Heading {
            key: key.to_string(),
            title,
            count: if list.len() == 1 { "1 group".into() } else { format!("{} groups", list.len()) },
            expanded,
        });
        if !expanded {
            return;
        }
        for g in list {
            let songs = a.songs_for(&g.song_ids);
            let custom = if g.color.is_some() { " · custom color" } else { "" };
            rows.push(Row::GroupTop {
                group: g.id.clone(),
                playlist: pid.map(str::to_string),
                title: group_name(a, g),
                detail: format!("{} · {place}{custom}", song_count(songs.len())),
                color: group_color(a, g),
            });
            let n = songs.len();
            for (i, s) in songs.iter().enumerate() {
                rows.push(Row::GroupSong { group: g.id.clone(), playlist: pid.map(str::to_string), i, n, song: s.clone(), songs: songs.clone() });
            }
            rows.push(plain(kind::SPACER, ""));
        }
    };
    if !groups.is_empty() {
        section("everywhere", "Everywhere".into(), &groups, None, "Library", &mut rows);
    }
    for (p, list) in with_groups {
        section(&p.id, format!("In “{}”", p.name), &list, Some(&p.id), &p.name, &mut rows);
    }
    Page {
        rows,
        header: Header {
            title: "Linked".into(),
            subtitle: "Shuffle keeps these together and in order. Click a heading to show or hide its groups; Rename gives a group its own name.".into(),
            ..Default::default()
        },
        ..Default::default()
    }
}

fn search_page(a: &App, query: &str) -> Page {
    let q = query.trim().to_lowercase();
    let mut rows = vec![plain(kind::HEADER, "")];
    let title = if q.is_empty() { "Search".to_string() } else { format!("Results for “{}”", query.trim()) };
    if q.is_empty() {
        rows.push(note("Type in the search box (top left) to search songs, artists, albums and playlists."));
        return Page { rows, header: Header { title, ..Default::default() }, ..Default::default() };
    }
    let artists: Vec<_> = a.artists.iter().filter(|x| x.name.to_lowercase().contains(&q)).take(8).cloned().collect();
    let albums: Vec<_> = a.albums.iter().filter(|x| x.title.to_lowercase().contains(&q) || x.artist.to_lowercase().contains(&q)).take(12).cloned().collect();
    // By title, then artist ("The" ignored), so the list that plays from a double-click is in order.
    let mut songs: Vec<SongRef> = a.songs.iter().filter(|s| s.title.to_lowercase().contains(&q) || s.artist.to_lowercase().contains(&q)).cloned().collect();
    let key = |s: &SongRef| (crate::core::shuffle::name_key(&s.title), crate::core::shuffle::name_key(&s.artist));
    songs.sort_by_cached_key(key);
    songs.truncate(80);
    let playlists: Vec<_> = a.state.playlists.iter().filter(|p| p.name.to_lowercase().contains(&q)).collect();
    if !artists.is_empty() {
        rows.push(plain(kind::SECTION, "Artists"));
        rows.extend(artists.into_iter().map(Row::Artist));
    }
    if !albums.is_empty() {
        rows.push(plain(kind::SECTION, "Albums"));
        for al in albums {
            rows.push(Row::Link {
                title: al.title.clone(),
                subtitle: al.artist.clone(),
                cover: al.songs.first().map(|s| Cover::Song(s.clone(), 120)).unwrap_or(Cover::None),
                round: false,
                open: Route::Album(al.id.clone()),
                songs: al.songs.clone(),
                favorite: a.is_favorite_album(&al.id),
            });
        }
    }
    if !playlists.is_empty() {
        rows.push(plain(kind::SECTION, "Playlists"));
        for p in playlists {
            rows.push(Row::Link {
                title: p.name.clone(),
                subtitle: song_count(p.song_ids.len()),
                cover: Cover::Playlist(p.id.clone(), 120),
                round: false,
                open: Route::Playlist(p.id.clone()),
                songs: a.songs_for(&p.song_ids),
                favorite: p.favorite,
            });
        }
    }
    if !songs.is_empty() {
        rows.push(plain(kind::SECTION, "Songs"));
        rows.extend(songs.iter().enumerate().map(|(i, s)| song_row(s, i)));
    }
    if rows.len() == 1 {
        rows.push(note("Nothing matches."));
    }
    Page { rows, header: Header { title, ..Default::default() }, songs, selectable: true, ..Default::default() }
}

// ---------------- The lazy model ----------------

/// What a row needs that isn't in the row: who's playing, favorites, the selection.
pub struct Context {
    pub playing: Option<String>,
    pub selection: HashMap<String, usize>,
    pub playlist_id: Option<String>,
    pub local_exists: bool,
}

pub struct PageModel {
    rows: RefCell<Vec<Row>>,
    ctx: RefCell<Context>,
    /// Rows waiting for a cover, by cover key.
    waiting: RefCell<HashMap<String, Vec<usize>>>,
    notify: ModelNotify,
}

impl PageModel {
    pub fn new() -> Rc<Self> {
        Rc::new(PageModel {
            rows: RefCell::new(Vec::new()),
            ctx: RefCell::new(Context { playing: None, selection: HashMap::new(), playlist_id: None, local_exists: false }),
            waiting: RefCell::new(HashMap::new()),
            notify: ModelNotify::default(),
        })
    }

    pub fn set(&self, rows: Vec<Row>, ctx: Context) {
        *self.rows.borrow_mut() = rows;
        *self.ctx.borrow_mut() = ctx;
        self.waiting.borrow_mut().clear();
        self.notify.reset();
    }

    pub fn set_context(&self, ctx: Context) {
        *self.ctx.borrow_mut() = ctx;
        self.redraw();
    }

    /// Everything on screen draws again (favorites, the playing song, selection changed).
    pub fn redraw(&self) {
        let n = self.rows.borrow().len();
        for i in 0..n {
            self.notify.row_changed(i);
        }
    }

    /// The letter (or year) of the section row [i] is in, for the pinned header: the nearest
    /// letter row at or above it; None above the first one, or on a page without letters.
    pub fn letter_at(&self, i: usize) -> Option<String> {
        let rows = self.rows.borrow();
        rows.get(..=i.min(rows.len().saturating_sub(1)))?.iter().rev().find_map(|r| match r {
            Row::Plain { kind: kind::LETTER, title, .. } => Some(title.clone()),
            _ => None,
        })
    }

    pub fn row(&self, i: usize) -> Option<Row> {
        self.rows.borrow().get(i).cloned()
    }

    pub fn len(&self) -> usize {
        self.rows.borrow().len()
    }

    pub fn cover_arrived(&self, key: &str) {
        let rows = self.waiting.borrow_mut().remove(key);
        for i in rows.unwrap_or_default() {
            self.notify.row_changed(i);
        }
    }

    fn image(&self, row: usize, cover: &Cover) -> Option<Image> {
        let (img, key) = image_of(cover);
        if img.is_none() {
            if let Some(k) = key {
                self.waiting.borrow_mut().entry(k).or_default().push(row);
            }
        }
        img
    }
}

/// The cover (if loaded) and the key it arrives under (if it's coming).
pub fn image_of(cover: &Cover) -> (Option<Image>, Option<String>) {
    match cover {
        Cover::None => (None, None),
        Cover::Song(s, size) => (artwork::cover(s, *size), Some(artwork::key_of(s, *size))),
        Cover::Playlist(id, size) => {
            let p = app::with(|a| a.playlist(id).cloned());
            let Some(p) = p else { return (None, None) };
            if p.art.is_some() {
                let img = artwork::playlist_image(&p, *size);
                (img, artwork::playlist_key(&p, *size))
            } else {
                let first = app::with(|a| p.song_ids.iter().find_map(|id| a.song(id)));
                match first {
                    Some(s) => (artwork::cover(&s, *size), Some(artwork::key_of(&s, *size))),
                    None => (None, None),
                }
            }
        }
    }
}

fn s(x: &str) -> SharedString {
    SharedString::from(x)
}

impl Model for PageModel {
    type Data = Item;

    fn row_count(&self) -> usize {
        self.rows.borrow().len()
    }

    fn row_data(&self, i: usize) -> Option<Item> {
        let row = self.rows.borrow().get(i)?.clone();
        let mut it = Item { index: i as i32, bar: Color::from_argb_encoded(0), ..Default::default() };
        match &row {
            Row::Plain { kind, title, subtitle, detail } => {
                it.kind = *kind;
                it.title = s(title);
                it.subtitle = s(subtitle);
                it.detail = s(detail);
            }
            Row::Song { song, track, sub, detail, handle, spacer, .. } => {
                let ctx = self.ctx.borrow();
                it.kind = if *track { kind::TRACK } else { kind::SONG };
                it.title = s(&song.title);
                it.subtitle = s(sub);
                it.detail = s(detail);
                it.time = s(&format_time(song.duration));
                it.track = if song.track > 0 { s(&song.track.to_string()) } else { SharedString::default() };
                let canonical = app::with(|a| a.canonical(&song.id).to_string());
                it.playing = ctx.playing.as_deref() == Some(canonical.as_str());
                it.order = ctx.selection.get(&song.id).map(|n| *n as i32 + 1).unwrap_or(0);
                it.selected = it.order > 0;
                it.dimmed = !offline::can_play(song);
                it.handle = *handle;
                it.expanded = *spacer;
                let pid = ctx.playlist_id.clone();
                let (prev, next) = {
                    let rows = self.rows.borrow();
                    let song_at = |k: Option<usize>| match k.and_then(|k| rows.get(k)) {
                        Some(Row::Song { song, .. }) => Some(song.id.clone()),
                        _ => None,
                    };
                    (song_at(i.checked_sub(1)), song_at(Some(i + 1)))
                };
                let (fav, bar, cap) = app::with(|a| {
                    let gid = pid.as_deref().filter(|p| *p != FAVORITES);
                    let g = a.group(&song.id, gid);
                    // Where this song sits in its linked run: the bar is rounded off and set apart
                    // at the run's ends, so two groups next to each other read as two.
                    let same = |other: &Option<String>| match (g, other) {
                        (Some(g), Some(o)) => a.group(o, gid).is_some_and(|x| x.id == g.id),
                        _ => false,
                    };
                    let cap = if g.is_some() { i32::from(!same(&prev)) | if same(&next) { 0 } else { 2 } } else { 0 };
                    (a.is_favorite(&song.id), g.map(|g| group_color(a, g)), cap)
                });
                it.favorite = fav;
                it.cap = cap;
                if let Some(c) = bar {
                    it.bar = c;
                }
                it.mark = if downloads::is_pending(&song.id) {
                    3
                } else if downloads::is_downloaded(&song.id) {
                    2
                } else if !song.is_local() && ctx.local_exists {
                    1
                } else {
                    0
                };
                drop(ctx);
                if !*track {
                    if let Some(img) = self.image(i, &Cover::Song(song.clone(), 120)) {
                        it.image = img;
                        it.has_image = true;
                    }
                }
            }
            Row::Tiles(tiles) => {
                it.kind = kind::TILES;
                let mut out = Vec::with_capacity(tiles.len());
                for t in tiles {
                    let img = self.image(i, &t.cover);
                    out.push(Tile {
                        id: SharedString::default(),
                        title: s(&t.title),
                        subtitle: s(&t.subtitle),
                        has_image: img.is_some(),
                        image: img.unwrap_or_default(),
                        favorite: t.favorite,
                    });
                }
                it.tiles = ModelRc::new(VecModel::from(out));
            }
            Row::Artist(ar) => {
                it.kind = kind::ARTIST;
                it.title = s(&ar.name);
                it.favorite = app::with(|a| a.is_favorite_artist(&ar.name));
                if let Some(first) = ar.songs.first() {
                    if let Some(img) = self.image(i, &Cover::Song(first.clone(), 120)) {
                        it.image = img;
                        it.has_image = true;
                    }
                }
            }
            Row::Link { title, subtitle, cover, round, favorite, .. } => {
                it.kind = kind::LIST_ROW;
                it.title = s(title);
                it.subtitle = s(subtitle);
                it.favorite = *favorite;
                it.mark = *round as i32;
                if let Some(img) = self.image(i, cover) {
                    it.image = img;
                    it.has_image = true;
                }
            }
            Row::Heading { title, count, expanded, .. } => {
                it.kind = kind::HEADING;
                it.title = s(title);
                it.subtitle = s(count);
                it.expanded = *expanded;
            }
            Row::GroupTop { title, detail, color, .. } => {
                it.kind = kind::GROUP_TOP;
                it.title = s(title);
                it.subtitle = s(detail);
                it.bar = *color;
            }
            Row::GroupSong { i: pos, n, song, .. } => {
                it.kind = kind::GROUP_SONG;
                it.track = s(&(pos + 1).to_string());
                it.title = s(&song.title);
                it.subtitle = s(&song.artist);
                it.order = (*pos > 0) as i32 + if pos + 1 < *n { 2 } else { 0 };
                it.handle = pos + 1 == *n;
            }
            Row::StatEntry { rank, title, subtitle, cover, round, .. } => {
                it.kind = kind::STAT_ENTRY;
                it.track = s(&rank.to_string());
                it.title = s(title);
                it.subtitle = s(subtitle);
                it.mark = *round as i32;
                if let Some(img) = self.image(i, cover) {
                    it.image = img;
                    it.has_image = true;
                }
            }
            Row::PlayRow { title, subtitle, cover, right, from_app, .. } => {
                it.kind = kind::PLAY_ROW;
                it.title = s(title);
                it.subtitle = s(subtitle);
                it.detail = s(right);
                it.favorite = *from_app;
                if let Some(img) = self.image(i, cover) {
                    it.image = img;
                    it.has_image = true;
                }
            }
            Row::Entity { subtitle, button, round } => {
                it.kind = kind::ENTITY;
                it.subtitle = s(subtitle);
                it.detail = s(button);
                it.mark = *round as i32;
            }
            Row::Stats { kind: k, title, expanded } => {
                it.kind = *k;
                it.title = s(title);
                it.expanded = *expanded;
            }
        }
        Some(it)
    }

    fn model_tracker(&self) -> &dyn ModelTracker {
        &self.notify
    }
}

/// The songs a row stands for (for its menu): a song, an album tile, a group…
pub fn tile_at(row: &Row, t: usize) -> Option<TileData> {
    match row {
        Row::Tiles(v) => v.get(t).cloned(),
        _ => None,
    }
}

/// Album sort and song sort options, for their menus.
pub fn song_sorts() -> Vec<SongSort> {
    SongSort::ALL.to_vec()
}

pub fn album_sorts() -> Vec<AlbumSort> {
    AlbumSort::ALL.to_vec()
}

/// The playing song's id (as the library knows it).
pub fn playing_id() -> Option<String> {
    let id = player::with(|p| p.current().map(|s| s.id.clone()))?;
    Some(app::with(|a| a.canonical(&id).to_string()))
}
