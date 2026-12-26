//! The rows pages are made of, and how each is drawn (what rows.slint shows for each kind).

use super::lazy_list::{Cover, LazyList, LazyRow};
use super::{look, ss, Route};
use crate::app::{self, GroupAt};
use crate::core::stats::Kind;
use crate::model::{format_time, Album, Artist, SongRef};
use crate::{downloads, offline};
use crate::{Item, Mark, RowKind, Tile};
use slint::Model;
use std::collections::HashMap;
use std::rc::Rc;
use std::sync::Arc;

#[derive(Clone)]
pub struct SongRow {
    pub song: SongRef,
    /// Its place in the page's songs.
    pub pos: usize,
    /// An album's track: no cover, its number instead.
    pub track: bool,
    pub sub: String,
    pub detail: String,
    /// The drag handle (one per linked block), and room for it on the rows without one.
    pub handle: bool,
    pub handle_room: bool,
}

impl SongRow {
    pub fn new(song: &SongRef, pos: usize) -> SongRow {
        SongRow { song: song.clone(), pos, track: false, sub: song.artist.clone(), detail: song.album.clone(), handle: false, handle_room: false }
    }
}

#[derive(Clone)]
pub struct AlbumTile {
    pub album: Arc<Album>,
    pub subtitle: String,
    pub favorite: bool,
}

#[derive(Clone)]
pub struct Pick {
    pub name: String,
    pub detail: String,
    pub cover: Cover,
    pub open: Route,
}

#[derive(Clone)]
pub enum Row {
    /// A row that's ready as it is: a header, a letter, a note, a stats card…
    Plain(Item),
    Song(SongRow),
    Tiles(Vec<AlbumTile>),
    Artist(Arc<Artist>),
    /// A row with a picture: a click opens a page, or plays its one song. [songs] is what its menu acts on.
    Picture { item: Item, cover: Cover, open: Option<Route>, songs: Vec<SongRef> },
    /// A section of the Linked page, folded up or not.
    Heading { key: String, item: Item },
    GroupTop { at: GroupAt, item: Item },
    GroupSong { at: GroupAt, i: usize, songs: Rc<[SongRef]> },
    /// Stats' card: its top artist and song, each opening its own page.
    Recap { picks: Vec<Pick> },
    /// A stats page's top: the song, artist or album it's about, when the library has it.
    Entity { item: Item, is: Option<(Kind, SongRef)> },
}

pub fn plain(kind: RowKind, title: impl AsRef<str>) -> Row {
    Row::Plain(Item { kind, title: ss(title), ..Default::default() })
}

pub fn note(text: impl AsRef<str>) -> Row {
    plain(RowKind::Note, text)
}

#[derive(Default)]
pub struct Context {
    /// The playing song's id (as the library knows it).
    pub playing: Option<String>,
    /// Each selected song's place in the order they were picked.
    pub selection: HashMap<String, usize>,
    pub playlist_id: Option<String>,
    /// There are songs on this PC too, so the server's get a mark.
    pub local_exists: bool,
}

pub type PageList = LazyList<Row>;

impl LazyRow for Row {
    type Context = Context;

    fn item(&self, i: usize, list: &PageList) -> Item {
        match self {
            Row::Plain(item) | Row::Heading { item, .. } | Row::GroupTop { item, .. } | Row::Entity { item, .. } => item.clone(),
            Row::Song(row) => song_item(row, i, list),
            Row::Tiles(tiles) => {
                let tile = |t: &AlbumTile| Tile {
                    title: ss(&t.album.title),
                    subtitle: ss(&t.subtitle),
                    image: list.cover(i, &Cover::of(&t.album.songs, 400)),
                    favorite: t.favorite,
                };
                Item { kind: RowKind::Tiles, tiles: super::list(tiles.iter().map(tile).collect::<Vec<_>>()), ..Default::default() }
            }
            Row::Recap { picks } => {
                let tile = |p: &Pick| Tile { title: ss(&p.name), subtitle: ss(&p.detail), image: list.cover(i, &p.cover), favorite: false };
                Item { kind: RowKind::Recap, tiles: super::list(picks.iter().map(tile).collect::<Vec<_>>()), ..Default::default() }
            }
            Row::Artist(ar) => Item {
                kind: RowKind::Artist,
                round: true,
                title: ss(&ar.name),
                favorite: app::with(|a| a.is_favorite_artist(&ar.name)),
                image: list.cover(i, &Cover::of(&ar.songs, 120)),
                ..Default::default()
            },
            Row::Picture { item, cover, .. } => Item { image: list.cover(i, cover), ..item.clone() },
            Row::GroupSong { i: pos, songs, .. } => {
                let last = pos + 1 == songs.len();
                Item {
                    kind: RowKind::GroupSong,
                    track: ss((pos + 1).to_string()),
                    title: ss(&songs[*pos].title),
                    subtitle: ss(&songs[*pos].artist),
                    // Which way it can move: 1 up, 2 down.
                    order: i32::from(*pos > 0) + if last { 0 } else { 2 },
                    handle: last,
                    ..Default::default()
                }
            }
        }
    }
}

