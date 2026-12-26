//! Menus: how one opens (with a submenu beside it), and the ones for songs, lists and the player.
//! They're the same everywhere, and as on the phones.

use super::{dialogs, icon, list, nav, ss, win, with_ui, Route};
use crate::app::{self, FAVORITES};
use crate::model::{now_ms, SongRef};
use crate::runtime::snack;
use crate::player::Sleep;
use crate::{downloads, player};
use crate::{MenuEntry, Ui};
use slint::ComponentHandle;
use std::cell::RefCell;
use std::collections::HashSet;
use std::rc::Rc;

#[derive(Clone)]
pub struct MenuItem {
    icon: i32,
    label: String,
    checked: bool,
    run: Rc<dyn Fn()>,
    /// A submenu, shown beside this item when the mouse rests on it.
    sub: Vec<MenuItem>,
}

pub fn item(icon: i32, label: impl Into<String>, run: impl Fn() + 'static) -> MenuItem {
    MenuItem { icon, label: label.into(), checked: false, run: Rc::new(run), sub: Vec::new() }
}

/// An item that does something with [what].
pub fn item_for<T: Clone + 'static>(icon: i32, label: impl Into<String>, what: &T, run: impl Fn(T) + 'static) -> MenuItem {
    let what = what.clone();
    item(icon, label, move || run(what.clone()))
}

impl MenuItem {
    pub fn checked(self, on: bool) -> MenuItem {
        MenuItem { checked: on, ..self }
    }

    /// "Remove from Playlist", always first in a menu.
    pub fn is_removal(&self) -> bool {
        self.icon == icon::REMOVE
    }
}

/// A menu of choices, the one in use ticked.
pub fn choices<T: PartialEq + 'static>(all: impl IntoIterator<Item = (T, String)>, current: T, pick: impl Fn(&T) + 'static) -> Vec<MenuItem> {
    let pick = Rc::new(pick);
    all.into_iter()
        .map(|(x, label)| {
            let (on, pick) = (x == current, pick.clone());
            item(icon::NONE, label, move || pick(&x)).checked(on)
        })
        .collect()
}

// ---------------- The open menu ----------------

thread_local! {
    static OPEN: RefCell<Vec<MenuItem>> = const { RefCell::new(Vec::new()) };
}

fn entries(items: &[MenuItem]) -> slint::ModelRc<MenuEntry> {
    list(items.iter().map(|m| MenuEntry { label: ss(&m.label), icon: m.icon, checked: m.checked, sub: !m.sub.is_empty() }))
}

pub fn open(x: f32, y: f32, items: Vec<MenuItem>) {
    if items.is_empty() {
        return;
    }
    with_ui(|ui| {
        ui.set_submenu_of(-1);
        ui.set_menu_entries(entries(&items));
        ui.set_menu_x(x);
        ui.set_menu_y(y);
        ui.set_menu_open(true);
    });
    OPEN.set(items);
}

pub fn close() {
    OPEN.take();
    with_ui(|ui| {
        ui.set_menu_open(false);
        ui.set_submenu_of(-1);
    });
}

/// The mouse rests on item [i]: its submenu opens (any other closes).
fn hover(i: i32) {
    with_ui(|ui| {
        if ui.get_submenu_of() == i {
            return;
        }
        let sub = OPEN.with_borrow(|m| m.get(i as usize).filter(|m| !m.sub.is_empty()).map(|m| entries(&m.sub)));
        ui.set_submenu_of(if sub.is_some() { i } else { -1 });
        ui.set_submenu_entries(sub.unwrap_or_default());
    });
}

fn picked(i: i32) {
    let Some(m) = OPEN.with_borrow(|m| m.get(i as usize).cloned()) else { return };
    if m.sub.is_empty() {
        close();
        (m.run)();
    } else {
        // Clicking shows the submenu, as resting the mouse on it does.
        hover(i);
    }
}

fn sub_picked(i: i32) {
    let Some(of) = with_ui(|ui| ui.get_submenu_of()) else { return };
    let m = OPEN.with_borrow(|m| m.get(of as usize)?.sub.get(i as usize).cloned());
    close();
    if let Some(m) = m {
        (m.run)();
    }
}

