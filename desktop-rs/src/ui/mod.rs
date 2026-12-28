//! The window: fills the Slint screens from the app's state and turns clicks into actions.
//!
//! All of it runs on the window's thread. Each part keeps a small state of its own, borrowed briefly
//! and never while calling something that might come back to it. A change is announced with
//! `runtime::notify`, and [refresh] then shows it everywhere it's seen.
//!
//! - Pages: `nav` (which one is open), `pages` (what each shows), `page_row` (their rows),
//!   `lazy_list` (makes rows as they're scrolled to), `clicks`, `selection`, `reorder`, `stats`.
//! - The rest of the window: `now_playing`, `upnext`, `settings`, `menus`, `dialogs`, `look`.

mod clicks;
mod dialogs;
mod icon;
mod lazy_list;
mod look;
mod menus;
mod nav;
mod now_playing;
mod page_row;
mod pages;
mod reorder;
mod route;
mod selection;
mod settings;
mod stats;
mod upnext;

pub use route::Route;

use crate::runtime::{self, changed};
use crate::store::prefs;
use crate::{app, artwork, offline, player, win32};
use crate::{Action, AppWindow, Choice, SideItem, Ui};
use slint::{ComponentHandle, ModelRc, SharedString, Timer, TimerMode, VecModel};
use std::cell::RefCell;
use std::time::Duration;

thread_local! {
    static WINDOW: RefCell<slint::Weak<AppWindow>> = RefCell::default();
}

/// The window, None once it's closed. (`win32.rs` uses it too, in code only Windows compiles.)
pub fn win() -> Option<AppWindow> {
    WINDOW.with_borrow(slint::Weak::upgrade)
}

/// Fills in the screens' `Ui` global. None once the window is closed.
fn with_ui<R>(f: impl FnOnce(&Ui) -> R) -> Option<R> {
    win().map(|w| f(&w.global::<Ui>()))
}

fn ss(text: impl AsRef<str>) -> SharedString {
    SharedString::from(text.as_ref())
}

fn list<T: Clone + 'static>(items: impl IntoIterator<Item = T>) -> ModelRc<T> {
    ModelRc::new(items.into_iter().collect::<VecModel<T>>())
}

fn action(id: &str, label: &str, icon: i32) -> Action {
    Action { id: ss(id), label: ss(label), icon, on: false, drop: false, enabled: true }
}

fn choice(id: &str, label: &str) -> Choice {
    Choice { id: ss(id), label: ss(label) }
}

/// Puts [text] on the clipboard.
fn copy(text: String) -> bool {
    arboard::Clipboard::new().and_then(|mut c| c.set_text(text)).is_ok()
}

pub fn start(w: &AppWindow) {
    WINDOW.set(w.as_weak());
    let ui = w.global::<Ui>();
    ui.set_upnext_open(prefs::bool("showUpNext", false));
    nav::start(&ui);
    clicks::start(&ui);
    selection::start(&ui);
    reorder::start(w);
    menus::start(&ui);
    now_playing::start(&ui);
    upnext::start(&ui);
    settings::start(w);
    dialogs::start(&ui);
    stats::start(&ui);
    ui.on_dark_changed(|| {
        if let Some(w) = win() {
            look::apply(&w);
        }
    });
    ui.on_window_sized(look::window_sized);
    ui.on_title_button(|b| {
        if let Some(w) = win() {
            win32::title_button(&w, b);
        }
    });
    ui.on_turn_off_offline(|| offline::change_manual(false));
    ui.on_new_playlist(dialogs::new_playlist);
    ui.on_toggle_upnext(|| {
        with_ui(|ui| {
            let open = !ui.get_upnext_open();
            ui.set_upnext_open(open);
            prefs::set("showUpNext", open);
        });
    });
    w.on_key(|text, ctrl| key(&text, ctrl));
    artwork::add_listener(|key| {
        nav::cover_arrived(key);
        upnext::cover_arrived(key);
        dialogs::cover_arrived(key);
        now_playing::cover_arrived(key);
    });
    runtime::set_refresher(refresh);
    refresh(changed::ALL);
    dialogs::crash_report();
}

/// Shows what changed (`runtime::notify`), wherever it's seen.
fn refresh(what: u32) {
    use changed::*;
    let any = |these: u32| what & these != 0;
    if any(SETTINGS) {
        look::apply_theme();
    }
    if any(LIBRARY | STATE | DOWNLOADS | SETTINGS | SERVER | SCAN) {
        refresh_sidebar();
    }
    // A link bar's cover color came in: the Linked page shows it in its headings, every other page in its rows.
    let page = LIBRARY | STATE | DOWNLOADS | SETTINGS | SERVER;
    if any(page) || (any(LASTFM) && nav::route().is_stats()) || (any(ART_COLORS) && nav::route() == Route::Linked) {
        if !reorder::hold_page() {
            nav::rebuild();
        }
    } else if any(PLAYBACK) {
        nav::refresh_context();
    } else if any(ART_COLORS) {
        nav::list_model().redraw();
    }
    if any(PLAYBACK | STATE | SETTINGS) {
        now_playing::refresh();
    } else if any(QUEUE | ART_COLORS) {
        now_playing::refresh_details();
        now_playing::refresh_position();
    } else if any(POSITION) {
        now_playing::refresh_position();
    }
    let colors = ART_COLORS | SETTINGS;
    if any(QUEUE | PLAYBACK | STATE | LIBRARY | colors) && !reorder::hold_upnext() {
        upnext::refresh();
        if any(colors) {
            upnext::recolor();
        }
    }
    if any(SNACK) {
        show_snack();
    }
    settings::refresh(what);
    if any(LASTFM) {
        stats::refresh_lastfm();
    }
}

fn refresh_sidebar() {
    with_ui(|ui| {
        app::with(|a| {
            ui.set_side_playlists(list(a.sorted_playlists().iter().map(|p| SideItem { id: ss(&p.id), title: ss(&p.name), star: p.favorite })));
            ui.set_scan_text(if a.local_scanning { ss(settings::scan_text(a)) } else { SharedString::default() });
        });
        let unreachable = offline::unreachable();
        ui.set_offline_text(ss(if unreachable {
            "Offline: server not reachable"
        } else if offline::manual() {
            "Offline mode"
        } else {
            ""
        }));
        ui.set_offline_can_turn_off(!unreachable);
    });
}

fn show_snack() {
    thread_local! {
        static SHOWN: Timer = Timer::default();
    }
    let Some(text) = runtime::take_snack() else { return };
    with_ui(|ui| {
        ui.set_snack(ss(text));
        ui.set_snack_shown(true);
    });
    SHOWN.with(|t| {
        t.start(TimerMode::SingleShot, Duration::from_millis(2500), || {
            with_ui(|ui| ui.set_snack_shown(false));
        })
    });
}

/// A key pressed outside a text field: true if it did something.
fn key(text: &str, ctrl: bool) -> bool {
    match text {
        " " if !ctrl => player::toggle(),
        "f" | "F" if ctrl => {
            with_ui(|ui| ui.set_search_focus_serial(ui.get_search_focus_serial() + 1));
        }
        // Escape closes what's on top.
        "\u{1b}" => {
            let np_open = with_ui(|ui| ui.get_nowplaying_open()) == Some(true);
            if menus::close_if_open() {
            } else if np_open {
                with_ui(|ui| ui.set_nowplaying_open(false));
            } else if selection::count_picked() > 0 {
                selection::clear();
            } else {
                return false;
            }
        }
        _ => return false,
    }
    true
}
