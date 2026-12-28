//! Up Next: History (last 100 played), Shuffle and Repeat, then the songs after the playing one: the
//! Queue (added by hand) and Continue Playing, each under its title (`core::hand_queue`). Lazy like the pages: a queue can be the whole library.

use super::lazy_list::{Cover, LazyList, LazyRow};
use super::{dialogs, look, menus, page_row, ss, with_ui};
use crate::app::{self, App};
use crate::core::hand_queue;
use crate::model::{ago_text, SongRef};
use crate::player::{self, Queued, Repeat};
use crate::runtime::snack;
use crate::{youtube, Item, RowKind, Ui};
use slint::Color;
use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;

/// Every row's height (the list then knows exactly where the queue starts).
const ROW: f32 = 52.0;

#[derive(Clone)]
enum Up {
    /// A row without a song, by its kind.
    Part(RowKind),
    History(SongRef, i64),
    /// A queued song, and its place after the playing one.
    Queue(SongRef, usize),
}

/// Each queued song's linked group: its id and bar color.
type Groups = HashMap<String, (String, Color)>;

#[derive(Default)]
struct Context {
    /// The songs picked to link, by their place in the queue, in the order they were picked.
    picked: Vec<usize>,
    groups: Groups,
}

impl LazyRow for Up {
    type Context = Context;

    fn item(&self, i: usize, list: &LazyList<Up>) -> Item {
        let row = |kind, s: &SongRef, subtitle: &str| Item {
            kind,
            title: ss(&s.title),
            subtitle: ss(subtitle),
            image: list.cover(i, &Cover::Song(s.clone(), 120)),
            ..Default::default()
        };
        match self {
            Up::Part(kind) => Item { kind: *kind, ..Default::default() },
            Up::History(s, at) => Item { dimmed: true, ..row(RowKind::HistorySong, s, &format!("{} · {}", s.artist, ago_text(*at))) },
            Up::Queue(s, offset) => {
                let ctx = list.context();
                let group = ctx.groups.get(&s.id);
                let rows = list.rows();
                let same = |k: usize| match rows.get(k) {
                    Some(Up::Queue(o, _)) => ctx.groups.get(&o.id).map(|g| &g.0) == group.map(|g| &g.0),
                    _ => false,
                };
                Item {
                    order: ctx.picked.iter().position(|x| x == offset).map_or(0, |p| p as i32 + 1),
                    bar: group.map_or(Color::default(), |g| g.1),
                    cap: if group.is_some() { page_row::run_ends(i, same) } else { 0 },
                    ..row(RowKind::QueueSong, s, &s.artist)
                }
            }
        }
    }
}

/// What the rows are made of: they're only built again when some of it changed.
#[derive(Default, PartialEq)]
struct Shown {
    queue: u64,
    state: u64,
    library: u64,
    index: usize,
    song: Option<String>,
    repeat_all: bool,
}

#[derive(Default)]
struct State {
    list: Rc<LazyList<Up>>,
    shown: Shown,
    /// Songs are being picked to link.
    picking: bool,
    /// The rows that fit in the panel, for the room under a short queue.
    fits: usize,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::default();
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with_borrow_mut(f)
}

fn list() -> Rc<LazyList<Up>> {
    with(|s| s.list.clone())
}

fn groups(a: &App, queue: &[Queued], playlist_id: Option<&str>) -> Groups {
    queue.iter().filter_map(|s| a.group(&s.id, playlist_id).map(|g| (s.id.clone(), (g.id.clone(), look::group_color(a, g))))).collect()
}

/// Builds the rows if something in them changed, and settles on the queue again when another song
/// plays (History grew above it). Anything else (pause, the volume) leaves the list where it was
/// scrolled to.
pub fn refresh() {
    let (state, library) = app::with(|a| (a.state_rev, a.library_rev));
    let now = player::with(|p| Shown {
        queue: p.queue_rev,
        state,
        library,
        index: p.index,
        song: p.current().map(|s| s.id.clone()),
        repeat_all: p.repeat == Repeat::All,
    });
    let (same, same_song) = with(|s| (now == s.shown, now.index == s.shown.index && now.song == s.shown.song));
    if !same {
        with(|s| s.shown = now);
        build(!same_song);
    }
}