pub fn start(ui: &Ui) {
    ui.on_menu_picked(picked);
    ui.on_submenu_picked(sub_picked);
    ui.on_menu_hover(hover);
    ui.on_menu_closed(close);
    ui.on_player_menu(|x, y| {
        let Some((song, list)) = player::with(|p| Some((p.current()?.clone(), p.playlist_id.clone()))) else { return };
        let mut m = song_menu(&song, list.as_deref(), false);
        m.extend(sleep_and_loop(&song, list.as_deref()));
        open(x, y, m);
    });
}

// ---------------- Songs and lists ----------------

fn favorite_item(on: bool, what: &str, run: impl Fn() + 'static) -> MenuItem {
    item(if on { icon::STAR } else { icon::STAR_BORDER }, format!("{}{what}", if on { "Unfavorite" } else { "Favorite" }), run)
}

fn edit_info_item(label: &str, songs: &Vec<SongRef>) -> MenuItem {
    item_for(icon::EDIT, label, songs, dialogs::edit_info)
}

/// A song's menu. [playlist_id]: the list it's shown in.
pub fn song_menu(s: &SongRef, playlist_id: Option<&str>, on_album_page: bool) -> Vec<MenuItem> {
    if s.is_youtube() {
        // It isn't in the library: it can be queued, that's all (`youtube.rs`).
        let alone = vec![s.clone()];
        return vec![item_for(icon::PLAYLIST_PLAY, "Play Next", &alone, player::play_next), item_for(icon::QUEUE, "Add to Queue", &alone, player::add_to_queue)];
    }
    let mut m = Vec::new();
    let playlist = playlist_id.filter(|p| *p != FAVORITES);
    if let Some(pid) = playlist {
        let what = (pid.to_string(), HashSet::from([s.id.clone()]));
        m.push(item_for(icon::REMOVE, "Remove from Playlist", &what, |(pid, ids)| app::with_mut(|a| a.remove_from_playlist(&pid, &ids))));
    }
    let add_to = if playlist.is_none() { "Add to Playlist…" } else { "Add to Another Playlist…" };
    let alone = vec![s.clone()];
    m.push(item_for(icon::PLAYLIST_ADD, add_to, &alone, dialogs::add_to_playlist));
    // Queued with its whole linked group; a linked song can also be queued on its own.
    let with_group = (s.clone(), playlist_id.map(str::to_string));
    let group = |(s, list): (SongRef, Option<String>)| app::with(|a| a.with_group(&s, list.as_deref()));
    m.push(item_for(icon::PLAYLIST_PLAY, "Play Next", &with_group, move |x| player::play_next(group(x))));
    m.push(item_for(icon::QUEUE, "Add to Queue", &with_group, move |x| player::add_to_queue(group(x))));
    let (linked, favorite, server) = app::with(|a| (a.group(&s.id, playlist_id).is_some(), a.is_favorite(&s.id), a.server_song(s)));
    if linked {
        m.push(item_for(icon::QUEUE, "Add Just This Song to Queue", &alone, player::add_to_queue));
    }
    let song = s.clone();
    m.push(favorite_item(favorite, "", move || app::with_mut(|a| a.toggle_favorite(&song))));
    m.push(item_for(icon::RADIO, "Start Radio", s, player::radio));
    if server.is_some_and(|x| downloads::is_downloaded(&x.id)) {
        m.push(item_for(icon::DOWNLOAD_OFF, "Remove Download", &alone, |x| downloads::remove(&x)));
    } else if !s.is_local() {
        m.push(item_for(icon::DOWNLOAD, "Download", &alone, |x| downloads::download(&x)));
    }
    if !on_album_page {
        m.push(item_for(icon::ALBUM, "Go to Album", s, |s| nav::open_album_at(&s.album_id, &s.id)));
    }
    m.push(item_for(icon::PERSON, "Go to Artist", s, |s| nav::open(Route::Artist(s.library_artist().into()))));
    if s.is_local() {
        // Songs on this PC: their tags are written into the files.
        m.push(edit_info_item("Edit Info…", &alone));
    }
    m
}

/// The menu for a whole list (album, playlist, artist).
pub fn list_menu(songs: &Vec<SongRef>) -> Vec<MenuItem> {
    let mut m = vec![
        item_for(icon::PLAYLIST_ADD, "Add to Playlist…", songs, dialogs::add_to_playlist),
        item_for(icon::PLAYLIST_PLAY, "Play Next", songs, player::play_next),
        item_for(icon::QUEUE, "Add to Queue", songs, player::add_to_queue),
    ];
    if !songs.is_empty() {
        let seed = &songs[rand::random_range(0..songs.len())];
        m.push(item_for(icon::RADIO, "Start Radio", seed, player::radio));
    }
    if songs.iter().any(|s| !s.is_local()) {
        m.push(item_for(icon::DOWNLOAD, "Download", songs, |x| downloads::download(&x)));
    }
    m
}

