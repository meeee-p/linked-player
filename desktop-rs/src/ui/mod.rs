//! The window: fills the Slint screens from the app's state and turns clicks into actions.
//!
//! All of it runs on the window's thread. State lives in one `RefCell` ([STATE]); every function
//! here borrows it briefly and never while calling into code that might come back here.

mod dialogs;
pub mod pages;
mod settings;
mod stats;
mod upnext;

use crate::app::{self, AlbumSort, SongSort, FAVORITES};
use crate::model::{format_time, match_key, SongRef};
use crate::player::{self, QueueShuffle, Repeat};
use crate::runtime::{self, changed};
use crate::{artwork, downloads, offline, store};
use crate::{Action, AppWindow, GroupPiece, MenuEntry, SideItem, Theme, Ui};
use pages::{Context, Filters, Page, PageModel, Row};
use slint::{Color, ComponentHandle, Image, Model, ModelRc, SharedString, VecModel};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;

#[derive(Clone, PartialEq, Debug)]
pub enum Route {
    Recent,
    Songs,
    Albums,
    Artists,
    Linked,
    Duplicates,
    Favorites,
    Smart(String),
    Album(String),
    Artist(String),
    Playlist(String),
    Search,
    Stats,
    StatsDetail(String),
    Server,
    Settings,
}

impl Route {
    fn from_key(key: &str) -> Route {
        match key {
            "recent" => Route::Recent,
            "songs" => Route::Songs,
            "albums" => Route::Albums,
            "artists" => Route::Artists,
            "linked" => Route::Linked,
            "duplicates" => Route::Duplicates,
            "favorites" => Route::Favorites,
            "stats" => Route::Stats,
            "server" => Route::Server,
            "settings" => Route::Settings,
            "search" => Route::Search,
            k => {
                if let Some(x) = k.strip_prefix("smart:") {
                    Route::Smart(x.into())
                } else if let Some(x) = k.strip_prefix("playlist:") {
                    Route::Playlist(x.into())
                } else {
                    Route::Recent
                }
            }
        }
    }

    fn side_key(&self) -> String {
        match self {
            Route::Recent => "recent".into(),
            Route::Songs => "songs".into(),
            Route::Albums => "albums".into(),
            Route::Artists => "artists".into(),
            Route::Linked => "linked".into(),
            Route::Duplicates => "duplicates".into(),
            Route::Favorites => "favorites".into(),
            Route::Smart(k) => format!("smart:{k}"),
            Route::Playlist(id) => format!("playlist:{id}"),
            Route::Stats | Route::StatsDetail(_) => "stats".into(),
            Route::Server => "server".into(),
            Route::Settings => "settings".into(),
            _ => String::new(),
        }
    }

    fn page_kind(&self) -> i32 {
        match self {
            Route::Settings => 1,
            Route::Server => 2,
            _ => 0,
        }
    }
}

type Act = Rc<dyn Fn(f32, f32)>;

struct State {
    stack: Vec<Route>,
    /// Where each page below the top one was left (scroll position, search text), for Back.
    places: Vec<(f32, String)>,
    /// Set by Back: the place to open the page at.
    returning: Option<(f32, String)>,
    page: Page,
    model: Rc<PageModel>,
    filters: Filters,
    columns: usize,
    width: f32,
    /// Selected song ids, in the order they were picked (the order they link in).
    selection: Vec<String>,
    anchor: Option<usize>,
    menu: Vec<MenuItem>,
    submenu: Vec<MenuItem>,
    actions: HashMap<String, Act>,
    search: String,
    np_cover_key: Option<String>,
    /// The page's big cover, while it loads.
    hero_waiting: Option<(pages::Cover, String)>,
    /// Which cover the blurred Now Playing backdrop was made from.
    np_backdrop_key: String,
    /// Which cover (and theme) the colors behind the window were made from.
    wash_key: String,
    wash_field: Option<crate::core::glass::Field>,
    /// What the glass panels were last drawn for: width, height, scale, dark, with Now Playing's.
    glass_for: Option<(f32, f32, f32, bool, bool)>,
    wash_fade: bool,
    /// Counts the pictures asked for: one that arrives after a newer was asked for is dropped.
    wash_serial: u32,
    np_field: Option<crate::core::glass::Field>,
    np_serial: u32,
    resized: slint::Timer,
    np_title: String,
    /// What the Now Playing details and group strip were last built for.
    np_detail_key: String,
    /// The playing linked group, for its progress bar: each song's length (ms), the playing
    /// song's place in the group, and each song's place in the queue (-1 when not near).
    np_group_lengths: Vec<i64>,
    np_group_at: usize,
    np_group_queue: Vec<i32>,
    snack_timer: slint::Timer,
    page_rev: u64,
    /// A song to point out on the next page that opens (Now Playing's title, Go to Album).
    flash_song: Option<String>,
    flash_timer: slint::Timer,
    /// The playlist search box's text.
    filter: String,
}

thread_local! {
    static WINDOW: RefCell<Option<slint::Weak<AppWindow>>> = const { RefCell::new(None) };
    static STATE: RefCell<Option<State>> = const { RefCell::new(None) };
}

pub fn win() -> Option<AppWindow> {
    WINDOW.with(|w| w.borrow().as_ref().and_then(|w| w.upgrade()))
}

fn st<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with(|s| f(s.borrow_mut().as_mut().expect("ui state")))
}

pub fn accent_color() -> Color {
    let i = app::with(|a| a.accent);
    Color::from_argb_encoded(app::ACCENTS.get(i).map(|x| x.1).unwrap_or(0xffff3b30))
}

fn ss(x: &str) -> SharedString {
    SharedString::from(x)
}

fn action(id: &str, label: &str, icon: i32, on: bool, drop: bool, enabled: bool) -> Action {
    Action { id: ss(id), label: ss(label), icon, on, drop, enabled }
}

// ---------------- Start ----------------

pub fn start(w: &AppWindow) {
    WINDOW.with(|x| *x.borrow_mut() = Some(w.as_weak()));
    let model = PageModel::new();
    w.global::<Ui>().set_page(ModelRc::from(model.clone() as Rc<dyn Model<Data = crate::Item>>));
    let collapsed = store::prefs::string("linkedCollapsed").unwrap_or_default();
    STATE.with(|s| {
        *s.borrow_mut() = Some(State {
            stack: vec![Route::Recent],
            places: Vec::new(),
            returning: None,
            page: Page::default(),
            model,
            filters: Filters { linked_collapsed: collapsed.split('\n').filter(|x| !x.is_empty()).map(str::to_string).collect(), ..Default::default() },
            columns: 5,
            width: 0.0,
            selection: Vec::new(),
            anchor: None,
            menu: Vec::new(),
            submenu: Vec::new(),
            actions: HashMap::new(),
            search: String::new(),
            np_cover_key: None,
            np_backdrop_key: String::new(),
            wash_key: String::new(),
            wash_field: None,
            glass_for: None,
            wash_fade: false,
            wash_serial: 0,
            np_field: None,
            np_serial: 0,
            resized: slint::Timer::default(),
            np_detail_key: String::new(),
            np_group_lengths: Vec::new(),
            np_group_at: 0,
            np_group_queue: Vec::new(),
            hero_waiting: None,
            np_title: String::new(),
            snack_timer: slint::Timer::default(),
            page_rev: 0,
            flash_song: None,
            flash_timer: slint::Timer::default(),
            filter: String::new(),
        })
    });
    upnext::start(w);
    artwork::add_listener(|key| {
        let m = st(|s| s.model.clone());
        m.cover_arrived(key);
        upnext::cover_arrived(key);
        stats::cover_arrived(key);
        dialogs::cover_arrived(key);
        let hero = st(|s| s.hero_waiting.clone());
        if let (Some((cover, k)), Some(w)) = (hero, win()) {
            if k == key {
                set_hero_cover(&w.global::<Ui>(), Some(&cover));
            }
        }
        let np = st(|s| s.np_cover_key.clone());
        if np.as_deref().is_some_and(|k| key.starts_with(&format!("{k}@"))) {
            refresh_player();
        }
    });
    wire(w);
    settings::start(w);
    dialogs::start(w);
    stats::start(w);
    runtime::set_refresher(refresh);
    w.global::<Ui>().set_upnext_open(store::prefs::bool("showUpNext", false));
    apply_theme();
    refresh(changed::ALL);
    dialogs::crash_report();
}

/// Theme and accent color.
fn apply_theme() {
    let Some(w) = win() else { return };
    let mode = app::with(|a| a.theme);
    let m = match mode {
        app::ThemeMode::System => 0,
        app::ThemeMode::Light => 1,
        app::ThemeMode::Dark => 2,
    };
    w.set_theme_mode(m);
    look(&w);
}

/// The colors that depend on the window being dark or light: the accent, made readable, and the
/// playing song's colors behind it all. Called again when Windows switches between the two.
fn look(w: &AppWindow) {
    use crate::core::glass;
    let theme = w.global::<Theme>();
    let dark = theme.get_dark();
    let accent = accent();
    let color = |rgb: u32| Color::from_argb_encoded(0xFF00_0000 | rgb);
    theme.set_accent_raw(color(accent));
    theme.set_accent_on_dark(color(glass::accent_text(accent, true)));
    theme.set_accent(color(glass::accent_text(accent, dark)));
    theme.set_accent_fill(color(glass::accent_fill(accent)));
    let on = crate::win32::transparency();
    theme.set_glass(on);
    if !on {
        st(|x| x.wash_key.clear());
        w.global::<Ui>().set_wash_on(false);
        crate::win32::frame(w, dark, None);
        return;
    }
    paint_glass(w);
    let song = player::with(|p| p.current().cloned());
    refresh_wash(w, song.as_ref());
}

/// The colors behind the window follow the playing song. Made again only for another cover, theme or
/// accent (a cover without colors, or no cover at all, takes the accent's).
fn refresh_wash(w: &AppWindow, song: Option<&SongRef>) {
    let dark = w.global::<Theme>().get_dark();
    if !w.global::<Theme>().get_glass() {
        return;
    }
    let accent = accent();
    let look = format!("|{dark}|{accent}");
    let none = format!("none{look}");
    let mut key = song.map(|s| format!("{}{look}", artwork::key_of(s, 200))).unwrap_or(none.clone());
    if st(|x| x.wash_key == key) {
        return;
    }
    let mut colors = Vec::new();
    if let Some(s) = song {
        match artwork::cover(s, 200) {
            Some(img) => colors = cover_palette(&img),
            // Still loading: the last colors stay until it arrives, which refreshes the player
            // (unless they're the other theme's or accent's).
            None if !artwork::is_missing(s, 200) && st(|x| x.wash_key.ends_with(&look)) => return,
            None => key = none,
        }
    }
    if st(|x| x.wash_key == key) {
        return;
    }
    let field = crate::core::glass::Field::pools(&colors, accent, dark);
    // The thin line Windows draws around the window takes the color along its top edge.
    crate::win32::frame(w, dark, Some(field.top()));
    st(|x| {
        x.wash_key = key;
        x.wash_field = Some(field);
    });
    paint_wash(true);
}

