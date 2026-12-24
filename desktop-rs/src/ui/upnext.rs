//! Up Next: History (last 100 played), the Shuffle / Repeat / Continue Playing row, then the
//! queue after the playing song. Lazy like the pages: a queue can be the whole library.

use super::{dialogs, open_menu, song_menu, ss, win};
use crate::app::{self, FAVORITES};
use crate::artwork;
use crate::model::{ago_text, SongRef};
use crate::player::{self, Repeat};
use crate::{AppWindow, Item, Ui};
use slint::{Color, ComponentHandle, Model, ModelNotify, ModelRc, ModelTracker, SharedString};
use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;

const HISTORY_HEADER: i32 = 30;
const HISTORY: i32 = 31;
const TOP: i32 = 32;
const QUEUE: i32 = 33;
const SPACER: i32 = 34;
const CONTINUE: i32 = 35;
const NOTE: i32 = 36;
/// Every row's height (the list then knows exactly where the queue starts).
const ROW: f32 = 52.0;

#[derive(Clone)]
enum Up {
    HistoryHeader,
    History(SongRef, i64),
    Top,
    Continue,
    Note,
    Queue(SongRef, usize),
    /// Room under a short queue, so it can scroll up to the top with History hidden.
    Spacer,
}

struct UpModel {
    rows: RefCell<Vec<Up>>,
    picked: RefCell<Vec<usize>>,
    /// Each queued song's linked group (its id and bar color).
    groups: RefCell<HashMap<String, (String, Color)>>,
    waiting: RefCell<HashMap<String, Vec<usize>>>,
    notify: ModelNotify,
}

thread_local! {
    static MODEL: RefCell<Option<Rc<UpModel>>> = const { RefCell::new(None) };
    static PICKING: RefCell<bool> = const { RefCell::new(false) };
    /// What the rows were last built for.
    static LAST: RefCell<Last> = const { RefCell::new(Last { queue: u64::MAX, state: 0, library: 0, index: 0, song: None, repeat_all: false }) };
    /// The panel's list height, for the room under a short queue.
    static HEIGHT: RefCell<f32> = const { RefCell::new(600.0) };
}

#[derive(PartialEq)]
struct Last {
    queue: u64,
    state: u64,
    library: u64,
    index: usize,
    song: Option<String>,
    repeat_all: bool,
}

fn model() -> Rc<UpModel> {
    MODEL.with(|m| m.borrow().clone().expect("up next model"))
}

impl Model for UpModel {
    type Data = Item;
    fn row_count(&self) -> usize {
        self.rows.borrow().len()
    }
    fn row_data(&self, i: usize) -> Option<Item> {
        let row = self.rows.borrow().get(i)?.clone();
        let mut it = Item { index: i as i32, bar: Color::from_argb_encoded(0), ..Default::default() };
        let song = match &row {
            Up::HistoryHeader => {
                it.kind = HISTORY_HEADER;
                return Some(it);
            }
            Up::Top => {
                it.kind = TOP;
                return Some(it);
            }
            Up::Spacer => {
                it.kind = SPACER;
                return Some(it);
            }
            Up::Continue => {
                it.kind = CONTINUE;
                return Some(it);
            }
            Up::Note => {
                it.kind = NOTE;
                return Some(it);
            }
            Up::History(s, at) => {
                it.kind = HISTORY;
                it.subtitle = ss(&format!("{} · {}", s.artist, ago_text(*at)));
                it.dimmed = true;
                s.clone()
            }
            Up::Queue(s, offset) => {
                it.kind = QUEUE;
                it.subtitle = ss(&s.artist);
                it.order = self.picked.borrow().iter().position(|x| x == offset).map(|p| p as i32 + 1).unwrap_or(0);
                let groups = self.groups.borrow();
                if let Some((g, c)) = groups.get(&s.id) {
                    it.bar = *c;
                    // The bar's ends (see the pages' rows): two groups in a row read as two.
                    let rows = self.rows.borrow();
                    let same = |k: Option<usize>| match k.and_then(|k| rows.get(k)) {
                        Some(Up::Queue(o, _)) => groups.get(&o.id).is_some_and(|(x, _)| x == g),
                        _ => false,
                    };
                    it.cap = i32::from(!same(i.checked_sub(1))) | if same(Some(i + 1)) { 0 } else { 2 };
                }
                s.clone()
            }
        };
        it.title = ss(&song.title);
        match artwork::cover(&song, 120) {
            Some(img) => {
                it.image = img;
                it.has_image = true;
            }
            None => self.waiting.borrow_mut().entry(artwork::key_of(&song, 120)).or_default().push(i),
        }
        Some(it)
    }
    fn model_tracker(&self) -> &dyn ModelTracker {
        &self.notify
    }
}

