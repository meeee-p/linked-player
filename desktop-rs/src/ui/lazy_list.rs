//! A list that makes a row only when it's on screen, and asks for its cover then: the pages, Up
//! Next and the dialogs' lists. When a cover arrives, just the rows showing it are drawn again.

use crate::app;
use crate::artwork;
use crate::model::SongRef;
use crate::Item;
use slint::{Image, Model, ModelNotify, ModelRc, ModelTracker};
use std::cell::{Ref, RefCell};
use std::collections::HashMap;
use std::rc::Rc;

/// A picture a row (or a page's header) shows.
#[derive(Clone, Default)]
pub enum Cover {
    #[default]
    None,
    Song(SongRef, u32),
    Playlist(String, u32),
}

impl Cover {
    /// The first song's cover.
    pub fn of(songs: &[SongRef], size: u32) -> Cover {
        songs.first().map_or(Cover::None, |s| Cover::Song(s.clone(), size))
    }

    /// The picture if it's in memory, else the key it will arrive under (if it's coming).
    pub fn load(&self) -> Result<Image, Option<String>> {
        match self {
            Cover::None => Err(None),
            Cover::Song(s, size) => artwork::cover(s, *size).ok_or_else(|| Some(artwork::key_of(s, *size))),
            Cover::Playlist(id, size) => {
                let Some(p) = app::with(|a| a.playlist(id).cloned()) else { return Err(None) };
                if p.art.is_some() {
                    return artwork::playlist_image(&p, *size).ok_or_else(|| artwork::playlist_key(&p, *size));
                }
                match app::with(|a| p.song_ids.iter().find_map(|id| a.song(id))) {
                    Some(s) => Cover::Song(s, *size).load(),
                    None => Err(None),
                }
            }
        }
    }
}

/// One row, before it becomes what Slint draws.
pub trait LazyRow: Clone + 'static {
    /// What rows need that isn't in them: the playing song, what's selected.
    type Context: Default;

    fn item(&self, i: usize, list: &LazyList<Self>) -> Item;
}

pub struct LazyList<R: LazyRow> {
    rows: RefCell<Vec<R>>,
    context: RefCell<R::Context>,
    /// Rows waiting for a cover, by its key.
    waiting: RefCell<HashMap<String, Vec<usize>>>,
    notify: ModelNotify,
}

impl<R: LazyRow> Default for LazyList<R> {
    fn default() -> Self {
        LazyList { rows: RefCell::default(), context: RefCell::default(), waiting: RefCell::default(), notify: ModelNotify::default() }
    }
}

impl<R: LazyRow> LazyList<R> {
    /// The list as Slint takes it.
    pub fn model(self: Rc<Self>) -> ModelRc<Item> {
        ModelRc::from(self as Rc<dyn Model<Data = Item>>)
    }

    pub fn set(&self, rows: Vec<R>, context: R::Context) {
        self.rows.replace(rows);
        self.context.replace(context);
        self.waiting.borrow_mut().clear();
        self.notify.reset();
    }

    pub fn set_context(&self, context: R::Context) {
        self.context.replace(context);
        self.redraw();
    }

    /// Changes the context without drawing anything again (see [LazyList::redraw_row]).
    pub fn replace_context<T>(&self, f: impl FnOnce(&mut R::Context) -> T) -> T {
        f(&mut self.context.borrow_mut())
    }

    pub fn context(&self) -> Ref<'_, R::Context> {
        self.context.borrow()
    }

    pub fn rows(&self) -> Ref<'_, Vec<R>> {
        self.rows.borrow()
    }

    pub fn row(&self, i: i32) -> Option<R> {
        self.rows.borrow().get(usize::try_from(i).ok()?).cloned()
    }

    /// Everything on screen draws again (favorites, the playing song, the selection changed).
    pub fn redraw(&self) {
        for i in 0..self.row_count() {
            self.notify.row_changed(i);
        }
    }

    pub fn redraw_row(&self, i: usize) {
        self.notify.row_changed(i);
    }

    /// Row [i]'s picture; one that's still loading leaves its place empty until it's there.
    pub fn cover(&self, i: usize, cover: &Cover) -> Image {
        cover.load().unwrap_or_else(|key| {
            if let Some(key) = key {
                self.waiting.borrow_mut().entry(key).or_default().push(i);
            }
            Image::default()
        })
    }

    pub fn cover_arrived(&self, key: &str) {
        let rows = self.waiting.borrow_mut().remove(key);
        for i in rows.unwrap_or_default() {
            self.notify.row_changed(i);
        }
    }
}

impl<R: LazyRow> Model for LazyList<R> {
    type Data = Item;

    fn row_count(&self) -> usize {
        self.rows.borrow().len()
    }

    fn row_data(&self, i: usize) -> Option<Item> {
        let row = self.rows.borrow().get(i)?.clone();
        Some(Item { index: i as i32, ..row.item(i, self) })
    }

    fn model_tracker(&self) -> &dyn ModelTracker {
        &self.notify
    }
}