/// The window's size in screen pixels, for a picture that covers it. On a very large screen a little
/// smaller, to stay light (13 MB): there the dots are too fine to see.
fn picture_size(w: &AppWindow) -> Option<(usize, usize)> {
    let size = w.window().size();
    let (x, y) = (size.width as f64, size.height as f64);
    let fit = (4_200_000.0 / (x * y).max(1.0)).sqrt().min(1.0);
    (x >= 1.0 && y >= 1.0).then_some(((x * fit).ceil() as usize, (y * fit).ceil() as usize))
}

/// Draws [field] to cover the window, away from the window's thread, and hands the picture to [done].
fn paint(field: crate::core::glass::Field, (width, height): (usize, usize), done: impl FnOnce(&AppWindow, Image) + Send + 'static) {
    runtime::bg("colors", move || {
        let mut buffer = slint::SharedPixelBuffer::<slint::Rgb8Pixel>::new(width as u32, height as u32);
        field.draw(width, height, buffer.make_mut_bytes());
        runtime::ui(move || {
            if let Some(w) = win() {
                done(&w, Image::from_rgb8(buffer));
            }
        });
    });
}

/// Draws the colors behind the window; [fade] = over the last ones (another song), else in their
/// place (the window's size changed).
fn paint_wash(fade: bool) {
    let Some(w) = win() else { return };
    let Some(size) = picture_size(&w) else { return };
    let Some((field, serial, fade)) = st(|x| {
        x.wash_serial += 1;
        // A resize while a new song's colors are being drawn: those still fade in.
        x.wash_fade |= fade;
        x.wash_field.clone().map(|f| (f, x.wash_serial, x.wash_fade))
    }) else {
        return;
    };
    paint(field, size, move |w, image| {
        if st(|x| x.wash_serial != serial) || !w.global::<Theme>().get_glass() {
            return;
        }
        st(|x| x.wash_fade = false);
        let ui = w.global::<Ui>();
        let into_b = if ui.get_wash_on() && fade { !ui.get_wash_b_shown() } else { ui.get_wash_b_shown() };
        if into_b {
            ui.set_wash_b(image);
        } else {
            ui.set_wash_a(image);
        }
        ui.set_wash_b_shown(into_b);
        ui.set_wash_on(true);
        // Once it has faded in, the last one's memory is given back.
        slint::Timer::single_shot(std::time::Duration::from_millis(700), move || {
            let Some(w) = win() else { return };
            if st(|x| x.wash_serial == serial) {
                let ui = w.global::<Ui>();
                if ui.get_wash_b_shown() {
                    ui.set_wash_a(Image::default());
                } else {
                    ui.set_wash_b(Image::default());
                }
            }
        });
    });
}

/// Now Playing's background, from [field] or the last one (after a resize).
fn paint_backdrop(field: Option<crate::core::glass::Field>) {
    let Some(w) = win() else { return };
    let Some(size) = picture_size(&w) else { return };
    let Some((field, serial)) = st(|x| {
        x.np_serial += 1;
        x.np_field = field.or(x.np_field.take());
        x.np_field.clone().map(|f| (f, x.np_serial))
    }) else {
        return;
    };
    paint(field, size, move |w, image| {
        if st(|x| x.np_serial == serial) {
            w.global::<Ui>().set_np_backdrop(image);
        }
    });
}

/// The window's glass panels, drawn to fit it.
fn paint_glass(w: &AppWindow) {
    use crate::core::glass;
    let ui = w.global::<Ui>();
    let theme = w.global::<Theme>();
    let (width, height) = (ui.get_window_w() as f64, ui.get_window_h() as f64);
    if !theme.get_glass() || width < 1.0 || height < 1.0 {
        return;
    }
    let (dark, scale) = (theme.get_dark(), w.window().scale_factor() as f64);
    // A resize says so twice (width and height), and any setting comes by here.
    let now = Some((ui.get_window_w(), ui.get_window_h(), scale as f32, dark, ui.get_nowplaying_open()));
    if st(|x| std::mem::replace(&mut x.glass_for, now)) == now {
        return;
    }
    let panel = |width: f64, height: f64, radius: f64, dark: bool| {
        let dots = |v: f64| ((v + 2.0 * glass::MARGIN) * scale).round().max(1.0) as usize;
        let (x, y) = (dots(width), dots(height));
        let rgba = glass::panel(x, y, radius, scale, dark);
        Image::from_rgba8(slint::SharedPixelBuffer::clone_from_slice(&rgba, x as u32, y as u32))
    };
    // As laid out in app.slint: the title bar on top, 10 px around and between them, 8 px under the player bar.
    let height = height - crate::core::title_bar::HEIGHT;
    let (side, next) = (ui.get_sidebar_w() as f64, ui.get_upnext_w() as f64);
    ui.set_glass_sidebar(panel(side, height - 10.0, 18.0, dark));
    ui.set_glass_bar(panel(width - side - 30.0, 76.0, 38.0, dark));
    ui.set_glass_upnext(panel(next, height - 94.0, 18.0, dark));
    if ui.get_nowplaying_open() {
        ui.set_glass_queue(panel(380.0, height - 96.0, 24.0, true));
    }
}

/// The window (or its screen's scale) changed size: the glass fits at once, the colors behind it a
/// moment after the last change.
fn window_sized() {
    let Some(w) = win() else { return };
    paint_glass(&w);
    st(|x| {
        x.resized.start(slint::TimerMode::SingleShot, std::time::Duration::from_millis(100), || {
            paint_wash(false);
            paint_backdrop(None);
        })
    });
}

// ---------------- Refresh ----------------

fn refresh(what: u32) {
    let Some(w) = win() else { return };
    if what & changed::SETTINGS != 0 {
        apply_theme();
    }
    if what & (changed::LIBRARY | changed::STATE | changed::DOWNLOADS | changed::SETTINGS | changed::SERVER | changed::SCAN) != 0 {
        refresh_sidebar(&w);
    }
    // While a song is being dragged, its list isn't rebuilt under it (rows would shift and the
    // drop land on the wrong song): that waits for the drop.
    let dragging = |list: &str| {
        let ui = w.global::<Ui>();
        ui.get_drag_from() >= 0 && ui.get_drag_list() == list
    };
    if what & (changed::LIBRARY | changed::STATE | changed::DOWNLOADS | changed::SETTINGS | changed::SERVER) != 0 {
        if dragging("page") {
            hold_rebuild(true, false);
        } else {
            rebuild_page(false);
        }
    } else if what & changed::PLAYBACK != 0 {
        refresh_context();
    }
    if what & (changed::PLAYBACK | changed::STATE | changed::SETTINGS) != 0 {
        refresh_player();
    } else if what & changed::POSITION != 0 {
        refresh_position();
    }
    if what & (changed::QUEUE | changed::PLAYBACK | changed::STATE | changed::LIBRARY | changed::ART_COLORS | changed::SETTINGS) != 0
        && dragging("queue")
    {
        HELD.with(|h| h.borrow_mut().1 = true);
    } else {
        if what & (changed::QUEUE | changed::PLAYBACK | changed::STATE | changed::LIBRARY) != 0 {
            upnext::refresh(false);
        }
        if what & (changed::ART_COLORS | changed::SETTINGS) != 0 {
            upnext::recolor();
        }
    }
    if what & changed::ART_COLORS != 0 {
        if let Some(s) = player::with(|p| p.current().cloned()) {
            np_details(&w.global::<Ui>(), &s);
        }
        // A link bar's cover color came in: the Linked page shows it in its headings, every other
        // page in its rows.
        if st(|s| matches!(s.stack.last(), Some(Route::Linked))) {
            rebuild_page(false);
        } else {
            st(|s| s.model.clone()).redraw();
        }
    }
    if what & changed::SNACK != 0 {
        show_snack(&w);
    }
    settings::refresh(&w, what);
    stats::refresh(what);
}

fn refresh_sidebar(w: &AppWindow) {
    let ui = w.global::<Ui>();
    let (lists, scan, scanning) = app::with(|a| {
        let lists: Vec<SideItem> = a.sorted_playlists().iter().map(|p| SideItem { id: ss(&p.id), title: ss(&p.name), star: p.favorite }).collect();
        (lists, settings::scan_text(a), a.local_scanning)
    });
    ui.set_side_playlists(ModelRc::new(VecModel::from(lists)));
    ui.set_scan_text(if scanning { ss(&scan) } else { SharedString::default() });
    let (text, can_off) = if offline::unreachable() {
        ("Offline: server not reachable", false)
    } else if offline::manual() {
        ("Offline mode", true)
    } else {
        ("", false)
    };
    ui.set_offline_text(ss(text));
    ui.set_offline_can_turn_off(can_off);
}

fn context() -> Context {
    let (playlist_id, selection) = st(|s| {
        (s.page.playlist_id.clone(), s.selection.iter().enumerate().map(|(i, id)| (id.clone(), i)).collect::<HashMap<_, _>>())
    });
    Context { playing: pages::playing_id(), selection, playlist_id, local_exists: app::with(|a| !a.local_songs.is_empty()) }
}

fn refresh_context() {
    let ctx = context();
    let m = st(|s| s.model.clone());
    m.set_context(ctx);
    refresh_selection_bar();
}