pub fn start(w: &AppWindow) {
    let m = Rc::new(UpModel {
        rows: RefCell::new(Vec::new()),
        picked: RefCell::new(Vec::new()),
        groups: RefCell::new(HashMap::new()),
        waiting: RefCell::new(HashMap::new()),
        notify: ModelNotify::default(),
    });
    MODEL.with(|x| *x.borrow_mut() = Some(m.clone()));
    let ui = w.global::<Ui>();
    ui.set_upnext(ModelRc::from(m as Rc<dyn Model<Data = Item>>));
    ui.on_upnext_clicked(clicked);
    ui.on_upnext_remove(|i| {
        if let Some(Up::Queue(_, off)) = row(i) {
            player::remove_from_up_next(off);
        }
    });
    ui.on_upnext_moved(|i, delta| {
        // Move first, then redraw at once, so the old order doesn't flash up as the drag lets go.
        if let Some(Up::Queue(_, off)) = row(i) {
            let n = player::with(|p| p.up_next().len()) as i64;
            let to = (off as i64 + delta as i64).clamp(0, (n - 1).max(0)) as usize;
            if to != off {
                player::move_in_up_next(off, to);
                super::hold_rebuild(false, true);
            }
        }
        super::drag_ended();
    });
    ui.on_upnext_menu(|i, x, y| {
        let s = match row(i) {
            Some(Up::Queue(s, _)) | Some(Up::History(s, _)) => s,
            _ => return,
        };
        let pid = player::with(|p| p.playlist_id.clone());
        open_menu(x, y, song_menu(s, pid, false));
    });
    ui.on_clear_history(|| app::with_mut(|a| a.clear_history()));
    ui.on_upnext_height(|h| {
        let rows = |x: f32| (x / ROW).ceil() as i32;
        let before = HEIGHT.with(|v| std::mem::replace(&mut *v.borrow_mut(), h));
        if rows(before) != rows(h) {
            // The panel just opened or the window was resized: start at the queue again.
            LAST.with(|l| l.borrow_mut().queue = u64::MAX);
            refresh(true);
        }
    });
    ui.on_upnext_link_mode(|| {
        let on = PICKING.with(|p| {
            let v = !*p.borrow();
            *p.borrow_mut() = v;
            v
        });
        model().picked.borrow_mut().clear();
        set_picking(on);
        rebuild();
    });
    ui.on_upnext_link(|| {
        let picked = model().picked.borrow().clone();
        PICKING.with(|p| *p.borrow_mut() = false);
        model().picked.borrow_mut().clear();
        set_picking(false);
        player::link_in_up_next(&picked);
    });
    ui.on_upnext_save(|| {
        dialogs::name("Save Up Next as a Playlist", "Up Next", |name| {
            let ids: Vec<String> = player::with(|p| p.current().into_iter().chain(p.up_next().iter()).map(|s| s.id.clone()).collect());
            app::with_mut(|a| {
                a.create_playlist(&name, &ids);
            });
            crate::runtime::snack(format!("Saved “{name}”"));
        });
    });
}

fn row(i: i32) -> Option<Up> {
    model().rows.borrow().get(i.max(0) as usize).cloned()
}

fn set_picking(on: bool) {
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        ui.set_upnext_picking(on);
        ui.set_upnext_picked(model().picked.borrow().len() as i32);
    }
    let m = model();
    for i in 0..m.rows.borrow().len() {
        m.notify.row_changed(i);
    }
}

fn clicked(i: i32) {
    match row(i) {
        Some(Up::History(s, _)) => player::play_from_history(s),
        Some(Up::Queue(_, off)) => {
            if PICKING.with(|p| *p.borrow()) {
                let m = model();
                {
                    let mut picked = m.picked.borrow_mut();
                    if let Some(at) = picked.iter().position(|x| *x == off) {
                        picked.remove(at);
                    } else {
                        picked.push(off);
                    }
                }
                m.notify.row_changed(i as usize);
                if let Some(w) = win() {
                    w.global::<Ui>().set_upnext_picked(m.picked.borrow().len() as i32);
                }
            } else {
                player::jump_to_up_next(off);
            }
        }
        _ => {}
    }
}

/// Builds the rows again even though the queue didn't change (the panel's height, link mode).
pub fn rebuild() {
    LAST.with(|l| l.borrow_mut().queue = u64::MAX);
    refresh(false);
}