pub fn album_menu(id: &str, songs: &Vec<SongRef>) -> Vec<MenuItem> {
    let mut m = list_menu(songs);
    let album = id.to_string();
    m.push(favorite_item(app::with(|a| a.is_favorite_album(id)), " Album", move || app::with_mut(|a| a.toggle_favorite_album(&album))));
    m.extend(edit_album_item(songs));
    m
}

/// An album that's only on this PC: its tags can be edited.
pub fn edit_album_item(songs: &Vec<SongRef>) -> Option<MenuItem> {
    (!songs.is_empty() && songs.iter().all(|s| s.is_local())).then(|| edit_info_item("Edit Album Info…", songs))
}

pub fn artist_menu(name: &str, songs: &Vec<SongRef>) -> Vec<MenuItem> {
    let mut m = list_menu(songs);
    let artist = name.to_string();
    m.push(favorite_item(app::with(|a| a.is_favorite_artist(name)), " Artist", move || app::with_mut(|a| a.toggle_favorite_artist(&artist))));
    m
}

// ---------------- The player's tools ----------------

/// Sleep timer and A–B loop.
fn sleep_and_loop(song: &SongRef, playlist_id: Option<&str>) -> Vec<MenuItem> {
    let (loop_a, loop_b, sleeping) = player::with(|p| (p.loop_a.is_some(), p.loop_b.is_some(), p.sleep_now()));
    let time = |minutes: i64, label: &str, text: &str| {
        let text = format!("Music will stop in {text}");
        item(icon::BEDTIME, label, move || {
            player::change_sleep(Sleep::At(now_ms() + minutes * 60_000));
            snack(text.clone());
        })
    };
    let mut sleep: Vec<MenuItem> = [15, 30, 45].map(|n| time(n, &format!("{n} Minutes"), &format!("{n} minutes"))).into();
    sleep.push(time(60, "1 Hour", "1 hour"));
    sleep.push(time(90, "1½ Hours", "1½ hours"));
    let after_song = item(icon::BEDTIME, "End of Song", || {
        player::change_sleep(Sleep::EndOfSong);
        snack("Music will stop after this song");
    });
    sleep.push(after_song.checked(sleeping == Sleep::EndOfSong));
    // A linked song: stop when its group is over.
    if let Some(ids) = app::with(|a| a.group(&song.id, playlist_id).map(|g| g.song_ids.clone())).filter(|g| g.len() > 1) {
        let after_group = item_for(icon::LINK, "End of Linked Group", &ids, |ids| {
            player::change_sleep(Sleep::EndOfGroup(ids));
            snack("Music will stop after this linked group");
        });
        sleep.push(after_group.checked(matches!(sleeping, Sleep::EndOfGroup(_))));
    }
    if sleeping != Sleep::Off {
        sleep.push(item(icon::CLOSE, "Turn Off", || {
            player::change_sleep(Sleep::Off);
            snack("Sleep timer off");
        }));
    }
    let mut m = vec![MenuItem { sub: sleep, ..item(icon::BEDTIME, sleep_label(&sleeping), || {}) }];
    let label = if !loop_a { "Loop from Here (A–B)" } else if !loop_b { "End Loop Here" } else { "Turn Off Loop" };
    m.push(item(icon::LOOP, label, player::set_loop_point));
    if loop_a && !loop_b {
        m.push(item(icon::LOOP, "Cancel Loop", player::clear_loop));
    }
    m
}

/// "Sleep Timer", with the time left while one is set.
fn sleep_label(sleep: &Sleep) -> String {
    match sleep {
        Sleep::Off => "Sleep Timer".into(),
        Sleep::At(at) => format!("Sleep Timer · {} min left", ((at - now_ms()).max(0) + 59_999) / 60_000),
        Sleep::EndOfSong => "Sleep Timer · End of Song".into(),
        Sleep::EndOfGroup(_) => "Sleep Timer · End of Group".into(),
    }
}

/// Now Playing or the window is about to change: true if a menu was open (and closed).
pub fn close_if_open() -> bool {
    let open = win().is_some_and(|w| w.global::<Ui>().get_menu_open());
    if open {
        close();
    }
    open
}