/// Builds the current page again. [fresh]: a new page (back to the top, selection cleared).
fn rebuild_page(fresh: bool) {
    let Some(w) = win() else { return };
    let route = st(|s| s.stack.last().cloned().unwrap_or(Route::Recent));
    let ui = w.global::<Ui>();
    ui.set_page_kind(route.page_kind());
    ui.set_page_columns(matches!(route, Route::Playlist(_) | Route::Favorites));
    ui.set_side_key(ss(&route.side_key()));
    ui.set_can_back(st(|s| s.stack.len() > 1));
    if fresh {
        // Back: the page opens where it was left, with its search text; anything else starts at the top.
        let (start_y, filter) = st(|s| s.returning.take()).unwrap_or_default();
        st(|s| {
            s.selection.clear();
            s.anchor = None;
            s.filter = filter.clone();
        });
        ui.set_page_filter(SharedString::from(filter.as_str()));
        ui.set_flash_row(-1);
        ui.set_page_start_y(start_y);
        // Until the list scrolls, the page is where it starts (pages that aren't lists stay at 0).
        ui.set_page_scroll_y(start_y);
        if start_y > 0.0 {
            ui.set_page_start_total(1.0e9);
        }
        ui.set_page_serial(ui.get_page_serial() + 1);
        ui.set_sticky_letter(SharedString::default());
        ui.set_sticky_push(0.0);
    }
    match route {
        Route::Settings | Route::Server => {
            st(|s| s.page = Page::default());
            refresh_selection_bar();
            return;
        }
        Route::Stats | Route::StatsDetail(_) => {
            let page = stats::page(&route);
            let model = st(|s| s.model.clone());
            st(|s| s.page = Page { header: page.header.clone(), ..Default::default() });
            set_header(&ui, &page.header, true);
            let ctx = context();
            model.set(page.rows, ctx);
            refresh_selection_bar();
            return;
        }
        Route::Duplicates => ensure_duplicates(),
        _ => {}
    }
    let (columns, search, filter) = st(|s| (s.columns, s.search.clone(), s.filter.clone()));
    let mut filters = st(|s| std::mem::take(&mut s.filters));
    let page = pages::build(&route, &mut filters, columns, &search, &filter);
    ui.set_page_filter_shown(matches!(route, Route::Playlist(_) | Route::Favorites | Route::Linked));
    ui.set_page_filter_hint(SharedString::from(if matches!(route, Route::Linked) { "Search groups and songs" } else { "Search this playlist" }));
    st(|s| s.filters = filters);
    set_header(&ui, &page.header, page.songs.is_empty());
    // Selected songs that left the page leave the selection.
    let ids: HashSet<String> = page.songs.iter().map(|s| s.id.clone()).collect();
    let rows = page.rows.clone();
    let model = st(|s| {
        s.selection.retain(|id| ids.contains(id));
        s.page = Page { rows: Vec::new(), ..page };
        s.page_rev += 1;
        s.model.clone()
    });
    let ctx = context();
    model.set(rows, ctx);
    refresh_selection_bar();
    refresh_hero_shuffle(&ui);
    if let Some(id) = st(|s| s.flash_song.take()) {
        flash(&ui, &model, &id);
    }
}

/// Points out song [id] on the page that just opened: scrolls to it and lights its row up for a
/// moment (Now Playing's title, Go to Album).
fn flash(ui: &Ui, model: &PageModel, id: &str) {
    let canonical = app::with(|a| a.canonical(id).to_string());
    // Where the row is, from the row heights in rows.slint (the album header is about 260 px).
    let mut y = 0.0f32;
    let mut at = None;
    for i in 0..model.len() {
        let h = match model.row(i) {
            Some(Row::Song { song, track, sub, .. }) => {
                if song.id == id || song.id == canonical {
                    at = Some((i, y));
                }
                if track && sub.is_empty() {
                    44.0
                } else {
                    54.0
                }
            }
            Some(Row::Plain { kind: pages::kind::HERO, .. }) => 260.0,
            Some(Row::Plain { kind: pages::kind::HEADER, .. }) => 90.0,
            _ => 48.0,
        };
        y += h;
    }
    let Some((i, row_y)) = at else { return };
    ui.set_page_start_total(y);
    ui.set_page_start_y((row_y - 160.0).max(0.0));
    ui.set_flash_row(i as i32);
    let weak = win().map(|w| w.as_weak());
    st(|s| {
        s.flash_timer.start(slint::TimerMode::SingleShot, std::time::Duration::from_millis(1600), move || {
            if let Some(w) = weak.as_ref().and_then(|w| w.upgrade()) {
                w.global::<Ui>().set_flash_row(-1);
            }
        })
    });
}

/// Opens an album with one of its songs pointed out.
pub fn open_album_at(album_id: &str, song_id: &str) {
    st(|s| s.flash_song = Some(song_id.to_string()));
    let same = st(|s| s.stack.last() == Some(&Route::Album(album_id.to_string())));
    if same {
        // Already there: build it again so the song is pointed out.
        set_motion(0);
        rebuild_page(true);
    } else {
        open(Route::Album(album_id.to_string()));
    }
    st(|s| s.flash_song = None);
}

/// How the next page comes in: 0 fades (sidebar), 1 slides in from the right (a page opened
/// from this one), 2 slides in from the left (Back).
fn set_motion(m: i32) {
    if let Some(w) = win() {
        w.global::<Ui>().set_page_motion(m);
    }
}

fn set_header(ui: &Ui, h: &pages::Header, songs_empty: bool) {
    ui.set_header_title(ss(&h.title));
    ui.set_header_subtitle(ss(&h.subtitle));
    ui.set_header_play(h.play);
    ui.set_header_play_enabled(!songs_empty);
    let actions: Vec<Action> = h.actions.iter().map(|(id, label, icon, on, drop, en)| action(id, label, *icon, *on, *drop, *en)).collect();
    ui.set_header_actions(ModelRc::new(VecModel::from(actions.clone())));
    ui.set_hero_actions(ModelRc::new(VecModel::from(actions)));
    ui.set_hero_title(ss(&h.title));
    ui.set_hero_subtitle(ss(&h.subtitle));
    ui.set_hero_subtitle_link(h.hero_subtitle_link);
    ui.set_hero_detail(ss(&h.hero_detail));
    ui.set_hero_missing(ss(&h.hero_missing));
    ui.set_hero_description(ss(&h.hero_description));
    ui.set_hero_art(h.hero_art);
    ui.set_hero_favorite_shown(h.hero_favorite.is_some() && h.hero_art == 0 && !matches!(h.hero_cover, None));
    ui.set_hero_favorite(h.hero_favorite.unwrap_or(false));
    set_hero_cover(ui, h.hero_cover.as_ref());
}

fn set_hero_cover(ui: &Ui, cover: Option<&pages::Cover>) {
    let (img, key) = match cover {
        Some(c) => pages::image_of(c),
        None => (None, None),
    };
    // Still loading: shown when it arrives (see the artwork listener).
    let waiting = match (&img, key, cover) {
        (None, Some(k), Some(c)) => Some((c.clone(), k)),
        _ => None,
    };
    st(|s| s.hero_waiting = waiting);
    ui.set_hero_has_image(img.is_some());
    ui.set_hero_image(img.unwrap_or_default());
}

/// Duplicates are worked out in the background (they compare the whole library).
fn ensure_duplicates() {
    let rev = app::with(|a| a.library_rev);
    let busy = st(|s| {
        let fresh = s.filters.duplicates.is_some() && s.filters.duplicates_rev == rev;
        let busy = s.filters.duplicates_busy;
        if !fresh && !busy {
            s.filters.duplicates_busy = true;
        }
        fresh || busy
    });
    if busy {
        return;
    }
    let songs = app::with(|a| a.songs.clone());
    runtime::bg_then(
        "duplicates",
        move || pages::find_duplicates(&songs),
        move |groups| {
            st(|s| {
                s.filters.duplicates = Some(groups);
                s.filters.duplicates_rev = rev;
                s.filters.duplicates_busy = false;
            });
            if st(|s| s.stack.last() == Some(&Route::Duplicates)) {
                rebuild_page(false);
            }
        },
    );
}

// ---------------- Navigation ----------------

pub fn open(r: Route) {
    let same = st(|s| s.stack.last() == Some(&r));
    if !same {
        // Remember where this page was left, so Back returns there.
        let y = win().map(|w| w.global::<Ui>().get_page_scroll_y()).unwrap_or(0.0);
        st(|s| {
            let depth = s.stack.len().saturating_sub(1);
            s.places.truncate(depth);
            s.places.push((y.max(0.0), s.filter.clone()));
            s.stack.push(r)
        });
        set_motion(1);
        rebuild_page(true);
    }
}

/// An album was renamed (its tags edited): pages showing it follow it to its new id.
pub fn follow_album(old: &str, new: &str) {
    if old == new {
        return;
    }
    let changed = st(|s| {
        let mut changed = false;
        for r in s.stack.iter_mut() {
            if *r == Route::Album(old.to_string()) {
                *r = Route::Album(new.to_string());
                changed = true;
            }
        }
        changed
    });
    if changed {
        rebuild_page(false);
    }
}

pub fn root(r: Route) {
    set_motion(0);
    st(|s| {
        s.stack.clear();
        s.places.clear();
        s.stack.push(r);
    });
    rebuild_page(true);
}

fn back() {
    let moved = st(|s| {
        if s.stack.len() > 1 {
            s.stack.pop();
            s.places.truncate(s.stack.len());
            s.returning = s.places.pop();
            true
        } else {
            false
        }
    });
    if moved {
        set_motion(2);
        rebuild_page(true);
    }
}

fn page_width_changed(width: f32) {
    // Tiles at least 180 px wide (as the Kotlin app), 18 px apart, 20 px margins.
    let columns = (((width - 40.0 + 18.0) / (180.0 + 18.0)).floor() as usize).max(2);
    let changed = st(|s| {
        s.width = width;
        let c = s.columns != columns;
        s.columns = columns;
        c
    });
    if changed {
        if let Some(w) = win() {
            w.global::<Ui>().set_tile_columns(columns as i32);
        }
        let has_tiles = st(|s| (0..s.model.len()).any(|i| matches!(s.model.row(i), Some(Row::Tiles(_)))));
        if has_tiles {
            rebuild_page(false);
        }
    }
}

// ---------------- The player ----------------

/// Twice a second while playing: only the bar and the times, nothing that touches covers.
fn refresh_position() {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let (position, duration, buffered, streaming) = player::with(|p| (p.position, p.duration, p.buffered, p.source == player::Source::Streaming));
    let dur = duration.max(1.0);
    ui.set_np_position((position / dur) as f32);
    ui.set_np_loaded(if streaming { (buffered / dur) as f32 } else { 0.0 });
    ui.set_np_elapsed(ss(&format_time(position)));
    ui.set_np_remaining(ss(&format!("-{}", format_time((duration - position).max(0.0)))));
    refresh_group_bar(&ui, position, duration);
}

/// The linked group's progress bar: each song's piece (its length and how full it is) and the
/// group's time played and left. Numbers: `core::linked::group_*` (`GroupProgress` on the phones).
fn refresh_group_bar(ui: &Ui, position: f64, duration: f64) {
    let (mut lengths, at) = st(|x| (x.np_group_lengths.clone(), x.np_group_at));
    if lengths.len() < 2 {
        ui.set_np_group_pieces(ModelRc::default());
        return;
    }
    if duration > 0.0 && at < lengths.len() {
        lengths[at] = (duration * 1000.0) as i64;
    }
    let fraction = crate::core::linked::group_fraction(&lengths, at, (position * 1000.0) as i64);
    group_bar_at(ui, &lengths, fraction);
}