/// A link color changed (a cover's color came in, the accent, the setting): repaints the queue
/// rows whose bar changed, without building the list again (that happened dozens of times a
/// second at startup, as covers loaded).
pub fn recolor() {
    let m = model();
    let gid = player::with(|p| p.playlist_id.clone()).filter(|p| p != FAVORITES);
    let queue: Vec<(usize, SongRef)> =
        m.rows.borrow().iter().enumerate().filter_map(|(i, r)| if let Up::Queue(s, _) = r { Some((i, s.clone())) } else { None }).collect();
    let groups: HashMap<String, (String, Color)> = app::with(|a| {
        queue.iter().filter_map(|(_, s)| a.group(&s.id, gid.as_deref()).map(|g| (s.id.clone(), (g.id.clone(), super::pages::group_color(a, g))))).collect()
    });
    let old = std::mem::replace(&mut *m.groups.borrow_mut(), groups);
    let now = m.groups.borrow();
    for (i, s) in &queue {
        if old.get(&s.id) != now.get(&s.id) {
            m.notify.row_changed(*i);
        }
    }
}

/// Builds the rows if something in them changed, and settles on the queue again when another song
/// plays (History grew above it) or when [settle] asks for it. Anything else (pause, the volume)
/// leaves the list where it was scrolled to.
pub fn refresh(settle: bool) {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let (state, library) = app::with(|a| (a.state_rev, a.library_rev));
    let now = player::with(|p| Last {
        queue: p.queue_rev,
        state,
        library,
        index: p.index,
        song: p.current().map(|s| s.id.clone()),
        repeat_all: p.repeat == Repeat::All,
    });
    let last = LAST.with(|l| std::mem::replace(&mut *l.borrow_mut(), now));
    let (same, song_changed) = LAST.with(|l| {
        let l = l.borrow();
        (*l == last, l.index != last.index || l.song != last.song)
    });
    if same && !settle {
        return;
    }
    let history: Vec<(SongRef, i64)> = app::with(|a| {
        let h = &a.state.history;
        h[h.len().saturating_sub(100)..].iter().filter_map(|e| a.song(&e.song).map(|s| (s, e.at))).collect()
    });
    let (up_next, pid, repeat) = player::with(|p| (p.up_next().to_vec(), p.playlist_id.clone(), p.repeat));
    let gid = pid.clone().filter(|p| p != FAVORITES);
    let groups: HashMap<String, (String, Color)> = app::with(|a| {
        up_next.iter().filter_map(|s| a.group(&s.id, gid.as_deref()).map(|g| (s.id.clone(), (g.id.clone(), super::pages::group_color(a, g))))).collect()
    });
    let mut rows = Vec::with_capacity(history.len() + up_next.len() + 2);
    if !history.is_empty() {
        rows.push(Up::HistoryHeader);
        rows.extend(history.iter().map(|(s, at)| Up::History(s.clone(), *at)));
    }
    rows.push(Up::Top);
    rows.push(Up::Continue);
    let note = up_next.is_empty() || PICKING.with(|p| *p.borrow());
    if note {
        rows.push(Up::Note);
    }
    rows.extend(up_next.iter().enumerate().map(|(i, s)| Up::Queue(s.clone(), i)));
    let anchor = if history.is_empty() { 0.0 } else { ROW * (1 + history.len()) as f32 };
    if !history.is_empty() {
        // Enough blank rows that the queue can scroll up to the top, History out of sight.
        let below = rows.len() - 1 - history.len();
        let fits = (HEIGHT.with(|h| *h.borrow()) / ROW).ceil() as usize;
        for _ in below..fits {
            rows.push(Up::Spacer);
        }
    }
    let m = model();
    *m.rows.borrow_mut() = rows;
    *m.groups.borrow_mut() = groups;
    m.waiting.borrow_mut().clear();
    {
        let n = up_next.len();
        m.picked.borrow_mut().retain(|x| *x < n);
    }
    m.notify.reset();
    ui.set_upnext_anchor(anchor);
    let from = pid.and_then(|id| if id == FAVORITES { Some("Favorite Songs".to_string()) } else { app::with(|a| a.playlist(&id).map(|p| p.name.clone())) });
    ui.set_upnext_from(from.map(|f| ss(&format!("From {f}"))).unwrap_or_default());
    ui.set_upnext_empty(if up_next.is_empty() {
        ss(if repeat == Repeat::All { "The queue starts again after this song." } else { "Nothing after this song." })
    } else {
        SharedString::default()
    });
    ui.set_upnext_can_link(up_next.len() >= 2);
    ui.set_upnext_picked(m.picked.borrow().len() as i32);
    if song_changed || settle {
        ui.set_upnext_serial(ui.get_upnext_serial() + 1);
    }
}

pub fn cover_arrived(key: &str) {
    let m = model();
    let rows = m.waiting.borrow_mut().remove(key);
    for i in rows.unwrap_or_default() {
        m.notify.row_changed(i);
    }
}