fn song_item(row: &SongRow, i: usize, list: &PageList) -> Item {
    let song = &row.song;
    let ctx = list.context();
    let order = ctx.selection.get(&song.id).map_or(0, |n| *n as i32 + 1);
    let mut it = Item {
        kind: if row.track { RowKind::Track } else { RowKind::Song },
        title: ss(&song.title),
        subtitle: ss(&row.sub),
        detail: ss(&row.detail),
        time: ss(format_time(song.duration)),
        track: if song.track > 0 { ss(song.track.to_string()) } else { Default::default() },
        order,
        selected: order > 0,
        dimmed: !offline::can_play(song),
        handle: row.handle,
        expanded: row.handle_room,
        mark: if downloads::is_pending(&song.id) {
            Mark::Downloading
        } else if downloads::is_downloaded(&song.id) {
            Mark::Downloaded
        } else if !song.is_local() && !song.is_youtube() && ctx.local_exists {
            Mark::Server
        } else {
            Mark::None
        },
        ..Default::default()
    };
    app::with(|a| {
        it.playing = ctx.playing.as_deref() == Some(a.canonical(&song.id));
        it.favorite = a.is_favorite(&song.id);
        let group_of = |s: &SongRef| a.group(&s.id, ctx.playlist_id.as_deref());
        if let Some(g) = group_of(song) {
            it.bar = look::group_color(a, g);
            let rows = list.rows();
            it.cap = run_ends(i, |k| matches!(rows.get(k), Some(Row::Song(o)) if group_of(&o.song).is_some_and(|x| x.id == g.id)));
        }
    });
    if !row.track {
        it.image = list.cover(i, &Cover::Song(song.clone(), 120));
    }
    it
}

/// Where row [i] sits in its linked run ([same]: whether another row is in the same group): 1 = first,
/// 2 = last, 3 = both. The bar is rounded off and set apart at the run's ends, so two groups next to
/// each other read as two.
pub fn run_ends(i: usize, same: impl Fn(usize) -> bool) -> i32 {
    let first = i == 0 || !same(i - 1);
    i32::from(first) | if same(i + 1) { 0 } else { 2 }
}

/// The letter (or year) of the section row [i] is in, for the pinned header: the nearest letter row
/// at or above it; None above the first one, or on a page without letters.
pub fn letter_at(list: &PageList, i: usize) -> Option<slint::SharedString> {
    let rows = list.rows();
    let above = rows.get(..=i.min(list.row_count().checked_sub(1)?))?;
    above.iter().rev().find_map(|r| match r {
        Row::Plain(item) if item.kind == RowKind::Letter => Some(item.title.clone()),
        _ => None,
    })
}

/// About where the row of song [id] is (the row, how far down, and the page's height), from the row
/// heights in rows.slint ([columns]: a playlist's); the album header is about 260 px.
pub fn place_of(list: &PageList, columns: bool, id: &str) -> Option<(usize, f32, f32)> {
    let mut y = 0.0;
    let mut at = None;
    for (i, row) in list.rows().iter().enumerate() {
        if matches!(row, Row::Song(r) if r.song.id == id) {
            at = Some((i, y));
        }
        y += match row {
            Row::Song(r) if !columns && r.track && r.sub.is_empty() => 44.0,
            Row::Song(_) => if columns { 52.0 } else { 54.0 },
            Row::Plain(item) if matches!(item.kind, RowKind::AlbumHero | RowKind::PlaylistHero) => 260.0,
            Row::Plain(item) if item.kind == RowKind::Header => 90.0,
            _ => 48.0,
        };
    }
    at.map(|(i, row_y)| (i, row_y, y))
}