fn group_bar_at(ui: &Ui, lengths: &[i64], fraction: f64) {
    let total = crate::core::linked::group_total(lengths);
    let played = (fraction * total as f64) as i64;
    let mut before = 0i64;
    let pieces: Vec<GroupPiece> = lengths
        .iter()
        .map(|l| {
            let len = (*l).max(0);
            let fill = if len > 0 { ((played - before) as f64 / len as f64).clamp(0.0, 1.0) } else { 0.0 };
            before += len;
            GroupPiece { len: if total > 0 { len as f32 / total as f32 } else { 1.0 }, fill: fill as f32 }
        })
        .collect();
    ui.set_np_group_pieces(ModelRc::new(VecModel::from(pieces)));
    ui.set_np_group_elapsed(ss(&format_time(played as f64 / 1000.0)));
    ui.set_np_group_left(ss(&format!("-{}", format_time((total - played).max(0) as f64 / 1000.0))));
}

fn refresh_player() {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    struct P {
        song: Option<SongRef>,
        from: Option<SongRef>,
        playing: bool,
        position: f64,
        duration: f64,
        buffered: f64,
        streaming: bool,
        source: &'static str,
        quality: Option<crate::model::StreamQuality>,
        volume: f64,
        bit_perfect: bool,
        shuffle: QueueShuffle,
        repeat: Repeat,
        available: bool,
    }
    let p = player::with(|p| P {
        song: p.current().cloned(),
        from: p.playing_from.clone(),
        playing: p.playing,
        position: p.position,
        duration: p.duration,
        buffered: p.buffered,
        streaming: p.source == player::Source::Streaming,
        source: p.source.label(),
        quality: p.stream_quality,
        volume: p.volume,
        bit_perfect: p.bit_perfect,
        shuffle: p.shuffle,
        repeat: p.repeat,
        available: p.available,
    });
    ui.set_player_available(p.available);
    ui.set_np_playing(p.playing);
    refresh_hero_shuffle(&ui);
    ui.set_np_shuffle(match p.shuffle {
        QueueShuffle::Off => 0,
        QueueShuffle::Shuffle => 1,
        QueueShuffle::Smart => 2,
    });
    ui.set_np_repeat(match p.repeat {
        Repeat::Off => 0,
        Repeat::All => 1,
        Repeat::One => 2,
    });
    ui.set_np_volume((p.volume / 100.0) as f32);
    ui.set_np_bit_perfect(p.bit_perfect);
    ui.set_np_tools_on(player::with(|p| p.any_tool_on()));
    let title = player::title();
    if st(|x| x.np_title != title) {
        w.set_window_title(ss(&title));
        st(|x| x.np_title = title);
    }
    let dur = p.duration.max(1.0);
    ui.set_np_position((p.position / dur) as f32);
    ui.set_np_loaded(if p.streaming { (p.buffered / dur) as f32 } else { 0.0 });
    ui.set_np_elapsed(ss(&format_time(p.position)));
    ui.set_np_remaining(ss(&format!("-{}", format_time((p.duration - p.position).max(0.0)))));
    refresh_wash(&w, p.song.as_ref());
    let Some(s) = p.song else {
        st(|x| x.np_group_lengths.clear());
        ui.set_np_group_pieces(ModelRc::default());
        ui.set_np_has(false);
        ui.set_np_has_image(false);
        ui.set_np_has_large(false);
        return;
    };
    ui.set_np_has(true);
    ui.set_np_title(ss(&s.title));
    ui.set_np_artist(ss(&s.artist));
    ui.set_np_album_line(ss(&format!("{} — {}", s.artist, s.album)));
    ui.set_np_favorite(app::with(|a| a.is_favorite(&s.id)));
    st(|x| x.np_cover_key = Some(artwork::key_of(&s, 200).trim_end_matches("@200").to_string()));
    let small = artwork::cover(&s, 200);
    ui.set_np_has_image(small.is_some());
    ui.set_np_image(small.unwrap_or_default());
    let large = if ui.get_nowplaying_open() { artwork::cover(&s, 1000) } else { None };
    if let Some(img) = &large {
        // Blurring copies the whole cover, so only when the cover changes.
        let key = format!("{}|{}", artwork::key_of(&s, 1000), accent());
        if st(|x| x.np_backdrop_key != key) {
            paint_backdrop(cover_colors(img));
            st(|x| x.np_backdrop_key = key);
        }
    }
    ui.set_np_has_large(large.is_some());
    ui.set_np_large(large.unwrap_or_default());
    // The quality pill: "FLAC · 24/96", colored by quality.
    let from = p.from.unwrap_or_else(|| s.clone());
    let (text, color) = quality_pill(&from, p.quality);
    ui.set_np_quality(ss(&text));
    ui.set_np_quality_color(color);
    ui.set_np_source(ss(&format!("{}{}", p.source, if p.bit_perfect { " · Bit-perfect" } else { "" })));
    np_details(&ui, &s);
    refresh_group_bar(&ui, p.position, p.duration);
}

/// Now Playing's details: where the music plays from, this song's plays, and its linked group
/// (each song, the playing one lit). Built again only when the song, queue or plays change.
fn np_details(ui: &Ui, s: &SongRef) {
    let (pid, rev, queue_ids, index) = player::with(|p| (p.playlist_id.clone(), p.queue_rev, p.queue.iter().map(|x| x.id.clone()).collect::<Vec<_>>(), p.index));
    let plays = app::with(|a| a.state.plays.len());
    let gid = pid_for_groups(pid.as_deref());
    // The group's color can come in later (from its cover), or be changed.
    let color = app::with(|a| a.group(&s.id, gid.as_deref()).map(|g| pages::group_color(a, g)));
    let key = format!("{}|{rev}|{plays}|{index}|{}|{color:?}", s.id, app::with(|a| a.library_rev));
    if st(|x| x.np_detail_key == key) {
        return;
    }
    st(|x| x.np_detail_key = key);
    let from = pid.as_deref().and_then(|id| if id == FAVORITES { Some("Favorite Songs".to_string()) } else { app::with(|a| a.playlist(id).map(|p| p.name.clone())) });
    ui.set_np_from(ss(&from.unwrap_or_default()));
    let n = app::with(|a| a.play_count(s));
    ui.set_np_plays(ss(&match n {
        0 => "1st play".to_string(),
        1 => "Played once".to_string(),
        n => format!("Played {n} times"),
    }));
    let group = app::with(|a| {
        a.group(&s.id, gid.as_deref()).filter(|g| g.song_ids.len() > 1).map(|g| {
            let titles: Vec<String> = g.song_ids.iter().map(|id| a.song(id).map(|x| x.title.clone()).unwrap_or_else(|| "Missing song".into())).collect();
            let refs: Vec<&str> = titles.iter().map(|t| t.as_str()).collect();
            let name = crate::core::linked::shown_name(g.name.as_deref(), &refs);
            (g.song_ids.clone(), titles, pages::group_color(a, g), name)
        })
    });
    match group {
        Some((ids, titles, color, name)) => {
            let canonical = app::with(|a| a.canonical(&s.id).to_string());
            let at = ids.iter().position(|id| *id == s.id || *id == canonical).map(|i| i as i32).unwrap_or(-1);
            // The progress bar covers only the group's songs queued together around this one,
            // in the group's order (`queue_run`), so it matches what will actually play.
            let (queue_canon, lengths_of): (Vec<String>, Vec<i64>) = app::with(|a| {
                queue_ids
                    .iter()
                    .map(|q| {
                        let id = if ids.contains(q) { q.clone() } else { a.canonical(q).to_string() };
                        (id, a.song(q).map(|x| (x.duration * 1000.0) as i64).unwrap_or(0))
                    })
                    .unzip()
            });
            // Where each of the group's songs is in the queue (near the playing one), to jump to it.
            let near = |id: &String| -> i32 {
                let lo = index.saturating_sub(ids.len());
                (lo..(index + ids.len() + 1).min(queue_canon.len())).find(|i| queue_canon[*i] == *id).map(|i| i as i32).unwrap_or(-1)
            };
            let items: Vec<MenuEntry> = ids
                .iter()
                .zip(&titles)
                .map(|(id, t)| MenuEntry { label: ss(t), icon: near(id), action: SharedString::default(), checked: false, sub: false })
                .collect();
            match crate::core::linked::queue_run(&queue_canon, index, &ids) {
                Some((from, to)) => st(|x| {
                    x.np_group_lengths = lengths_of[from..=to].to_vec();
                    x.np_group_at = index - from;
                    x.np_group_queue = (from..=to).map(|i| i as i32).collect();
                }),
                None => st(|x| x.np_group_lengths.clear()),
            }
            ui.set_np_group_name(ss(&name));
            ui.set_np_group(ModelRc::new(VecModel::from(items)));
            ui.set_np_group_at(at);
            ui.set_np_group_color(color);
            ui.set_np_group_lit(Color::from_argb_encoded(0xFF00_0000 | crate::core::glass::accent_fill(color.as_argb_encoded() & 0xFFFFFF)));
        }
        None => {
            st(|x| x.np_group_lengths.clear());
            ui.set_np_group(ModelRc::default());
            ui.set_np_group_at(-1);
        }
    }
}

pub fn quality_pill(from: &crate::model::Song, quality: Option<crate::model::StreamQuality>) -> (String, Color) {
    use crate::model::StreamQuality;
    let mut text = crate::core::audio_format::codec(&from.suffix, from.bit_depth, from.bit_rate);
    let converted = quality.is_some_and(|q| q != StreamQuality::Original);
    if converted {
        text = format!("MP3 · {}", quality.unwrap().kbps());
    } else if from.bit_depth > 0 && from.sample_rate > 0 {
        let khz = from.sample_rate as f64 / 1000.0;
        let khz = if khz.fract() == 0.0 { format!("{}", khz as i64) } else { format!("{khz}") };
        text += &format!(" · {}/{}", from.bit_depth, khz);
    } else if from.bit_rate > 0 {
        text += &format!(" · {}", from.bit_rate);
    }
    let color = if converted {
        0xff34c759
    } else if app::App::is_lossless(from) {
        0xffffcc00
    } else if (1..=159).contains(&from.bit_rate) {
        0xffff3b30
    } else if (160..=255).contains(&from.bit_rate) {
        0xffff9500
    } else {
        0xff34c759
    };
    (text, Color::from_argb_encoded(color))
}