/// Builds the rows; [settle]: scrolls to the queue.
fn build(settle: bool) {
    let (queue, parts, from, repeat_all) = player::with(|p| (p.up_next().to_vec(), p.parts(), p.playlist_id.clone(), p.repeat == Repeat::All));
    let (list, picking, fits) = with(|s| (s.list.clone(), s.picking, s.fits));
    let mut rows = Vec::with_capacity(queue.len() + 104);
    let (groups, from) = app::with(|a| {
        let history = &a.state.history;
        rows.push(Up::Part(RowKind::HistoryHead));
        rows.extend(history[history.len().saturating_sub(100)..].iter().filter_map(|e| a.song(&e.song).map(|s| Up::History(s, e.at))));
        (groups(a, &queue, from.as_deref()), from.and_then(|id| a.list_name(&id).map(str::to_string)))
    });
    if rows.len() == 1 {
        rows.clear(); // nothing played yet
    }
    let above = rows.len();
    rows.push(Up::Part(RowKind::Modes));
    if picking {
        rows.push(Up::Part(RowKind::QueueNote));
    }
    let n = queue.len();
    let mut songs = queue.into_iter().enumerate().map(|(i, q)| Up::Queue(q.song, i));
    if parts.queued > 0 {
        // The rest of a linked group that's playing finishes first.
        if parts.lead > 0 {
            rows.push(Up::Part(RowKind::LinkedHead));
            rows.extend(songs.by_ref().take(parts.lead));
        }
        rows.push(Up::Part(RowKind::QueueHead));
        rows.extend(songs.by_ref().take(parts.queued));
    }
    rows.push(Up::Part(RowKind::ContinueHead));
    let last = n == parts.lead + parts.queued;
    if last && !picking {
        rows.push(Up::Part(RowKind::QueueNote));
    }
    rows.extend(songs);
    if above > 0 {
        // Enough blank rows that a short queue can scroll up to the top, History out of sight.
        rows.resize(rows.len().max(above + fits), Up::Part(RowKind::Space));
    }
    let mut picked = list.context().picked.clone();
    picked.retain(|x| *x < n);
    let n_picked = picked.len();
    list.set(rows, Context { picked, groups });
    with_ui(|ui| {
        ui.set_upnext_anchor(ROW * above as f32);
        ui.set_upnext_from(ss(from.map(|f| format!("From {f}")).unwrap_or_default()));
        ui.set_upnext_empty(ss(match (last, repeat_all) {
            (true, true) => "Then it starts again from the top.",
            (true, false) => "Nothing after this.",
            _ => "",
        }));
        ui.set_upnext_can_link(n >= 2);
        ui.set_upnext_picking(picking);
        ui.set_upnext_picked(n_picked as i32);
        if settle {
            ui.set_upnext_serial(ui.get_upnext_serial() + 1);
        }
    });
}

/// The order changed by a drag: shown at once.
pub fn rebuild() {
    with(|s| s.shown.queue = u64::MAX);
    refresh();
}

/// A link color changed (a cover's color came in, the accent, the setting): draws the rows whose
/// bar changed, without building the list again (that happened dozens of times a second at
/// startup, as covers loaded).
pub fn recolor() {
    let list = list();
    let (queue, from) = player::with(|p| (p.up_next().to_vec(), p.playlist_id.clone()));
    let new = app::with(|a| groups(a, &queue, from.as_deref()));
    let old = list.replace_context(|c| std::mem::replace(&mut c.groups, new.clone()));
    let changed: Vec<usize> = {
        let rows = list.rows();
        rows.iter().enumerate().filter(|(_, r)| matches!(r, Up::Queue(s, _) if old.get(&s.id) != new.get(&s.id))).map(|(i, _)| i).collect()
    };
    changed.into_iter().for_each(|i| list.redraw_row(i));
}

