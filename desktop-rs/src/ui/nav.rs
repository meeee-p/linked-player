//! The open page: which one, the way back, its header, rows and filters.

use super::lazy_list::Cover;
use super::page_row::{self, Context, PageList, Row};
use super::pages::{self, Filters, Page};
use super::{list, now_playing, selection, ss, stats, win, with_ui, Route};
use crate::app;
use crate::model::SongRef;
use crate::store::prefs;
use crate::{player, runtime, youtube, Ui};
use slint::{ComponentHandle, Image, SharedString, Timer, TimerMode};
use std::cell::RefCell;
use std::rc::Rc;
use std::time::Duration;

/// How a page comes in (`Ui.page-motion`).
const FADE: i32 = 0;
const FROM_RIGHT: i32 = 1;
const FROM_LEFT: i32 = 2;

/// A page on the way back, and how it was left.
struct Place {
    route: Route,
    /// How far it was scrolled.
    y: f32,
    /// The text in its own search box.
    filter: String,
}

impl Place {
    fn new(route: Route) -> Place {
        Place { route, y: 0.0, filter: String::new() }
    }
}

struct State {
    /// The open page is the last one; the others are the way back.
    stack: Vec<Place>,
    /// What the open page shows (its rows are in [list]).
    page: Page,
    list: Rc<PageList>,
    filters: Filters,
    /// Album tiles in a row.
    columns: usize,
    /// The sidebar's search box.
    search: String,
    /// The page's big cover, and the key it arrives under, while it loads.
    hero_waiting: Option<(Cover, String)>,
    flash: Timer,
    /// The library the duplicates were last looked for in (`App::library_rev`).
    duplicates_of: Option<u64>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::new(State {
        stack: vec![Place::new(Route::Recent)],
        page: Page::default(),
        list: Rc::default(),
        filters: Filters {
            linked_collapsed: prefs::string("linkedCollapsed").unwrap_or_default().lines().map(str::to_string).collect(),
            ..Default::default()
        },
        columns: 5,
        search: String::new(),
        hero_waiting: None,
        flash: Timer::default(),
        duplicates_of: None,
    });
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with_borrow_mut(f)
}

impl State {
    fn top(&mut self) -> &mut Place {
        self.stack.last_mut().expect("there's always a page")
    }
}

pub fn route() -> Route {
    with(|s| s.top().route.clone())
}

pub fn list_model() -> Rc<PageList> {
    with(|s| s.list.clone())
}

pub fn row(i: i32) -> Option<Row> {
    list_model().row(i)
}

pub fn with_page<R>(f: impl FnOnce(&Page) -> R) -> R {
    with(|s| f(&s.page))
}

/// The page's songs, and the playlist (or Favorite Songs) they're in.
pub fn songs() -> (Vec<SongRef>, Option<String>) {
    with_page(|p| (p.songs.clone(), p.playlist_id.clone()))
}

/// The page's songs with the ones left out offline, for what's about the whole playlist.
pub fn all_songs() -> Vec<SongRef> {
    with_page(|p| p.all_songs.as_ref().unwrap_or(&p.songs).clone())
}

/// Names the open page, for `Player::from_page`.
pub fn key() -> String {
    format!("{:?}", route())
}

// ---------------- Going places ----------------

pub fn open(route: Route) {
    if self::route() == route {
        return;
    }
    // Remember where this page was left, so Back returns there.
    let y = with_ui(|ui| ui.get_page_scroll_y()).unwrap_or(0.0).max(0.0);
    with(|s| {
        s.top().y = y;
        s.stack.push(Place::new(route));
    });
    arrive(FROM_RIGHT);
}

/// A page from the sidebar: there's no way back from it.
pub fn root(route: Route) {
    with(|s| s.stack = vec![Place::new(route)]);
    arrive(FADE);
}

fn back() {
    if with(|s| s.stack.len() > 1 && s.stack.pop().is_some()) {
        arrive(FROM_LEFT);
    }
}