/// The accent color, 0xRRGGBB.
fn accent() -> u32 {
    app::with(|a| app::ACCENTS.get(a.accent).map_or(0xFF3B30, |x| x.1)) & 0xFF_FFFF
}

/// A cover's strongest colors (`glass::palette`).
fn cover_palette(img: &Image) -> Vec<(f64, f64)> {
    let Some(px) = img.to_rgba8() else { return Vec::new() };
    crate::core::glass::palette(px.as_slice().iter().map(|p| (p.r as u32) << 16 | (p.g as u32) << 8 | p.b as u32))
}

/// A cover blurred until only its colors are left, for Now Playing's background.
fn cover_colors(img: &Image) -> Option<crate::core::glass::Field> {
    use image::imageops::{self, FilterType};
    let px = img.to_rgba8()?;
    let buf = image::RgbaImage::from_raw(px.width(), px.height(), px.as_bytes().to_vec())?;
    let rgb = |img: &image::RgbaImage| -> Vec<u32> { img.pixels().map(|p| (p.0[0] as u32) << 16 | (p.0[1] as u32) << 8 | p.0[2] as u32).collect() };
    // The strongest colors come from this same picture: the small cover may not be loaded yet.
    let small = imageops::resize(&buf, 200, 200, FilterType::Triangle);
    let palette = crate::core::glass::palette(rgb(&small).into_iter());
    let colors = rgb(&imageops::fast_blur(&imageops::resize(&small, 48, 48, FilterType::Triangle), 4.0));
    Some(crate::core::glass::Field::from_cover(&colors, 48, &palette, accent()))
}

fn show_snack(w: &AppWindow) {
    let Some(text) = runtime::take_snack() else { return };
    let ui = w.global::<Ui>();
    ui.set_snack(ss(&text));
    ui.set_snack_shown(true);
    let weak = w.as_weak();
    st(|s| {
        s.snack_timer.start(slint::TimerMode::SingleShot, std::time::Duration::from_millis(2500), move || {
            if let Some(w) = weak.upgrade() {
                w.global::<Ui>().set_snack_shown(false);
            }
        })
    });
}

// ---------------- Menus ----------------

#[derive(Clone)]
pub struct MenuItem {
    label: String,
    checked: bool,
    run: Rc<dyn Fn()>,
    /// A submenu, shown beside this item when the mouse rests on it.
    sub: Vec<MenuItem>,
    /// The icon, when the label doesn't pick one.
    icon: i32,
}

pub fn item(label: impl Into<String>, run: impl Fn() + 'static) -> MenuItem {
    MenuItem { label: label.into(), checked: false, run: Rc::new(run), sub: Vec::new(), icon: 0 }
}

pub fn checked(label: impl Into<String>, on: bool, run: impl Fn() + 'static) -> MenuItem {
    MenuItem { label: label.into(), checked: on, run: Rc::new(run), sub: Vec::new(), icon: 0 }
}

/// An item that opens [sub] beside the menu.
pub fn submenu(label: impl Into<String>, on: bool, sub: Vec<MenuItem>) -> MenuItem {
    MenuItem { label: label.into(), checked: on, run: Rc::new(|| {}), sub, icon: 0 }
}

fn entries(items: &[MenuItem]) -> Vec<MenuEntry> {
    items
        .iter()
        .map(|m| MenuEntry {
            label: ss(&m.label),
            icon: if m.icon > 0 { m.icon } else { menu_icon(&m.label) },
            action: SharedString::default(),
            checked: m.checked,
            sub: !m.sub.is_empty(),
        })
        .collect()
}

/// The icon beside a menu item, picked by its wording so every menu matches.
fn menu_icon(label: &str) -> i32 {
    match label {
        l if l.starts_with("Remove") && l.ends_with("from Playlist") => 1,
        l if l.starts_with("Add") && l.contains("Playlist") => 2,
        "Link" | "Link in Playlist" => 15,
        "Play Next" | "Play from Here" => 3,
        "Add to Queue" | "Add Just This Song to Queue" => 4,
        l if l.starts_with("Favorite") => 5,
        l if l.starts_with("Unfavorite") => 6,
        "Start Radio" => 7,
        l if l.starts_with("Remove Download") => 9,
        l if l.starts_with("Download") => 8,
        "Go to Album" => 10,
        "Go to Artist" => 11,
        l if l.starts_with("Sleep") || l.contains("Sleep Timer") => 12,
        l if l.contains("A–B") || l.contains("Loop") => 13,
        l if l.starts_with("Shuffle") || l.starts_with("Smart Shuffle") => 20,
        _ => 0,
    }
}

pub fn open_menu(x: f32, y: f32, items: Vec<MenuItem>) {
    let Some(w) = win() else { return };
    if items.is_empty() {
        return;
    }
    let list = entries(&items);
    st(|s| {
        s.menu = items;
        s.submenu.clear();
    });
    let ui = w.global::<Ui>();
    ui.set_submenu_of(-1);
    ui.set_menu_entries(ModelRc::new(VecModel::from(list)));
    ui.set_menu_x(x);
    ui.set_menu_y(y);
    ui.set_menu_open(true);
}

fn menu_picked(i: usize) {
    let picked = st(|s| s.menu.get(i).cloned());
    if picked.as_ref().is_some_and(|m| !m.sub.is_empty()) {
        // A submenu's item: clicking shows the submenu (as resting the mouse on it does).
        menu_hover(i as i32);
        return;
    }
    close_menu();
    if let Some(m) = picked {
        (m.run)();
    }
}

fn submenu_picked(i: usize) {
    let picked = st(|s| s.submenu.get(i).cloned());
    close_menu();
    if let Some(m) = picked {
        (m.run)();
    }
}

fn close_menu() {
    st(|s| {
        s.menu.clear();
        s.submenu.clear();
    });
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        ui.set_menu_open(false);
        ui.set_submenu_of(-1);
    }
}

/// The mouse rests on item [i]: its submenu opens (any other closes).
fn menu_hover(i: i32) {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    if ui.get_submenu_of() == i {
        return;
    }
    let sub = st(|s| s.menu.get(i.max(0) as usize).map(|m| m.sub.clone()).unwrap_or_default());
    if sub.is_empty() || i < 0 {
        st(|s| s.submenu.clear());
        ui.set_submenu_of(-1);
        return;
    }
    ui.set_submenu_entries(ModelRc::new(VecModel::from(entries(&sub))));
    st(|s| s.submenu = sub);
    ui.set_submenu_of(i);
}

fn pid_for_groups(pid: Option<&str>) -> Option<String> {
    pid.filter(|p| *p != FAVORITES).map(str::to_string)
}

/// A song's menu: the same everywhere (and as on the phones).
pub fn song_menu(s: SongRef, playlist_id: Option<String>, on_album_page: bool) -> Vec<MenuItem> {
    let mut m = Vec::new();
    let gid = pid_for_groups(playlist_id.as_deref());
    if let Some(pid) = playlist_id.clone().filter(|p| p != FAVORITES) {
        let id = s.id.clone();
        m.push(item("Remove from Playlist", move || app::with_mut(|a| a.remove_from_playlist(&pid, &HashSet::from([id.clone()])))));
    }
    let label = if playlist_id.is_none() || playlist_id.as_deref() == Some(FAVORITES) { "Add to Playlist…" } else { "Add to Another Playlist…" };
    let x = s.clone();
    m.push(item(label, move || dialogs::add_to_playlist(vec![x.clone()])));
    let (x, g) = (s.clone(), gid.clone());
    m.push(item("Play Next", move || player::play_next(app::with(|a| a.with_group(&x, g.as_deref())))));
    let (x, g) = (s.clone(), gid.clone());
    m.push(item("Add to Queue", move || player::add_to_queue(app::with(|a| a.with_group(&x, g.as_deref())))));
    if app::with(|a| a.group(&s.id, gid.as_deref()).is_some()) {
        // A linked song can also be queued on its own.
        let x = s.clone();
        m.push(item("Add Just This Song to Queue", move || player::add_to_queue(vec![x.clone()])));
    }
    let fav = app::with(|a| a.is_favorite(&s.id));
    let x = s.clone();
    m.push(item(if fav { "Unfavorite" } else { "Favorite" }, move || app::with_mut(|a| a.toggle_favorite(&x))));
    let x = s.clone();
    m.push(item("Start Radio", move || downloads::radio(x.clone())));
    let (server, has_copy) = app::with(|a| (a.server_song(&s), a.server_copy_of_local.contains_key(&s.id)));
    if !s.is_local() || has_copy {
        let downloaded = server.as_ref().is_some_and(|x| downloads::is_downloaded(&x.id));
        let x = s.clone();
        if downloaded {
            m.push(item("Remove Download", move || downloads::remove(&[x.clone()])));
        } else if !s.is_local() {
            m.push(item("Download", move || downloads::download(&[x.clone()])));
        }
    }
    if !on_album_page {
        let (id, song) = (s.album_id.clone(), s.id.clone());
        m.push(item("Go to Album", move || open_album_at(&id, &song)));
    }
    let name = s.library_artist().to_string();
    m.push(item("Go to Artist", move || open(Route::Artist(name.clone()))));
    if s.is_local() {
        // Songs on this PC: their tags are written into the files.
        let x = s.clone();
        let mut e = item("Edit Info…", move || dialogs::edit_info(vec![x.clone()]));
        e.icon = 18;
        m.push(e);
    }
    m
}

/// The menu for a whole list (album, playlist, artist).
pub fn list_menu(songs: Vec<SongRef>, except_playlist: Option<String>) -> Vec<MenuItem> {
    let mut m = Vec::new();
    let _ = except_playlist;
    let x = songs.clone();
    m.push(item("Add to Playlist…", move || dialogs::add_to_playlist(x.clone())));
    let x = songs.clone();
    m.push(item("Play Next", move || player::play_next(x.clone())));
    let x = songs.clone();
    m.push(item("Add to Queue", move || player::add_to_queue(x.clone())));
    if !songs.is_empty() {
        let seed = songs[rand::random_range(0..songs.len())].clone();
        m.push(item("Start Radio", move || downloads::radio(seed.clone())));
    }
    if songs.iter().any(|s| !s.is_local()) {
        let x = songs.clone();
        m.push(item("Download", move || downloads::download(&x)));
    }
    m
}

