//! Songs picked on a page, in the order they were picked (the order they link in): the bar at the
//! bottom, and the menu for all of them.

use super::menus::{self, MenuItem};
use super::{action, dialogs, icon, list, nav, ss, with_ui};
use crate::app::{self, FAVORITES};
use crate::model::{count, SongRef};
use crate::player;
use crate::{Action, Ui};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};

#[derive(Default)]
struct State {
    picked: Vec<String>,
    /// The last song clicked (its place in the page's songs), where Shift+click starts from.
    anchor: Option<usize>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::default();
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with_borrow_mut(f)
}

pub fn count_picked() -> usize {
    with(|s| s.picked.len())
}

pub fn has(id: &str) -> bool {
    with(|s| s.picked.iter().any(|x| x == id))
}

/// Each picked song's place in the order they were picked.
pub fn order() -> HashMap<String, usize> {
    with(|s| s.picked.iter().enumerate().map(|(i, id)| (id.clone(), i)).collect())
}

/// Nothing picked, without drawing anything again.
pub fn forget() {
    STATE.take();
}

pub fn clear() {
    forget();
    nav::refresh_context();
}

/// Only what's still among [songs] stays picked.
pub fn keep(songs: &[SongRef]) {
    with(|s| {
        if !s.picked.is_empty() {
            let here: HashSet<&str> = songs.iter().map(|x| x.id.as_str()).collect();
            s.picked.retain(|id| here.contains(id.as_str()));
        }
    });
}

/// A click on the song at [pos] of the page: like the phones' selection mode, each click adds a song
/// or takes it out. Shift+click adds everything between.
pub fn click(songs: &[SongRef], pos: usize, shift: bool) {
    let Some(song) = songs.get(pos) else { return };
    with(|s| match s.anchor.filter(|_| shift) {
        Some(from) => {
            for x in &songs[from.min(pos)..=from.max(pos).min(songs.len() - 1)] {
                if !s.picked.contains(&x.id) {
                    s.picked.push(x.id.clone());
                }
            }
        }
        None => match s.picked.iter().position(|id| *id == song.id) {
            Some(at) => {
                s.picked.remove(at);
            }
            None => {
                s.picked.push(song.id.clone());
                s.anchor = Some(pos);
            }
        },
    });
    nav::refresh_context();
}

// ---------------- What can be done with them ----------------

#[derive(Clone, Copy, PartialEq)]
enum Do {
    Link,
    PlayNext,
    AddTo,
    Favorite,
    Remove,
}

/// The songs, in the order they were picked, and the list they're in. They aren't picked any more after.
fn take() -> (Vec<SongRef>, Option<String>) {
    let (songs, list) = nav::songs();
    let by_id: HashMap<&str, &SongRef> = songs.iter().map(|x| (x.id.as_str(), x)).collect();
    let picked = with(|s| s.picked.iter().filter_map(|id| by_id.get(id.as_str()).map(|x| (*x).clone())).collect());
    clear();
    (picked, list)
}

fn run(what: Do) {
    let (songs, list) = take();
    let ids = || songs.iter().map(|s| s.id.clone());
    match what {
        Do::Link => app::with_mut(|a| a.link(&ids().collect::<Vec<_>>(), list.as_deref())),
        Do::PlayNext => player::play_next(app::with(|a| a.with_groups(&songs, list.as_deref()))),
        Do::AddTo => dialogs::add_to_playlist(songs),
        Do::Favorite => app::with_mut(|a| a.set_favorite(&songs, true)),
        Do::Remove => {
            if let Some(list) = &list {
                app::with_mut(|a| a.remove_from_playlist(list, &ids().collect()));
            }
        }
    }
}

/// They're in a playlist (Favorite Songs has no links of its own, and removes with its stars).
fn in_playlist() -> bool {
    nav::with_page(|p| p.playlist_id.as_deref().is_some_and(|id| id != FAVORITES))
}

fn link_label(in_playlist: bool) -> &'static str {
    if in_playlist { "Link in Playlist" } else { "Link" }
}

const BAR: [(&str, Do); 5] = [("link", Do::Link), ("next", Do::PlayNext), ("add", Do::AddTo), ("favorite", Do::Favorite), ("remove", Do::Remove)];

pub fn refresh_bar() {
    let n = count_picked();
    with_ui(|ui| {
        ui.set_selection_count(n as i32);
        if n == 0 {
            return;
        }
        let in_playlist = in_playlist();
        ui.set_selection_title(ss(format!("{} selected", count(n, "song"))));
        ui.set_selection_note(ss(if n < 2 {
            "Click more songs, in the order they should play, to link them."
        } else {
            "They'll link in the order you picked them."
        }));
        let actions = BAR.iter().filter(|(_, what)| *what != Do::Remove || in_playlist).map(|(id, what)| match what {
            Do::Link => Action { enabled: n >= 2, ..action(id, link_label(in_playlist), icon::LINK) },
            Do::PlayNext => action(id, "Play Next", icon::PLAYLIST_PLAY),
            Do::AddTo => action(id, "Add to Playlist…", icon::PLAYLIST_ADD),
            Do::Favorite => action(id, "Favorite", icon::STAR_BORDER),
            Do::Remove => action(id, "Remove", icon::REMOVE),
        });
        ui.set_selection_actions(list(actions));
    });
}

/// The bar's actions as a right-click menu, for a picked song.
pub fn menu() -> Vec<MenuItem> {
    let (n, in_playlist) = (count_picked(), in_playlist());
    let item = |icon, label: &str, what| menus::item(icon, label, move || run(what));
    let mut m = Vec::new();
    if in_playlist {
        m.push(item(icon::REMOVE, &format!("Remove {n} Songs from Playlist"), Do::Remove));
    }
    m.push(item(icon::PLAYLIST_ADD, &format!("Add {n} Songs to Playlist…"), Do::AddTo));
    m.push(item(icon::PLAYLIST_PLAY, "Play Next", Do::PlayNext));
    m.push(item(icon::STAR_BORDER, "Favorite", Do::Favorite));
    m.push(item(icon::LINK, link_label(in_playlist), Do::Link));
    m
}

pub fn start(ui: &Ui) {
    ui.on_selection_cleared(clear);
    ui.on_selection_action(|id| {
        if let Some((_, what)) = BAR.iter().find(|(x, _)| *x == id.as_str()) {
            run(*what);
        }
    });
}