pub fn cover_arrived(key: &str) {
    list().cover_arrived(key);
}

// ---------------- Clicks ----------------

fn clicked(i: i32) {
    let list = list();
    match list.row(i) {
        Some(Up::History(s, _)) => player::play_from_history(s),
        Some(Up::Queue(_, at)) if with(|s| s.picking) => {
            let n = list.replace_context(|c| {
                match c.picked.iter().position(|x| *x == at) {
                    Some(k) => drop(c.picked.remove(k)),
                    None => c.picked.push(at),
                }
                c.picked.len()
            });
            list.redraw();
            with_ui(|ui| ui.set_upnext_picked(n as i32));
        }
        Some(Up::Queue(_, at)) => player::jump_to_up_next(at),
        _ => {}
    }
}

/// Starts or stops picking songs to link; what was picked.
fn pick(on: bool) -> Vec<usize> {
    with(|s| s.picking = on);
    let picked = list().replace_context(|c| std::mem::take(&mut c.picked));
    build(false);
    picked
}

fn save_as_playlist() {
    dialogs::name("Save Up Next as a Playlist", "Up Next", |name| {
        let all: Vec<String> = player::with(|p| p.current().into_iter().chain(p.up_next().iter().map(|q| &q.song)).map(|s| s.id.clone()).collect());
        let ids = youtube::without(&all);
        if ids.is_empty() && !all.is_empty() {
            snack("Songs from YouTube Music can't go in playlists yet");
            return;
        }
        app::with_mut(|a| a.create_playlist(&name, &ids));
        snack(if ids.len() == all.len() { format!("Saved “{name}”") } else { format!("Saved “{name}” without the songs from YouTube Music") });
    });
}

/// Row [i] was dropped [delta] rows away; true if that moved its song (or put it in the Queue, or out of it).
pub fn moved(i: i32, delta: i32) -> bool {
    let Some(Up::Queue(_, at)) = list().row(i) else { return false };
    let (parts, n) = player::with(|p| (p.parts(), p.up_next().len()));
    // The two titles are rows it passes too; "Continue Playing" can be the last.
    let last = if parts.queued > 0 { n + 1 } else { n.saturating_sub(1) };
    let row = hand_queue::row(parts, at).saturating_add_signed(delta as isize).min(last);
    let (to, by_hand) = hand_queue::landing(parts, at, row);
    let was = (parts.lead..parts.lead + parts.queued).contains(&at);
    let moves = delta != 0 && (to, by_hand) != (at, was);
    if moves {
        player::move_in_up_next(at, to, by_hand);
    }
    moves
}

pub fn start(ui: &Ui) {
    ui.set_upnext(list().model());
    ui.on_upnext_clicked(clicked);
    ui.on_upnext_remove(|i| {
        if let Some(Up::Queue(_, at)) = list().row(i) {
            player::remove_from_up_next(at);
        }
    });
    ui.on_upnext_menu(|i, x, y| {
        if let Some(Up::Queue(s, _) | Up::History(s, _)) = list().row(i) {
            let from = player::with(|p| p.playlist_id.clone());
            menus::open(x, y, menus::song_menu(&s, from.as_deref(), false));
        }
    });
    ui.on_clear_history(|| app::with_mut(|a| a.clear_history()));
    ui.on_upnext_height(|h| {
        let fits = (h / ROW).ceil() as usize;
        if with(|s| std::mem::replace(&mut s.fits, fits)) != fits {
            // The panel just opened or the window was resized: start at the queue again.
            build(true);
        }
    });
    ui.on_upnext_link_mode(|| drop(pick(!with(|s| s.picking))));
    ui.on_upnext_link(|| player::link_in_up_next(&pick(false)));
    ui.on_upnext_save(save_as_playlist);
    ui.on_upnext_clear(player::clear_queue);
}