/// Sleep timer and A–B loop, in the player's menu.
fn player_tools() -> Vec<MenuItem> {
    let mut m = Vec::new();
    let (on, loop_a, loop_b) = player::with(|p| (p.sleep_on(), p.loop_a, p.loop_b));
    let group: Option<Vec<String>> = player::with(|p| p.current().cloned().map(|s| (s, p.playlist_id.clone())))
        .and_then(|(s, pid)| app::with(|a| a.group(&s.id, pid_for_groups(pid.as_deref()).as_deref()).map(|g| g.song_ids.clone())))
        .filter(|g| g.len() > 1);
    let mut sleep = Vec::new();
    for minutes in [15i64, 30, 45, 60, 90] {
        let label = match minutes {
            60 => "1 Hour".to_string(),
            90 => "1½ Hours".to_string(),
            n => format!("{n} Minutes"),
        };
        let mut x = item(label, move || {
            player::sleep(minutes);
            runtime::snack(match minutes {
                60 => "Music will stop in 1 hour".to_string(),
                90 => "Music will stop in 1½ hours".to_string(),
                n => format!("Music will stop in {n} minutes"),
            });
        });
        x.icon = 12;
        sleep.push(x);
    }
    let mut x = item("End of Song", || {
        player::sleep_at_end_of_song();
        runtime::snack("Music will stop after this song");
    });
    x.icon = 12;
    x.checked = player::with(|p| p.sleep_at_end_of_song);
    sleep.push(x);
    if let Some(g) = group {
        // A linked song: stop when its group is over.
        let mut x = item("End of Linked Group", move || {
            player::sleep_at_end_of_group(g.clone());
            runtime::snack("Music will stop after this linked group");
        });
        x.icon = 15;
        x.checked = player::with(|p| p.sleep_at_end_of_group.is_some());
        sleep.push(x);
    }
    if on {
        let mut x = item("Turn Off", || {
            player::cancel_sleep();
            runtime::snack("Sleep timer off");
        });
        x.icon = 24;
        sleep.push(x);
    }
    m.push(submenu(sleep_label(), false, sleep));
    let label = match (loop_a, loop_b) {
        (None, _) => "Loop from Here (A–B)",
        (Some(_), None) => "End Loop Here",
        _ => "Turn Off Loop",
    };
    m.push(item(label, player::set_loop_point));
    if loop_a.is_some() && loop_b.is_none() {
        m.push(item("Cancel Loop", player::clear_loop));
    }
    m
}

/// "Sleep Timer", with the time left while one is set.
fn sleep_label() -> String {
    let (at, song, group) = player::with(|p| (p.sleep_time(), p.sleep_at_end_of_song, p.sleep_at_end_of_group.is_some()));
    if let Some(at) = at {
        let mins = ((at - crate::model::now_ms()).max(0) + 59_999) / 60_000;
        format!("Sleep Timer · {mins} min left")
    } else if song {
        "Sleep Timer · End of Song".into()
    } else if group {
        "Sleep Timer · End of Group".into()
    } else {
        "Sleep Timer".into()
    }
}

/// One button, three steps: Shuffle, then Smart Shuffle, then off.
fn cycle_shuffle() {
    let (next, text) = match player::with(|p| p.shuffle) {
        QueueShuffle::Off => (QueueShuffle::Shuffle, "Shuffle on"),
        QueueShuffle::Shuffle => (QueueShuffle::Smart, "Smart shuffle on: artists spread out, favoring songs not heard lately"),
        QueueShuffle::Smart => (QueueShuffle::Off, "Shuffle off"),
    };
    player::change_shuffle(next);
    runtime::snack(text);
}

/// Names the open page, for `Player::from_page`.
fn page_key() -> String {
    st(|s| format!("{:?}", s.stack.last()))
}

/// Notes that the queue just started came from the open page.
fn mark_page_playing() {
    player::mark_from(page_key());
}

/// The shuffle of the queue when it came from the open page (0 off, 1 Shuffle, 2 Smart), else None.
fn hero_shuffle_mode() -> Option<i32> {
    let key = page_key();
    let pid = st(|s| s.page.playlist_id.clone());
    player::with(|p| {
        // A queue put back at start has no page, but still knows its playlist.
        let ours = match &p.from_page {
            Some(from) => *from == key,
            None => pid.is_some() && p.playlist_id == pid,
        };
        (ours && !p.queue.is_empty()).then_some(match p.shuffle {
            QueueShuffle::Off => 0,
            QueueShuffle::Shuffle => 1,
            QueueShuffle::Smart => 2,
        })
    })
}

/// The page's round Shuffle button: grey when its songs aren't shuffling, accent when they are.
fn refresh_hero_shuffle(ui: &Ui) {
    ui.set_hero_shuffle(hero_shuffle_mode().unwrap_or(0));
}

fn shuffle_menu(x: f32, y: f32) {
    let (songs, pid) = st(|s| (s.page.songs.clone(), s.page.playlist_id.clone()));
    let p2 = pid.clone();
    let s2 = songs.clone();
    open_menu(
        x,
        y,
        vec![
            item("Shuffle", move || {
                player::shuffle_play(songs.clone(), Some(false), pid.clone());
                mark_page_playing();
            }),
            item("Smart Shuffle (artists spread out)", move || {
                player::shuffle_play(s2.clone(), Some(true), p2.clone());
                mark_page_playing();
            }),
        ],
    );
}

// ---------------- Rows ----------------

fn row(i: i32) -> Option<Row> {
    st(|s| s.model.row(i.max(0) as usize))
}

fn row_pressed(i: i32, _ctrl: bool, shift: bool) {
    let Some(Row::Song { song, pos, .. }) = row(i) else { return };
    if !st(|s| s.page.selectable) {
        return;
    }
    // Like the phones' selection mode: each click adds a song (in the order they should play,
    // which is the order they link in) or takes it out. Shift+click adds everything between.
    st(|s| {
        if shift && s.anchor.is_some() {
            let a = s.anchor.unwrap();
            let (lo, hi) = if a <= pos { (a, pos) } else { (pos, a) };
            for k in lo..=hi {
                if let Some(x) = s.page.songs.get(k) {
                    if !s.selection.contains(&x.id) {
                        s.selection.push(x.id.clone());
                    }
                }
            }
        } else if let Some(at) = s.selection.iter().position(|x| *x == song.id) {
            s.selection.remove(at);
        } else {
            s.selection.push(song.id.clone());
            s.anchor = Some(pos);
        }
    });
    refresh_context();
}

fn row_activated(i: i32) {
    let Some(r) = row(i) else { return };
    match r {
        Row::Song { pos, song, .. } => {
            st(|s| {
                s.selection.clear();
                s.anchor = None;
            });
            let (songs, pid, single) = st(|s| (s.page.songs.clone(), s.page.playlist_id.clone(), s.stack.last() == Some(&Route::Duplicates)));
            if single {
                player::play(vec![song], 0, None);
            } else {
                player::play(songs, pos, pid);
                mark_page_playing();
            }
            refresh_context();
        }
        Row::Artist(a) => open(Route::Artist(a.name.clone())),
        Row::Link { open: r, .. } => open(r),
        Row::Heading { key, .. } => {
            let text = st(|s| {
                let c = &mut s.filters.linked_collapsed;
                if !c.remove(&key) {
                    c.insert(key);
                }
                c.iter().cloned().collect::<Vec<_>>().join("\n")
            });
            store::prefs::set_string("linkedCollapsed", Some(&text));
            rebuild_page(false);
        }
        Row::GroupSong { i, songs, playlist, .. } => player::play(songs, i, playlist),
        Row::Plain { kind: pages::kind::ADD_MUSIC, .. } => {
            if let Some(pid) = st(|s| s.page.playlist_id.clone()) {
                dialogs::add_music(pid);
            }
        }
        Row::StatEntry { open: r, .. } => open(Route::StatsDetail(r)),
        Row::PlayRow { song: Some(s), .. } => player::play(vec![s], 0, None),
        _ => {}
    }
}

/// A playlist row's artist or album was clicked: open it (the album with the song pointed out).
fn row_go(i: i32, what: &str) {
    let Some(Row::Song { song, .. }) = row(i) else { return };
    if what == "album" {
        open_album_at(&song.album_id, &song.id);
        return;
    }
    // The artist as shown, when the library has a page for it; else the album's artist.
    let k = match_key(&song.artist);
    let name = if app::with(|a| a.artists.iter().any(|x| match_key(&x.name) == k)) { song.artist.clone() } else { song.library_artist().to_string() };
    open(Route::Artist(name));
}

fn row_menu(i: i32, x: f32, y: f32) {
    let Some(r) = row(i) else { return };
    let items = match r {
        // Right-clicking one of several selected songs: the menu is for all of them.
        Row::Song { song, .. } if st(|s| s.selection.len() > 1 && s.selection.contains(&song.id)) => selection_menu(),
        Row::Song { song, track, pos, .. } => {
            let pid = st(|s| s.page.playlist_id.clone());
            let mut m = song_menu(song.clone(), pid.clone(), track);
            // Clicking a linked song plays its group from the top; this starts right at this song.
            let gid = pid_for_groups(pid.as_deref());
            let mid_group = app::with(|a| a.group(&song.id, gid.as_deref()).is_some_and(|g| g.song_ids.first() != Some(&song.id)));
            if mid_group && st(|s| s.stack.last() != Some(&Route::Duplicates)) {
                let at = usize::from(m.first().is_some_and(|x| x.label == "Remove from Playlist"));
                m.insert(at, item("Play from Here", move || {
                    let songs = st(|s| s.page.songs.clone());
                    player::play_from(songs, pos, pid.clone(), false);
                    mark_page_playing();
                    refresh_context();
                }));
            }
            m
        }
        Row::Artist(a) => {
            let mut m = list_menu(a.songs.clone(), None);
            let fav = app::with(|x| x.is_favorite_artist(&a.name));
            let name = a.name.clone();
            m.push(item(if fav { "Unfavorite Artist" } else { "Favorite Artist" }, move || app::with_mut(|x| x.toggle_favorite_artist(&name))));
            m
        }
        Row::Link { songs, open: Route::Album(id), .. } => album_menu(songs, id),
        Row::Link { songs, .. } => list_menu(songs, None),
        Row::PlayRow { song: Some(s), .. } => song_menu(s, None, false),
        _ => return,
    };
    open_menu(x, y, items);
}

fn album_menu(songs: Vec<SongRef>, id: String) -> Vec<MenuItem> {
    let mut m = list_menu(songs.clone(), None);
    let fav = app::with(|a| a.is_favorite_album(&id));
    m.push(item(if fav { "Unfavorite Album" } else { "Favorite Album" }, move || app::with_mut(|a| a.toggle_favorite_album(&id))));
    if !songs.is_empty() && songs.iter().all(|s| s.is_local()) {
        let mut e = item("Edit Album Info…", move || dialogs::edit_info(songs.clone()));
        e.icon = 18;
        m.push(e);
    }
    m
}