/// Opens an album with one of its songs pointed out.
pub fn open_album_at(album_id: &str, song_id: &str) {
    let route = Route::Album(album_id.to_string());
    if self::route() == route {
        // The open page from the top, as if it was just opened.
        with(|s| *s.top() = Place::new(route));
        arrive(FADE);
    } else {
        open(route);
    }
    point_out(song_id);
}

/// An album was renamed (its tags edited): pages showing it follow it to its new id.
/// They're built again with the library's change.
pub fn follow_album(old: &str, new: &str) {
    let old = Route::Album(old.to_string());
    with(|s| {
        for p in s.stack.iter_mut().filter(|p| p.route == old) {
            p.route = Route::Album(new.to_string());
        }
    });
}

/// Shows the page that's now on top, where it was left (or from its start).
fn arrive(motion: i32) {
    let (y, filter) = with(|s| (s.top().y, s.top().filter.clone()));
    selection::forget();
    with_ui(|ui| {
        ui.set_page_motion(motion);
        ui.set_page_filter(ss(&filter));
        ui.set_flash_row(-1);
        ui.set_page_start_y(y);
        // Until the list scrolls, the page is where it starts (pages that aren't lists stay at 0).
        ui.set_page_scroll_y(y);
        if y > 0.0 {
            ui.set_page_start_total(1.0e9);
        }
        ui.set_page_serial(ui.get_page_serial() + 1);
        ui.set_sticky_letter(SharedString::default());
        ui.set_sticky_push(0.0);
    });
    rebuild();
}

/// Points out song [id] on the page that just opened: scrolls to it and lights its row up for a moment.
fn point_out(id: &str) {
    let id = app::with(|a| a.canonical(id).to_string());
    let Some((i, y, total)) = page_row::place_of(&list_model(), route().has_columns(), &id) else { return };
    with_ui(|ui| {
        ui.set_page_start_total(total);
        ui.set_page_start_y((y - 160.0).max(0.0));
        ui.set_flash_row(i as i32);
    });
    with(|s| {
        s.flash.start(TimerMode::SingleShot, Duration::from_millis(1600), || {
            with_ui(|ui| ui.set_flash_row(-1));
        })
    });
}

// ---------------- Building the page ----------------

/// Builds the open page again: something it shows changed.
pub fn rebuild() {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let route = route();
    ui.set_page_kind(route.page_kind());
    ui.set_page_columns(route.has_columns());
    ui.set_side_key(ss(route.side_key()));
    ui.set_can_back(with(|s| s.stack.len() > 1));
    if route == Route::Duplicates {
        find_duplicates();
    }
    if route == Route::Search && with(|s| s.filters.search_youtube) && youtube::on() {
        youtube::want(&with(|s| s.search.clone()));
    }
    let mut page = if route.is_stats() {
        stats::page(&route)
    } else {
        with(|s| pages::build(&route, &s.filters, s.columns, &s.search, &s.stack[s.stack.len() - 1].filter))
    };
    ui.set_page_filter_shown(!page.filter_hint.is_empty());
    ui.set_page_filter_hint(ss(page.filter_hint));
    set_header(&ui, &page);
    // Selected songs that left the page leave the selection.
    selection::keep(&page.songs);
    let rows = std::mem::take(&mut page.rows);
    with(|s| s.page = page);
    list_model().set(rows, context());
    ui.set_page_rebuilt(ui.get_page_rebuilt() + 1);
    selection::refresh_bar();
    now_playing::refresh_page_shuffle();
}

/// Only what rows need that isn't in them: the playing song, the selection.
pub fn refresh_context() {
    list_model().set_context(context());
    selection::refresh_bar();
}

fn context() -> Context {
    let playing = player::with(|p| p.current().map(|s| s.id.clone()));
    app::with(|a| Context {
        playing: playing.map(|id| a.canonical(&id).to_string()),
        selection: selection::order(),
        playlist_id: with_page(|p| p.playlist_id.clone()),
        local_exists: !a.local_songs.is_empty(),
    })
}

