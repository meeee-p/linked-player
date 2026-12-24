//! Dragging songs to a new place, on a playlist's page (whole linked blocks) and in Up Next.
//! While a song is dragged, its list isn't built again under it: rows would shift, and the drop
//! land on the wrong song. That waits for the drop.

use super::page_row::Row;
use super::{nav, upnext, win};
use crate::app;
use crate::core::linked;
use crate::{AppWindow, Drag};
use slint::ComponentHandle;
use std::cell::RefCell;
use std::ops::RangeInclusive;

#[derive(Default)]
struct State {
    page_waits: bool,
    upnext_waits: bool,
    /// The block being dragged on a page: the lengths of the blocks below it and above it, nearest
    /// first (see `linked::drag_rows`).
    after: Vec<usize>,
    before: Vec<usize>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::default();
}

fn dragging(list: &str) -> bool {
    win().is_some_and(|w| {
        let d = w.global::<Drag>();
        d.get_from() >= 0 && d.get_list() == list
    })
}

/// The page is about to be built again: true if that has to wait for a drop.
pub fn hold_page() -> bool {
    let wait = dragging("page");
    STATE.with_borrow_mut(|s| s.page_waits |= wait);
    wait
}

pub fn hold_upnext() -> bool {
    let wait = dragging("queue");
    STATE.with_borrow_mut(|s| s.upnext_waits |= wait);
    wait
}

/// The drop: shows what waited, or what it changed ([page], [queue]), right away. The .slint side
/// lets go of the drag after this, so the old order never flashes up in between.
fn dropped(page: bool, queue: bool) {
    let s = STATE.take();
    if s.page_waits || page {
        nav::rebuild();
    }
    if s.upnext_waits || queue {
        upnext::rebuild();
    }
}

/// A list that can be reordered: the playlist, its shown songs, and the linked blocks in it (a song
/// on its own is a block of one).
struct Blocks {
    playlist: String,
    ids: Vec<String>,
    blocks: Vec<RangeInclusive<usize>>,
    /// The block row [i] is in.
    own: usize,
}

fn group_of(playlist: &str) -> impl Fn(&str) -> Option<String> + '_ {
    move |id| app::with(|a| a.group(id, Some(playlist)).map(|g| g.id.clone()))
}

impl Blocks {
    fn at(i: i32) -> Option<Blocks> {
        let Some(Row::Song(row)) = nav::row(i) else { return None };
        let (playlist, ids) = nav::with_page(|p| Some((p.playlist_id.clone().filter(|_| p.reorder)?, p.songs.iter().map(|s| s.id.clone()).collect::<Vec<_>>())))?;
        let blocks = linked::blocks(&ids, &group_of(&playlist));
        let own = blocks.iter().position(|b| b.contains(&row.pos))?;
        Some(Blocks { playlist, ids, blocks, own })
    }

    /// The new order with this block moved [delta] rows (whole blocks); None if it stays the same.
    fn moved(&self, delta: i32) -> Option<Vec<String>> {
        let own = &self.blocks[self.own];
        // The last row passed going down, the first going up: its block is the one to move past.
        let edge = if delta > 0 { own.end() } else { own.start() };
        let target = edge.saturating_add_signed(delta as isize).min(self.ids.len() - 1);
        let order = linked::move_block(&self.ids, &self.ids[*own.start()], &self.ids[target], &group_of(&self.playlist));
        (order != self.ids).then_some(order)
    }
}

pub fn start(w: &AppWindow) {
    let drag = w.global::<Drag>();
    // A drag starts on row [i]: remembers the blocks around it and answers how many rows go along.
    drag.on_block(|i| {
        let Some(b) = Blocks::at(i) else { return 1 };
        let rows = |b: &RangeInclusive<usize>| b.end() - b.start() + 1;
        STATE.with_borrow_mut(|s| {
            s.after = b.blocks[b.own + 1..].iter().map(rows).collect();
            s.before = b.blocks[..b.own].iter().rev().map(rows).collect();
        });
        rows(&b.blocks[b.own]) as i32
    });
    drag.on_snap(|rows| STATE.with_borrow(|s| linked::drag_rows(&s.after, &s.before, rows)));
    // Row [i]'s block was dropped [delta] rows away (whole blocks, from `Drag.snap`).
    drag.on_page_moved(|i, delta| {
        let order = Blocks::at(i).filter(|_| delta != 0).and_then(|b| Some((b.moved(delta)?, b.playlist)));
        let moved = order.is_some();
        if let Some((order, playlist)) = order {
            app::with_mut(|a| a.set_list_order(&playlist, order));
        }
        dropped(moved, false);
    });
    drag.on_queue_moved(|i, delta| dropped(false, upnext::moved(i, delta)));
}