fn row_button(i: i32, what: &str, x: f32, y: f32) {
    let Some(r) = row(i) else { return };
    match (r, what) {
        (Row::GroupTop { group, playlist, .. }, "color") => dialogs::group_color(group, playlist),
        (Row::GroupTop { group, playlist, .. }, "rename") => dialogs::rename_group(group, playlist),
        (Row::GroupTop { group, playlist, .. }, "unlink") => app::with_mut(|a| a.unlink(&group, playlist.as_deref())),
        (Row::GroupSong { group, playlist, i, .. }, "up") if i > 0 => app::with_mut(|a| a.move_in_group(&group, i, i - 1, playlist.as_deref())),
        (Row::GroupSong { group, playlist, i, n, .. }, "down") if i + 1 < n => app::with_mut(|a| a.move_in_group(&group, i, i + 1, playlist.as_deref())),
        (Row::Entity { .. }, "open") => stats::open_entity(),
        _ => {
            let _ = (x, y);
        }
    }
}

/// After a drag: the rebuilds held back while it was on (page, Up Next).
/// Asks [drag_ended] to rebuild the page and/or Up Next.
pub fn hold_rebuild(page: bool, up: bool) {
    HELD.with(|h| {
        let mut h = h.borrow_mut();
        h.0 |= page;
        h.1 |= up;
    });
}

pub fn drag_ended() {
    let (page, up) = HELD.with(|h| std::mem::take(&mut *h.borrow_mut()));
    if page {
        rebuild_page(false);
    }
    if up {
        upnext::rebuild();
    }
}

thread_local! {
    static HELD: RefCell<(bool, bool)> = const { RefCell::new((false, false)) };
    // The block being dragged in a playlist: the lengths of the blocks below it and above it,
    // nearest first (see `linked::drag_rows`).
    static DRAG: RefCell<(Vec<usize>, Vec<usize>)> = RefCell::new((Vec::new(), Vec::new()));
}

/// The playlist's song ids and a way to find each song's linked group, while it can be reordered.
fn reorder_list() -> Option<(String, Vec<String>, Option<String>)> {
    let (songs, pid, reorder) = st(|s| (s.page.songs.clone(), s.page.playlist_id.clone(), s.page.reorder));
    let pid = pid.filter(|_| reorder)?;
    let ids = songs.iter().map(|s| s.id.clone()).collect();
    let gid = pid_for_groups(Some(&pid));
    Some((pid, ids, gid))
}

/// The linked blocks of [ids] (a song on its own is a block of one).
fn blocks_of(ids: &[String], gid: Option<&str>) -> Vec<std::ops::RangeInclusive<usize>> {
    app::with(|a| {
        let group_of = |id: &str| a.group(id, gid).map(|g| g.id.clone());
        crate::core::linked::blocks(ids, &group_of)
    })
}

/// A drag starts on row [i]: remembers the blocks around it and answers how many rows go along.
fn drag_block(i: i32) -> i32 {
    let none = || {
        DRAG.with(|d| *d.borrow_mut() = (Vec::new(), Vec::new()));
        1
    };
    let Some(Row::Song { song, .. }) = row(i) else { return none() };
    let Some((_, ids, gid)) = reorder_list() else { return none() };
    let Some(pos) = ids.iter().position(|x| *x == song.id) else { return none() };
    let blocks = blocks_of(&ids, gid.as_deref());
    let Some(k) = blocks.iter().position(|b| b.contains(&pos)) else { return none() };
    let len = |b: &std::ops::RangeInclusive<usize>| b.end() - b.start() + 1;
    let after = blocks[k + 1..].iter().map(len).collect();
    let before = blocks[..k].iter().rev().map(len).collect();
    DRAG.with(|d| *d.borrow_mut() = (after, before));
    len(&blocks[k]) as i32
}

fn drag_snap(rows: f32) -> i32 {
    DRAG.with(|d| {
        let d = d.borrow();
        crate::core::linked::drag_rows(&d.0, &d.1, rows)
    })
}

/// Row [i]'s block was dropped [delta] rows away (whole blocks, from `drag_snap`).
fn row_moved(i: i32, delta: i32) {
    // The new order is drawn in the same moment the drag lets go (the .slint side clears the drag
    // after this returns), so the old order never flashes up in between.
    if delta != 0 && move_row(i, delta) {
        hold_rebuild(true, false);
    }
    drag_ended();
}

/// Moves the song at row [i] (and its linked block) [delta] rows; true if the order changed.
fn move_row(i: i32, delta: i32) -> bool {
    let Some(Row::Song { song, .. }) = row(i) else { return false };
    let Some((pid, ids, gid)) = reorder_list() else { return false };
    let Some(from) = ids.iter().position(|x| *x == song.id) else { return false };
    let Some(own) = blocks_of(&ids, gid.as_deref()).into_iter().find(|b| b.contains(&from)) else { return false };
    // The last row passed going down, the first going up: its block is the one to move past.
    let to = if delta > 0 { *own.end() as i64 + delta as i64 } else { *own.start() as i64 + delta as i64 };
    let target = ids[to.clamp(0, ids.len() as i64 - 1) as usize].clone();
    let order = app::with(|a| {
        let group_of = |id: &str| a.group(id, gid.as_deref()).map(|g| g.id.clone());
        crate::core::linked::move_block(&ids, &song.id, &target, &group_of)
    });
    if order == ids {
        return false;
    }
    app::with_mut(|a| a.set_list_order(&pid, order));
    true
}

fn tile_clicked(i: i32, t: i32) {
    let Some(tile) = row(i).and_then(|r| pages::tile_at(&r, t as usize)) else { return };
    open(tile.open);
}

fn tile_menu(i: i32, t: i32, x: f32, y: f32) {
    let Some(tile) = row(i).and_then(|r| pages::tile_at(&r, t as usize)) else { return };
    let items = match tile.album_id {
        Some(id) => album_menu(tile.songs, id),
        None => list_menu(tile.songs, None),
    };
    open_menu(x, y, items);
}

// ---------------- Header actions ----------------

fn header_action(id: &str, x: f32, y: f32) {
    if let Some(f) = st(|s| s.actions.get(id).cloned()) {
        f(x, y);
        return;
    }
    let route = st(|s| s.stack.last().cloned().unwrap_or(Route::Recent));
    match id {
        "sort" => open_menu(
            x,
            y,
            pages::song_sorts()
                .into_iter()
                .map(|o: SongSort| {
                    let on = app::with(|a| a.song_sort == o);
                    checked(o.label(), on, move || app::with_mut(|a| a.change_song_sort(o)))
                })
                .collect(),
        ),
        "albumsort" => open_menu(
            x,
            y,
            pages::album_sorts()
                .into_iter()
                .map(|o: AlbumSort| {
                    let on = app::with(|a| a.album_sort == o);
                    checked(o.label(), on, move || app::with_mut(|a| a.change_album_sort(o)))
                })
                .collect(),
        ),
        "favorites" => {
            st(|s| s.filters.songs_favorites = !s.filters.songs_favorites);
            rebuild_page(false);
        }
        "albumfavorites" => {
            st(|s| s.filters.albums_favorites = !s.filters.albums_favorites);
            rebuild_page(false);
        }
        "artistfavorites" => {
            st(|s| s.filters.artists_favorites = !s.filters.artists_favorites);
            rebuild_page(false);
        }
        "artist" => {
            if st(|s| s.filters.songs_artist.take().is_some()) {
                rebuild_page(false);
            } else {
                dialogs::pick_artist();
            }
        }
        "where" => {
            let current = st(|s| s.filters.songs_where);
            open_menu(
                x,
                y,
                pages::WHERE
                    .iter()
                    .enumerate()
                    .map(|(i, label)| {
                        checked(*label, i == current, move || {
                            st(|s| s.filters.songs_where = i);
                            rebuild_page(false);
                        })
                    })
                    .collect(),
            )
        }
        "more" => {
            let (songs, pid) = st(|s| (s.page.songs.clone(), s.page.playlist_id.clone()));
            let mut m = list_menu(songs.clone(), pid);
            if matches!(route, Route::Album(_)) && !songs.is_empty() && songs.iter().all(|s| s.is_local()) {
                let mut e = item("Edit Album Info…", move || dialogs::edit_info(songs.clone()));
                e.icon = 18;
                m.push(e);
            }
            if let Route::Playlist(id) = route {
                let id2 = id.clone();
                m.push(item("Edit Playlist…", move || dialogs::edit_playlist(id2.clone())));
                let mut d = item("Delete Playlist…", move || dialogs::delete_playlist(id.clone()));
                d.icon = 19;
                m.push(d);
            }
            open_menu(x, y, m);
        }
        "download" => {
            let songs = st(|s| s.page.songs.clone());
            downloads::download(&songs);
        }
        "edit" => {
            if let Route::Playlist(id) = route {
                dialogs::edit_playlist(id);
            }
        }
        "delete" => {
            if let Route::Playlist(id) = route {
                dialogs::delete_playlist(id);
            }
        }
        // Selection bar
        "sel-link" => selection_link(),
        "sel-next" => {
            let picked = selected_songs();
            let pid = st(|s| s.page.playlist_id.clone());
            clear_selection();
            player::play_next(app::with(|a| a.with_groups(&picked, pid_for_groups(pid.as_deref()).as_deref())));
        }
        "sel-add" => {
            let picked = selected_songs();
            clear_selection();
            dialogs::add_to_playlist(picked);
        }
        "sel-fav" => {
            let picked = selected_songs();
            clear_selection();
            app::with_mut(|a| a.set_favorite(&picked, true));
        }
        "sel-remove" => {
            let picked: HashSet<String> = selected_songs().iter().map(|s| s.id.clone()).collect();
            let pid = st(|s| s.page.playlist_id.clone());
            clear_selection();
            if let Some(pid) = pid.filter(|p| p != FAVORITES) {
                app::with_mut(|a| a.remove_from_playlist(&pid, &picked));
            }
        }
        other => {
            settings::action(other, x, y);
        }
    }
}

fn hero_favorite() {
    let route = st(|s| s.stack.last().cloned());
    match route {
        Some(Route::Album(id)) => app::with_mut(|a| a.toggle_favorite_album(&id)),
        Some(Route::Artist(name)) => app::with_mut(|a| a.toggle_favorite_artist(&name)),
        Some(Route::Playlist(id)) => app::with_mut(|a| a.toggle_favorite_playlist(&id)),
        _ => {}
    }
}