pub fn filters<R>(f: impl FnOnce(&Filters) -> R) -> R {
    with(|s| f(&s.filters))
}

/// Changes a filter, and shows the page with it.
pub fn filter(f: impl FnOnce(&mut Filters)) {
    with(|s| f(&mut s.filters));
    rebuild();
}

fn set_header(ui: &Ui, page: &Page) {
    let h = &page.header;
    ui.set_header_title(ss(&h.title));
    ui.set_header_subtitle(ss(&h.subtitle));
    ui.set_header_actions(list(h.actions.iter().cloned()));
    ui.set_header_play(h.play);
    ui.set_header_play_enabled(!page.songs.is_empty());
    ui.set_hero_subtitle_link(h.subtitle_link);
    ui.set_hero_detail(ss(&h.detail));
    ui.set_hero_missing(ss(&h.missing));
    ui.set_hero_offline(ss(&h.offline.0));
    ui.set_hero_offline_action(ss(h.offline.1));
    ui.set_hero_description(ss(&h.description));
    ui.set_hero_star(h.star_art);
    ui.set_hero_favorite_shown(h.favorite.is_some());
    ui.set_hero_favorite(h.favorite == Some(true));
    set_hero_cover(ui, &h.cover);
}

fn set_hero_cover(ui: &Ui, cover: &Cover) {
    // Still loading: shown when it arrives.
    let (image, key) = match cover.load() {
        Ok(image) => (image, None),
        Err(key) => (Image::default(), key),
    };
    ui.set_hero_image(image);
    with(|s| s.hero_waiting = key.map(|k| (cover.clone(), k)));
}

pub fn cover_arrived(key: &str) {
    list_model().cover_arrived(key);
    if let Some((cover, _)) = with(|s| s.hero_waiting.take_if(|(_, k)| k == key)) {
        with_ui(|ui| set_hero_cover(ui, &cover));
    }
}

/// Duplicates are worked out in the background (they compare the whole library).
fn find_duplicates() {
    let (rev, songs) = app::with(|a| (a.library_rev, a.songs.clone()));
    if with(|s| s.duplicates_of.replace(rev)) == Some(rev) {
        return;
    }
    runtime::bg_then("duplicates", move || pages::find_duplicates(&songs), move |sets| {
        if with(|s| s.duplicates_of) == Some(rev) {
            with(|s| s.filters.duplicates = Some(sets));
            if route() == Route::Duplicates {
                rebuild();
            }
        }
    });
}

// ---------------- Wiring ----------------

fn width_changed(width: f32) {
    // Tiles at least 180 px wide, 18 px apart, 20 px margins.
    let columns = (((width - 40.0 + 18.0) / (180.0 + 18.0)).floor() as usize).max(2);
    if with(|s| std::mem::replace(&mut s.columns, columns)) == columns {
        return;
    }
    with_ui(|ui| ui.set_tile_columns(columns as i32));
    if list_model().rows().iter().any(|r| matches!(r, Row::Tiles(_))) {
        rebuild();
    }
}

pub fn start(ui: &Ui) {
    ui.set_page(list_model().model());
    ui.on_navigate(|key| root(Route::from_key(&key)));
    ui.on_back(back);
    ui.on_page_width_changed(width_changed);
    ui.on_page_top_row(|i| {
        let letter = page_row::letter_at(&list_model(), i.max(0) as usize).unwrap_or_default();
        with_ui(|ui| ui.set_sticky_letter(letter));
    });
    ui.on_search_edited(|text| {
        with(|s| s.search = text.to_string());
        if text.trim().is_empty() {
            return;
        }
        if route() == Route::Search {
            rebuild();
        } else {
            root(Route::Search);
        }
    });
    ui.on_page_filter_edited(|text| {
        with(|s| s.top().filter = text.to_string());
        rebuild();
    });
}
