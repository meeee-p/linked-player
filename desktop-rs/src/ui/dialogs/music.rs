//! Picking music: Add to Playlist, Add Music, and the artist Songs shows.

use super::super::lazy_list::Cover;
use super::super::{nav, ss, with_ui};
use super::{name, pick_row, set_rows, show, then, After, Card, Dialog, PickRow, Typed};
use crate::app::{self, FAVORITES};
use crate::model::{count, dotted, Artist, SongRef};
use crate::runtime::snack;
use crate::{DialogKind, Item, Mark, RowKind};
use std::collections::HashSet;
use std::sync::Arc;

// ---------------- Add to Playlist ----------------

struct AddTo {
    ids: Vec<String>,
    /// The playlists listed (a sync can change them meanwhile).
    playlists: Vec<String>,
}

pub fn add_to_playlist(songs: Vec<SongRef>) {
    if songs.is_empty() {
        return;
    }
    let title = if songs.len() == 1 { "Add to Playlist".into() } else { format!("Add {}", count(songs.len(), "Song")) };
    let new = pick_row("New Playlist…", "");
    let mut rows = vec![PickRow { item: Item { kind: RowKind::New, ..new.item }, ..new }];
    let mut playlists = Vec::new();
    app::with(|a| {
        for p in a.sorted_playlists() {
            rows.push(pick_row(&p.name, &count(p.song_ids.len(), "song")).cover(Cover::Playlist(p.id.clone(), 120)));
            playlists.push(p.id.clone());
        }
    });
    let ids = songs.iter().map(|s| s.id.clone()).collect();
    show(AddTo { ids, playlists }, Card { kind: DialogKind::List, title, ok: "", ..Default::default() });
    set_rows(rows);
}

impl Dialog for AddTo {
    fn row(&mut self, i: usize) -> After {
        let ids = std::mem::take(&mut self.ids);
        match i.checked_sub(1) {
            None => then(move || {
                name("New Playlist", "", move |n| {
                    app::with_mut(|a| a.create_playlist(&n, &ids));
                    snack(format!("Added to “{n}”"));
                })
            }),
            // It says how many were added (and how many were already there).
            Some(i) => {
                let id = self.playlists[i].clone();
                then(move || app::with_mut(|a| a.add_to_playlist(&id, &ids)))
            }
        }
    }
}

// ---------------- Add Music ----------------

/// Searches the library and ticks songs to add, like Apple Music's sheet.
struct AddMusic {
    /// A playlist's id, or Favorite Songs.
    list: String,
    already: HashSet<String>,
    picked: Vec<String>,
    results: Vec<SongRef>,
}

pub fn add_music(list: String) {
    let (title, already) = app::with(|a| {
        let already = if list == FAVORITES { a.favorite_ids.clone() } else { a.playlist(&list).map(|p| p.song_ids.iter().cloned().collect()).unwrap_or_default() };
        (format!("Add to “{}”", a.list_name(&list).unwrap_or_default()), already)
    });
    let mut d = AddMusic { list, already, picked: Vec::new(), results: Vec::new() };
    d.find("");
    let card = Card { kind: DialogKind::List, title, ok: "Add", search: true, placeholder: "Songs, artists, albums".into(), ..Default::default() };
    let rows = d.rows();
    show(d, card);
    show_results(rows, 0, "");
}

fn show_results(rows: Vec<PickRow>, picked: usize, query: &str) {
    set_rows(rows);
    with_ui(|ui| {
        ui.set_dialog_list_label(ss(if query.trim().is_empty() { "Recently Added" } else { "Results" }));
        ui.set_dialog_ok(ss(if picked == 0 { "Add".into() } else { format!("Add {picked}") }));
        ui.set_dialog_ok_enabled(picked > 0);
    });
}

impl AddMusic {
    fn find(&mut self, query: &str) {
        let q = query.trim().to_lowercase();
        let found = |s: &&SongRef| [&s.title, &s.artist, &s.album].iter().any(|t| t.to_lowercase().contains(&q));
        self.results = app::with(|a| {
            if q.is_empty() {
                a.recently_added().into_iter().take(60).collect()
            } else {
                a.songs.iter().filter(found).take(200).cloned().collect()
            }
        });
    }

    fn row_of(&self, s: &SongRef) -> PickRow {
        let there = self.already.contains(&s.id);
        let subtitle = if there { "Already in the list".into() } else { dotted([&s.artist, &s.album]) };
        let mark = if there { Mark::There } else if self.picked.contains(&s.id) { Mark::Added } else { Mark::Add };
        pick_row(&s.title, &subtitle).cover(Cover::Song(s.clone(), 120)).mark(mark)
    }

    fn rows(&self) -> Vec<PickRow> {
        self.results.iter().map(|s| self.row_of(s)).collect()
    }
}

impl Dialog for AddMusic {
    fn search(&mut self, text: &str) {
        self.find(text);
        show_results(self.rows(), self.picked.len(), text);
    }

    fn row(&mut self, i: usize) -> After {
        let id = self.results[i].id.clone();
        if !self.already.contains(&id) {
            match self.picked.iter().position(|x| *x == id) {
                Some(at) => drop(self.picked.remove(at)),
                None => self.picked.push(id),
            }
            let query = with_ui(|ui| ui.get_dialog_input()).unwrap_or_default();
            show_results(self.rows(), self.picked.len(), &query);
        }
        After::Stay
    }

    fn done(self: Box<Self>, ok: bool, _: Typed) {
        if !ok || self.picked.is_empty() {
            return;
        }
        app::with_mut(|a| {
            if self.list == FAVORITES {
                let songs = a.songs_for(&self.picked);
                a.set_favorite(&songs, true);
            } else {
                a.add_to_playlist(&self.list, &self.picked);
            }
        });
    }
}

// ---------------- Songs → one artist ----------------

struct Artists(Vec<Arc<Artist>>);

pub fn pick_artist() {
    let mut d = Artists(Vec::new());
    let rows = d.find("");
    show(d, Card { kind: DialogKind::List, title: "Show One Artist".into(), ok: "", search: true, placeholder: "Find an artist".into(), ..Default::default() });
    set_rows(rows);
}

impl Artists {
    fn find(&mut self, query: &str) -> Vec<PickRow> {
        let q = query.trim().to_lowercase();
        self.0 = app::with(|a| a.artists.iter().filter(|x| !x.name.trim().is_empty() && x.name.to_lowercase().contains(&q)).take(300).cloned().collect());
        self.0.iter().map(|x| pick_row(&x.name, "").cover(Cover::of(&x.songs, 120)).round().mark(Mark::Open)).collect()
    }
}

impl Dialog for Artists {
    fn search(&mut self, text: &str) {
        set_rows(self.find(text));
    }
    fn row(&mut self, i: usize) -> After {
        let name = self.0[i].name.clone();
        then(move || nav::filter(|f| f.songs_artist = Some(name)))
    }
}