// ---------------- Selection ----------------

fn selected_songs() -> Vec<SongRef> {
    st(|s| {
        let by_id: HashMap<&str, &SongRef> = s.page.songs.iter().map(|x| (x.id.as_str(), x)).collect();
        s.selection.iter().filter_map(|id| by_id.get(id.as_str()).map(|x| (*x).clone())).collect()
    })
}

fn clear_selection() {
    st(|s| {
        s.selection.clear();
        s.anchor = None;
    });
    refresh_context();
}

fn selection_link() {
    let picked: Vec<String> = selected_songs().iter().map(|s| s.id.clone()).collect();
    let pid = st(|s| s.page.playlist_id.clone());
    clear_selection();
    app::with_mut(|a| a.link(&picked, pid_for_groups(pid.as_deref()).as_deref()));
}

fn refresh_selection_bar() {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let n = st(|s| s.selection.len());
    ui.set_selection_count(n as i32);
    if n == 0 {
        return;
    }
    let pid = st(|s| s.page.playlist_id.clone());
    let in_playlist = pid.as_deref().is_some_and(|p| p != FAVORITES);
    ui.set_selection_title(ss(&format!("{} selected", if n == 1 { "1 song".to_string() } else { format!("{n} songs") })));
    ui.set_selection_note(ss(if n < 2 { "Click more songs, in the order they should play, to link them." } else { "They'll link in the order you picked them." }));
    let mut actions = vec![
        action("sel-link", if in_playlist { "Link in Playlist" } else { "Link" }, 15, false, false, n >= 2),
        action("sel-next", "Play Next", 3, false, false, true),
        action("sel-add", "Add to Playlist…", 2, false, false, true),
        action("sel-fav", "Favorite", 5, false, false, true),
    ];
    if in_playlist {
        actions.push(action("sel-remove", "Remove", 1, false, false, true));
    }
    ui.set_selection_actions(ModelRc::new(VecModel::from(actions)));
}

/// The selection bar's actions as a right-click menu, for a selected song.
fn selection_menu() -> Vec<MenuItem> {
    let n = st(|s| s.selection.len());
    let in_playlist = st(|s| s.page.playlist_id.as_deref().is_some_and(|p| p != FAVORITES));
    let mut m = vec![
        item(format!("Add {n} Songs to Playlist…"), || header_action("sel-add", 0.0, 0.0)),
        item("Play Next", || header_action("sel-next", 0.0, 0.0)),
        item("Favorite", || header_action("sel-fav", 0.0, 0.0)),
        item(if in_playlist { "Link in Playlist" } else { "Link" }, || header_action("sel-link", 0.0, 0.0)),
    ];
    if in_playlist {
        m.insert(0, item(format!("Remove {n} Songs from Playlist"), || header_action("sel-remove", 0.0, 0.0)));
    }
    m
}

// ---------------- Keys ----------------

fn key(text: &str, ctrl: bool, _shift: bool) -> bool {
    let Some(w) = win() else { return false };
    let ui = w.global::<Ui>();
    match text {
        " " if !ctrl => {
            player::toggle();
            true
        }
        "f" | "F" if ctrl => {
            ui.set_search_focus_serial(ui.get_search_focus_serial() + 1);
            true
        }
        "\u{1b}" => {
            if ui.get_menu_open() {
                ui.set_menu_open(false);
            } else if ui.get_nowplaying_open() {
                ui.set_nowplaying_open(false);
            } else if st(|s| !s.selection.is_empty()) {
                clear_selection();
            } else {
                return false;
            }
            true
        }
        _ => false,
    }
}

// ---------------- Wiring ----------------

fn wire(w: &AppWindow) {
    let ui = w.global::<Ui>();
    ui.on_dark_changed(|| {
        if let Some(w) = win() {
            look(&w);
        }
    });
    ui.on_window_sized(window_sized);
    ui.on_title_button(|b| {
        if let Some(w) = win() {
            crate::win32::title_button(&w, b);
        }
    });
    ui.on_navigate(|key| {
        let r = Route::from_key(&key);
        root(r);
    });
    ui.on_back(back);
    ui.on_search_edited(|t| {
        st(|s| s.search = t.to_string());
        if t.trim().is_empty() {
            return;
        }
        let on_search = st(|s| s.stack.last() == Some(&Route::Search));
        if on_search {
            rebuild_page(false);
        } else {
            root(Route::Search);
        }
    });
    ui.on_search_cleared(|| {
        st(|s| s.search.clear());
        root(Route::Recent);
    });
    ui.on_page_width_changed(page_width_changed);
    ui.on_page_top_row(|i| {
        let letter = st(|s| s.model.letter_at(i.max(0) as usize)).unwrap_or_default();
        if let Some(w) = win() {
            let ui = w.global::<Ui>();
            if ui.get_sticky_letter().as_str() != letter {
                ui.set_sticky_letter(ss(&letter));
            }
        }
    });
    ui.on_turn_off_offline(|| offline::change_manual(false));
    ui.on_new_playlist(dialogs::new_playlist);
    ui.on_hero_subtitle_clicked(|| {
        if let Some(Route::Album(id)) = st(|s| s.stack.last().cloned()) {
            if let Some(artist) = app::with(|a| a.albums_by_id.get(&id).map(|al| al.artist.clone())) {
                open(Route::Artist(artist));
            }
        }
    });
    ui.on_hero_favorite_clicked(hero_favorite);
    ui.on_play_all(|| {
        let (songs, pid) = st(|s| (s.page.songs.clone(), s.page.playlist_id.clone()));
        player::play(songs, 0, pid);
        mark_page_playing();
    });
    // The round Shuffle button works like the player's: Shuffle, Smart Shuffle, off. When this
    // page isn't what's playing, the first click starts it shuffled.
    ui.on_shuffle_all(|| {
        if hero_shuffle_mode().is_some() {
            cycle_shuffle();
        } else {
            let (songs, pid) = st(|s| (s.page.songs.clone(), s.page.playlist_id.clone()));
            player::shuffle_play(songs, Some(false), pid);
            mark_page_playing();
        }
    });
    ui.on_shuffle_options(shuffle_menu);
    ui.on_action(|id, x, y| header_action(&id, x, y));
    ui.on_row_pressed(row_pressed);
    ui.on_row_activated(row_activated);
    ui.on_row_menu(row_menu);
    ui.on_row_go(|i, what| row_go(i, &what));
    ui.on_np_group_jump(|i| {
        if i >= 0 {
            player::jump_to_index(i as usize);
        }
    });
    // Dragging the group bar: show where it would land, then go there on release.
    ui.on_np_group_drag(|f| {
        let Some(w) = win() else { return };
        let lengths = st(|x| x.np_group_lengths.clone());
        if lengths.len() > 1 {
            group_bar_at(&w.global::<Ui>(), &lengths, f as f64);
        }
    });
    ui.on_np_group_seek(|f| {
        let (lengths, at, queue) = st(|x| (x.np_group_lengths.clone(), x.np_group_at, x.np_group_queue.clone()));
        if lengths.len() < 2 {
            return;
        }
        let (i, ms) = crate::core::linked::group_spot(&lengths, f as f64);
        let seconds = ms as f64 / 1000.0;
        if i == at {
            player::seek(seconds);
        } else if let Some(q) = queue.get(i).copied().filter(|q| *q >= 0) {
            player::jump_to_index_at(q as usize, seconds);
        } else {
            runtime::snack("That song isn't in the queue");
        }
    });
    ui.on_row_button(|i, what, x, y| row_button(i, &what, x, y));
    ui.on_row_moved(row_moved);
    ui.on_drag_block(drag_block);
    ui.on_drag_snap(drag_snap);
    ui.on_tile_clicked(tile_clicked);
    ui.on_tile_menu(tile_menu);
    ui.on_selection_cleared(clear_selection);
    ui.on_menu_picked(|i| menu_picked(i.max(0) as usize));
    ui.on_submenu_picked(|i| submenu_picked(i.max(0) as usize));
    ui.on_menu_hover(menu_hover);

    ui.on_toggle_play(player::toggle);
    ui.on_next(player::next);
    ui.on_previous(player::previous);
    ui.on_seek(|f| {
        let d = player::with(|p| p.duration);
        player::seek(f as f64 * d);
    });
    ui.on_volume(|v| player::change_volume(v as f64 * 100.0));
    ui.on_volume_done(player::save_volume);
    ui.on_toggle_shuffle(cycle_shuffle);
    ui.on_cycle_repeat(player::cycle_repeat);
    ui.on_toggle_favorite(|| {
        if let Some(s) = player::with(|p| p.current().cloned()) {
            app::with_mut(|a| a.toggle_favorite(&s));
        }
    });
    ui.on_player_menu(|x, y| {
        let Some(s) = player::with(|p| p.current().cloned()) else { return };
        let pid = player::with(|p| p.playlist_id.clone());
        let mut m = song_menu(s, pid, false);
        m.extend(player_tools());
        open_menu(x, y, m);
    });
    ui.on_open_album(|| {
        if let Some(s) = player::with(|p| p.current().cloned()) {
            open(Route::Album(s.album_id.clone()));
        }
    });
    // Now Playing: the cover opens the album, the title the album with the song pointed out,
    // the artist the artist's page. Now Playing slides away first.
    ui.on_np_go(|what| {
        let Some(s) = player::with(|p| p.current().cloned()) else { return };
        if let Some(w) = win() {
            w.global::<Ui>().set_nowplaying_open(false);
        }
        match what.as_str() {
            "song" => open_album_at(&s.album_id, &s.id),
            "artist" => open(Route::Artist(s.library_artist().to_string())),
            _ => open(Route::Album(s.album_id.clone())),
        }
    });
    ui.on_page_filter_edited(|t| {
        st(|s| s.filter = t.to_string());
        rebuild_page(false);
    });
    ui.on_hero_missing_clicked(|| {
        if let Some(Route::Playlist(id)) = st(|s| s.stack.last().cloned()) {
            dialogs::missing_songs(id);
        }
    });
    ui.on_toggle_upnext(|| {
        let Some(w) = win() else { return };
        let ui = w.global::<Ui>();
        let on = !ui.get_upnext_open();
        ui.set_upnext_open(on);
        store::prefs::set_bool("showUpNext", on);
    });
    ui.on_quality_details(dialogs::quality);
    ui.on_open_now_playing(|| {
        if let Some(w) = win() {
            w.global::<Ui>().set_nowplaying_open(true);
            paint_glass(&w);
        }
        refresh_player();
    });
    w.on_key(|t, c, s| key(&t, c, s));
}

