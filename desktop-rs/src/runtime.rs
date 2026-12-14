//! How work moves between threads. Everything the screens show lives on the window's thread;
//! slow work (network, disk, tags) runs on its own thread and hands its result back with [ui].
//! Changes are announced with [notify]: the screens refresh once, on the next turn of the event
//! loop, however many changes came in between.

use std::cell::{Cell, RefCell};
use std::time::Duration;

/// What changed, so the screens only rebuild what they show.
pub mod changed {
    pub const LIBRARY: u32 = 1;
    pub const STATE: u32 = 1 << 1;
    pub const QUEUE: u32 = 1 << 2;
    pub const PLAYBACK: u32 = 1 << 3;
    pub const POSITION: u32 = 1 << 4;
    pub const SETTINGS: u32 = 1 << 5;
    pub const SYNC: u32 = 1 << 6;
    pub const LASTFM: u32 = 1 << 7;
    pub const DOWNLOADS: u32 = 1 << 8;
    pub const SNACK: u32 = 1 << 9;
    pub const SCAN: u32 = 1 << 10;
    pub const SERVER: u32 = 1 << 11;
    pub const COVERS: u32 = 1 << 12;
    pub const EQ: u32 = 1 << 13;
    /// A cover a linked group's color was waiting for has arrived.
    pub const ART_COLORS: u32 = 1 << 14;
    pub const ALL: u32 = u32::MAX;
}

thread_local! {
    static DIRTY: Cell<u32> = const { Cell::new(0) };
    static SCHEDULED: Cell<bool> = const { Cell::new(false) };
    static REFRESH: RefCell<Option<Box<dyn Fn(u32)>>> = const { RefCell::new(None) };
    static SNACK: RefCell<Option<String>> = const { RefCell::new(None) };
}

/// Set by the window: called with what changed.
pub fn set_refresher(f: impl Fn(u32) + 'static) {
    REFRESH.with(|r| *r.borrow_mut() = Some(Box::new(f)));
}

/// Marks [what] as changed (window thread only; from elsewhere, use `ui(move || notify(..))`).
pub fn notify(what: u32) {
    DIRTY.with(|d| d.set(d.get() | what));
    if SCHEDULED.with(|s| s.replace(true)) {
        return;
    }
    slint::Timer::single_shot(Duration::ZERO, flush);
}

fn flush() {
    SCHEDULED.with(|s| s.set(false));
    let what = DIRTY.with(|d| d.replace(0));
    if what == 0 {
        return;
    }
    REFRESH.with(|r| {
        if let Some(f) = r.borrow().as_ref() {
            f(what)
        }
    });
}

/// Runs [f] on the window's thread.
pub fn ui(f: impl FnOnce() + Send + 'static) {
    let _ = slint::invoke_from_event_loop(f);
}

/// Runs [f] on a new background thread.
pub fn bg(name: &str, f: impl FnOnce() + Send + 'static) {
    let _ = std::thread::Builder::new().name(name.to_string()).stack_size(1024 * 1024).spawn(f);
}

/// Runs [f] on a background thread, then [done] with its result on the window's thread.
pub fn bg_then<T: Send + 'static>(name: &str, f: impl FnOnce() -> T + Send + 'static, done: impl FnOnce(T) + Send + 'static) {
    bg(name, move || {
        let v = f();
        ui(move || done(v));
    });
}

/// After [ms] milliseconds, on the window's thread.
pub fn later(ms: u64, f: impl FnOnce() + 'static) {
    slint::Timer::single_shot(Duration::from_millis(ms), f);
}

/// The little message at the bottom of the window ("Added to Favorite Songs").
pub fn snack(text: impl Into<String>) {
    SNACK.with(|s| *s.borrow_mut() = Some(text.into()));
    notify(changed::SNACK);
}

pub fn take_snack() -> Option<String> {
    SNACK.with(|s| s.borrow_mut().take())
}

/// A counting gate: at most N at a time (downloads, covers).
pub struct Gate {
    n: std::sync::Mutex<usize>,
    cv: std::sync::Condvar,
}

impl Gate {
    pub const fn new(n: usize) -> Self {
        Gate { n: std::sync::Mutex::new(n), cv: std::sync::Condvar::new() }
    }
    pub fn run<T>(&self, f: impl FnOnce() -> T) -> T {
        {
            let mut n = self.n.lock().unwrap();
            while *n == 0 {
                n = self.cv.wait(n).unwrap();
            }
            *n -= 1;
        }
        let out = f();
        *self.n.lock().unwrap() += 1;
        self.cv.notify_one();
        out
    }
}
