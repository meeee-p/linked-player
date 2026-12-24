//! Dialogs: names, confirmations, Add to Playlist, Add Music, the artist filter, playlist editing,
//! group colors, audio quality, the crash report, Earlier Versions and EQ profiles.

use super::{pages, rebuild_page, root, ss, st, win, Route};
use crate::app::{self, FAVORITES};
use crate::core::sync::SyncData;
use crate::model::{match_key, SongRef};
use crate::runtime::{self, snack};
use crate::{artwork, equalizer, player, store, sync};
use crate::{Action, AppWindow, Item, Swatch, Ui};
use slint::{Color, ComponentHandle, Model, ModelRc, SharedString, VecModel};
use std::cell::RefCell;
use std::collections::HashSet;

const PICK: i32 = 40;
const NEW: i32 = 42;

const PRESETS: [u32; 12] = [
    0xFFFF453A, 0xFFFF9F0A, 0xFFFFD60A, 0xFF30D158, 0xFF63E6E2, 0xFF30B0C7, 0xFF0A84FF, 0xFF5E5CE6, 0xFFAF52DE, 0xFFFF375F, 0xFFAC8E68, 0xFF8E8E93,
];

enum Dialog {
    None,
    Name(Box<dyn FnOnce(String)>),
    Confirm(Box<dyn FnOnce()>),
    /// The songs, and the ids of the playlists listed (a sync can change them meanwhile).
    AddTo(Vec<SongRef>, Vec<String>),
    AddMusic { target: String, in_list: HashSet<String>, picked: Vec<String>, results: Vec<SongRef> },
    Artist { names: Vec<String>, shown: Vec<String> },
    Text { on_close: Option<Box<dyn FnOnce()>>, copy: String },
    Edit { id: String, art: Option<String>, remove: bool },
    Color { group: String, playlist: Option<String>, chosen: Option<i32> },
    EqImport,
    History(History),
    Missing { playlist: String, songs: Vec<Missing> },
    /// Editing the tags of songs on this PC: each field's key, its value when the dialog opened,
    /// and whether the songs differed there (then empty means "keep each song's").
    Tags { songs: Vec<SongRef>, fields: Vec<(&'static str, String, bool)> },
}

/// A playlist song that can't be found, with what's still known about it.
#[derive(Clone, Default)]
struct Missing {
    id: String,
    /// Title, artist and album, from the Last.fm history (a play of it matched to a scrobble).
    name: Option<(String, String, String)>,
    /// Its file path, for a song that was on this PC.
    path: Option<String>,
    plays: usize,
    last_play: i64,
    /// A library song with the same title and artist, to put in its place.
    replace: Option<SongRef>,
}

#[derive(Default)]
struct History {
    days: Option<Vec<(String, String)>>,
    day: Option<(String, String)>,
    then: Option<SyncData>,
    now: SyncData,
    /// What each row restores: Some(None) = Favorite Songs, Some(Some(id)) = a playlist.
    rows: Vec<Option<Option<String>>>,
    error: Option<String>,
}

thread_local! {
    static DIALOG: RefCell<Dialog> = const { RefCell::new(Dialog::None) };
    /// The linked group being renamed (group, playlist), for "Use Automatic Name".
    static RENAMING: RefCell<Option<(String, Option<String>)>> = const { RefCell::new(None) };
    /// What's typed in the tag fields (kept here, not in the model, so typing isn't disturbed).
    static TAG_VALUES: RefCell<Vec<String>> = const { RefCell::new(Vec::new()) };
    /// Rows of the open list whose cover is still loading: its key, the row, the cover.
    static WAITING: RefCell<Vec<(String, usize, pages::Cover)>> = const { RefCell::new(Vec::new()) };
}

fn with<R>(f: impl FnOnce(&mut Dialog) -> R) -> R {
    DIALOG.with(|d| f(&mut d.borrow_mut()))
}

struct Look {
    kind: &'static str,
    title: String,
    text: String,
    ok: String,
    danger: bool,
    cancel: String,
    search: bool,
    placeholder: String,
    input: String,
    input2: String,
    actions: Vec<Action>,
}

impl Default for Look {
    fn default() -> Self {
        Look {
            kind: "",
            title: String::new(),
            text: String::new(),
            ok: "OK".into(),
            danger: false,
            cancel: "Cancel".into(),
            search: false,
            placeholder: String::new(),
            input: String::new(),
            input2: String::new(),
            actions: Vec::new(),
        }
    }
}

fn show(d: Dialog, look: Look) {
    let Some(w) = win() else { return };
    with(|x| *x = d);
    let ui = w.global::<Ui>();
    ui.set_dialog_title(ss(&look.title));
    ui.set_dialog_text(ss(&look.text));
    ui.set_dialog_ok(ss(&look.ok));
    ui.set_dialog_ok_enabled(true);
    ui.set_dialog_danger(look.danger);
    ui.set_dialog_cancel(ss(&look.cancel));
    ui.set_dialog_has_search(look.search);
    ui.set_dialog_placeholder(ss(&look.placeholder));
    ui.set_dialog_input(ss(&look.input));
    ui.set_dialog_input2(ss(&look.input2));
    ui.set_dialog_list_label(SharedString::default());
    ui.set_dialog_actions(ModelRc::new(VecModel::from(look.actions)));
    ui.set_dialog(ss(look.kind));
}

fn close() {
    with(|d| *d = Dialog::None);
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        ui.set_dialog(SharedString::default());
        ui.set_dialog_list(ModelRc::default());
    }
}

fn act(id: &str, label: &str) -> Action {
    Action { id: ss(id), label: ss(label), icon: 0, on: false, drop: false, enabled: true }
}

fn pick_row(i: usize, kind: i32, title: &str, subtitle: &str, mark: i32) -> Item {
    Item { kind, index: i as i32, title: ss(title), subtitle: ss(subtitle), mark, bar: Color::from_argb_encoded(0), ..Default::default() }
}

fn set_list(rows: Vec<Item>) {
    WAITING.with(|x| x.borrow_mut().clear());
    if let Some(w) = win() {
        w.global::<Ui>().set_dialog_list(ModelRc::new(VecModel::from(rows)));
    }
}

/// [set_list] with a cover on each row; the ones still loading are filled in by [cover_arrived].
fn set_list_with_covers(rows: Vec<(Item, pages::Cover)>) {
    let mut waiting = Vec::new();
    let items = rows
        .into_iter()
        .enumerate()
        .map(|(i, (mut it, cover))| {
            match pages::image_of(&cover) {
                (Some(img), _) => {
                    it.image = img;
                    it.has_image = true;
                }
                (None, Some(key)) => waiting.push((key, i, cover)),
                (None, None) => {}
            }
            it
        })
        .collect();
    set_list(items);
    WAITING.with(|x| *x.borrow_mut() = waiting);
}

pub fn cover_arrived(key: &str) {
    let rows: Vec<(usize, pages::Cover)> = WAITING.with(|x| {
        let mut x = x.borrow_mut();
        let (here, rest) = std::mem::take(&mut *x).into_iter().partition(|(k, ..)| k == key);
        *x = rest;
        let here: Vec<(String, usize, pages::Cover)> = here;
        here.into_iter().map(|(_, i, c)| (i, c)).collect()
    });
    let Some(w) = win() else { return };
    let list = w.global::<Ui>().get_dialog_list();
    for (i, cover) in rows {
        if let (Some(mut it), (Some(img), _)) = (list.row_data(i), pages::image_of(&cover)) {
            it.image = img;
            it.has_image = true;
            list.set_row_data(i, it);
        }
    }
    if key.ends_with("@200") && with(|d| matches!(d, Dialog::Edit { .. })) {
        edit_preview();
    }
}

// ---------------- Simple ones ----------------

/// Asks for a name (new playlist, save Up Next).
pub fn name(title: &str, initial: &str, done: impl FnOnce(String) + 'static) {
    show(Dialog::Name(Box::new(done)), Look { kind: "name", title: title.into(), input: initial.into(), placeholder: "Name".into(), ..Default::default() });
}

pub fn confirm(title: &str, text: &str, ok: &str, done: impl FnOnce() + 'static) {
    show(Dialog::Confirm(Box::new(done)), Look { kind: "confirm", title: title.into(), text: text.into(), ok: ok.into(), danger: true, ..Default::default() });
}

pub fn text(title: &str, body: &str, copy: bool, on_close: Option<Box<dyn FnOnce()>>) {
    show(
        Dialog::Text { on_close, copy: if copy { body.to_string() } else { String::new() } },
        Look {
            kind: "text",
            title: title.into(),
            text: body.into(),
            ok: if copy { "Close".into() } else { "OK".into() },
            cancel: String::new(),
            actions: if copy { vec![act("copy", "Copy details")] } else { Vec::new() },
            ..Default::default()
        },
    );
}

/// Rename… on a linked group: its own name, or back to the automatic one (made from its songs).
pub fn rename_group(group: String, playlist: Option<String>) {
    let Some(g) = app::with(|a| a.groups_for(playlist.as_deref()).into_iter().find(|g| g.id == group)) else { return };
    let auto = app::with(|a| {
        let songs = a.songs_for(&g.song_ids);
        let titles: Vec<&str> = songs.iter().map(|s| s.title.as_str()).collect();
        crate::core::linked::auto_name(&titles)
    });
    RENAMING.with(|r| *r.borrow_mut() = Some((group.clone(), playlist.clone())));
    let (g2, p2) = (group.clone(), playlist.clone());
    show(
        Dialog::Name(Box::new(move |n| app::with_mut(|a| a.rename_group(&g2, Some(n), p2.as_deref())))),
        Look {
            kind: "name",
            title: "Rename Linked Group".into(),
            input: g.name.clone().unwrap_or_default(),
            placeholder: auto,
            ok: "Rename".into(),
            actions: if g.name.is_some() { vec![act("auto-name", "Use Automatic Name")] } else { Vec::new() },
            ..Default::default()
        },
    );
}

pub fn new_playlist() {
    name("New Playlist", "", |n| {
        let id = app::with_mut(|a| a.create_playlist(&n, &[]));
        root(Route::Playlist(id));
    });
}

pub fn delete_playlist(id: String) {
    let Some(name) = app::with(|a| a.playlist(&id).map(|p| p.name.clone())) else { return };
    confirm(
        &format!("Delete “{name}”?"),
        "The songs stay in your library. Only the playlist (and its links) is removed, on every device.",
        "Delete",
        move || {
            root(Route::Recent);
            app::with_mut(|a| a.delete_playlist(&id));
        },
    );
}

// ---------------- Add to Playlist ----------------

pub fn add_to_playlist(songs: Vec<SongRef>) {
    if songs.is_empty() {
        return;
    }
    let title = if songs.len() == 1 { "Add to Playlist".to_string() } else { format!("Add {} Songs", songs.len()) };
    let lists: Vec<(String, String, usize)> = app::with(|a| a.sorted_playlists().iter().map(|p| (p.id.clone(), p.name.clone(), p.song_ids.len())).collect());
    let ids = lists.iter().map(|l| l.0.clone()).collect();
    show(Dialog::AddTo(songs, ids), Look { kind: "list", title, ok: String::new(), ..Default::default() });
    let mut rows = vec![(pick_row(0, NEW, "New Playlist…", "", 0), pages::Cover::None)];
    for (i, (id, name, n)) in lists.into_iter().enumerate() {
        rows.push((pick_row(i + 1, PICK, &name, &song_count(n), 0), pages::Cover::Playlist(id, 120)));
    }
    set_list_with_covers(rows);
}

fn song_count(n: usize) -> String {
    if n == 1 {
        "1 song".into()
    } else {
        format!("{n} songs")
    }
}

// ---------------- Add Music ----------------

/// Add Music: search the library and tick songs to add, like Apple Music's sheet.
pub fn add_music(target: String) {
    let (title, in_list) = app::with(|a| {
        if target == FAVORITES {
            ("Favorite Songs".to_string(), a.favorite_ids.clone())
        } else {
            let p = a.playlist(&target);
            (p.map(|p| p.name.clone()).unwrap_or_default(), p.map(|p| p.song_ids.iter().cloned().collect()).unwrap_or_default())
        }
    });
    show(
        Dialog::AddMusic { target, in_list, picked: Vec::new(), results: Vec::new() },
        Look { kind: "list", title: format!("Add to “{title}”"), ok: "Add".into(), search: true, placeholder: "Songs, artists, albums".into(), ..Default::default() },
    );
    music_results("");
}

fn music_results(query: &str) {
    let q = query.trim().to_lowercase();
    let results: Vec<SongRef> = app::with(|a| {
        if q.is_empty() {
            a.recently_added().into_iter().take(60).collect()
        } else {
            a.songs
                .iter()
                .filter(|s| s.title.to_lowercase().contains(&q) || s.artist.to_lowercase().contains(&q) || s.album.to_lowercase().contains(&q))
                .take(200)
                .cloned()
                .collect()
        }
    });
    with(|d| {
        if let Dialog::AddMusic { results: r, .. } = d {
            *r = results;
        }
    });
    if let Some(w) = win() {
        w.global::<Ui>().set_dialog_list_label(ss(if q.is_empty() { "Recently Added" } else { "Results" }));
    }
    music_rows();
}

fn music_rows() {
    let (rows, picked) = with(|d| match d {
        Dialog::AddMusic { in_list, picked, results, .. } => {
            let rows: Vec<(SongRef, bool, bool)> = results.iter().map(|s| (s.clone(), in_list.contains(&s.id), picked.contains(&s.id))).collect();
            (rows, picked.len())
        }
        _ => (Vec::new(), 0),
    });
    let items = rows
        .iter()
        .enumerate()
        .map(|(i, (s, already, on))| {
            let sub = if *already { "Already in the list".to_string() } else { format!("{} · {}", s.artist, s.album) };
            (pick_row(i, PICK, &s.title, &sub, if *already { 3 } else if *on { 2 } else { 1 }), pages::Cover::Song(s.clone(), 120))
        })
        .collect();
    set_list_with_covers(items);
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        ui.set_dialog_ok(ss(&if picked == 0 { "Add".to_string() } else { format!("Add {picked}") }));
        ui.set_dialog_ok_enabled(picked > 0);
    }
}

// ---------------- Songs → one artist ----------------

pub fn pick_artist() {
    let names: Vec<String> = app::with(|a| {
        let mut seen = HashSet::new();
        let mut v: Vec<String> = a.songs.iter().map(|s| s.library_artist().to_string()).filter(|n| !n.trim().is_empty() && seen.insert(match_key(n))).collect();
        v.sort_by_key(|n| match_key(n));
        v
    });
    show(
        Dialog::Artist { names, shown: Vec::new() },
        Look { kind: "list", title: "Show One Artist".into(), ok: String::new(), search: true, placeholder: "Find an artist".into(), ..Default::default() },
    );
    artist_results("");
}

fn artist_results(query: &str) {
    let q = query.trim().to_lowercase();
    let shown = with(|d| match d {
        Dialog::Artist { names, shown } => {
            *shown = names.iter().filter(|n| q.is_empty() || n.to_lowercase().contains(&q)).take(300).cloned().collect();
            shown.clone()
        }
        _ => Vec::new(),
    });
    set_list(shown.iter().enumerate().map(|(i, n)| pick_row(i, PICK, n, "", 4)).collect());
}

// ---------------- Edit a playlist ----------------

pub fn edit_playlist(id: String) {
    let Some(p) = app::with(|a| a.playlist(&id).cloned()) else { return };
    show(
        Dialog::Edit { id, art: None, remove: false },
        Look { kind: "edit-playlist", title: "Edit Playlist".into(), ok: "Save".into(), input: p.name.clone(), input2: p.description.clone(), ..Default::default() },
    );
    edit_preview();
}

fn edit_preview() {
    let Some((id, art, remove)) = with(|d| match d {
        Dialog::Edit { id, art, remove } => Some((id.clone(), art.clone(), *remove)),
        _ => None,
    }) else {
        return;
    };
    let Some(mut p) = app::with(|a| a.playlist(&id).cloned()) else { return };
    if remove {
        p.art = None;
    } else if art.is_some() {
        p.art = art;
    }
    let own = p.art.is_some();
    let img = if own {
        artwork::playlist_image(&p, 200)
    } else {
        app::with(|a| p.song_ids.iter().find_map(|x| a.song(x))).and_then(|s| artwork::cover(&s, 200))
    };
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        ui.set_dialog_has_image(img.is_some() && own);
        ui.set_dialog_image(img.unwrap_or_default());
    }
}

// ---------------- Group colors ----------------

pub fn group_color(group: String, playlist: Option<String>) {
    let group_id = group.clone();
    let playlist_id = playlist.clone();
    let songs = app::with(|a| a.groups_for(playlist.as_deref()).into_iter().find(|g| g.id == group).map(|g| a.songs_for(&g.song_ids)).unwrap_or_default());
    let current = app::with(|a| a.groups_for(playlist.as_deref()).into_iter().find(|g| g.id == group).and_then(|g| g.color));
    show(
        Dialog::Color { group, playlist, chosen: current },
        Look {
            kind: "color",
            title: "Group color".into(),
            ok: "Done".into(),
            input: current.map(crate::core::linked::hex_format).unwrap_or_default(),
            actions: vec![act("auto", "Automatic")],
            ..Default::default()
        },
    );
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        let presets: Vec<Swatch> = PRESETS.iter().map(|c| Swatch { color: Color::from_argb_encoded(*c), argb: *c as i32 }).collect();
        ui.set_dialog_presets(ModelRc::new(VecModel::from(presets)));
        ui.set_dialog_swatches(ModelRc::new(VecModel::from(Vec::<Swatch>::new())));
        let size = 340;
        let px = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::clone_from_slice(&crate::color::wheel(size), size, size);
        ui.set_dialog_wheel(slint::Image::from_rgba8(px));
        // No color picked: the preview shows the automatic one (cover or accent).
        let auto = app::with(|a| a.groups_for(playlist_id.as_deref()).into_iter().find(|g| g.id == group_id).map(|g| super::pages::group_color(a, &g)));
        // The wheel starts at the color the group shows now.
        set_wheel(current.map(|c| c as u32).or(auto.map(|c| c.as_argb_encoded())).unwrap_or(PRESETS[1]));
        ui.set_dialog_color(current.map(|c| Color::from_argb_encoded(c as u32)).or(auto).unwrap_or(Color::from_argb_encoded(0)));
    }
    // Colors from the group's covers, once they're read.
    crate::artwork::cover_colors(&songs, move |colors| {
        let still_open = with(|d| matches!(d, Dialog::Color { group: g, .. } if *g == group_id));
        if let (true, Some(w)) = (still_open, win()) {
            let list: Vec<Swatch> = colors.iter().map(|c| Swatch { color: Color::from_argb_encoded(*c), argb: *c as i32 }).collect();
            w.global::<Ui>().set_dialog_swatches(ModelRc::new(VecModel::from(list)));
        }
    });
}

/// Picks [argb] in the color dialog: the preview, the hex code and the wheel follow.
fn choose_color(argb: i32) {
    set_chosen(argb);
    set_wheel(argb as u32);
    if let Some(w) = win() {
        w.global::<Ui>().set_dialog_input(ss(&crate::core::linked::hex_format(argb)));
    }
}

fn set_chosen(argb: i32) {
    with(|d| {
        if let Dialog::Color { chosen, .. } = d {
            *chosen = Some(argb);
        }
    });
    if let Some(w) = win() {
        w.global::<Ui>().set_dialog_color(Color::from_argb_encoded(argb as u32));
    }
}

thread_local! {
    /// The color wheel's hue, saturation and brightness while the color dialog is open.
    static WHEEL: std::cell::Cell<(f32, f32, f32)> = const { std::cell::Cell::new((0.0, 0.0, 1.0)) };
}

/// Moves the wheel's spot and brightness to [argb] (brightness at least 0.2, like the slider).
fn set_wheel(argb: u32) {
    let (h, s, v) = crate::color::to_hsb(argb);
    show_wheel(h, s, v.max(0.2));
}

fn show_wheel(h: f32, s: f32, v: f32) {
    WHEEL.with(|w| w.set((h, s, v)));
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        let (x, y) = crate::color::wheel_spot(h, s);
        ui.set_dialog_wheel_x(x);
        ui.set_dialog_wheel_y(y);
        ui.set_dialog_bright(v);
    }
}

/// A color from the wheel (or the brightness slider): chosen, with its hex code.
fn wheel_color(h: f32, s: f32, v: f32) {
    show_wheel(h, s, v);
    let argb = crate::color::from_hsb(h, s, v) as i32;
    set_chosen(argb);
    if let Some(w) = win() {
        w.global::<Ui>().set_dialog_input(ss(&crate::core::linked::hex_format(argb)));
    }
}

// ---------------- Audio quality ----------------

pub fn quality() {
    let Some((s, from, q, format, output, source, bit_perfect)) = player::with(|p| {
        p.current().cloned().map(|s| (s.clone(), p.playing_from.clone().unwrap_or(s), p.stream_quality, p.format_info.clone(), p.output_info.clone(), p.source, p.bit_perfect))
    }) else {
        return;
    };
    use crate::core::audio_format;
    let mut lines = vec![audio_format::describe(&audio_format::codec(&from.suffix, from.bit_depth, from.bit_rate))];
    if from.bit_rate > 0 {
        lines.push(format!("Bit rate: {} kbps", from.bit_rate));
    }
    if from.sample_rate > 0 {
        lines.push(format!("Sample rate: {} Hz", from.sample_rate));
    }
    if from.bit_depth > 0 {
        lines.push(format!("Bit depth: {}-bit", from.bit_depth));
    }
    if !format.is_empty() {
        lines.push(format!("Decoded: {format}"));
    }
    if !output.is_empty() {
        lines.push(format!("To the device: {output}"));
    }
    if from.id != s.id {
        lines.push("This PC's copy is compressed, so the server's lossless copy is playing.".into());
    }
    lines.push(match source {
        player::Source::Streaming => {
            if q == Some(crate::model::StreamQuality::Original) {
                "Streaming the original file.".into()
            } else {
                "Streaming as MP3 (the server converts it).".into()
            }
        }
        player::Source::Downloaded => "Playing the downloaded file.".into(),
        player::Source::Local => "Playing the file on this PC.".into(),
    });
    if bit_perfect {
        lines.push("Bit-perfect: the app has the device to itself (WASAPI exclusive) and sends the samples untouched.".into());
    }
    text("Audio Quality", &lines.join("\n"), false, None);
}

/// "Linked Player crashed last time", with the details to copy.
pub fn crash_report() {
    let file = store::file("last_crash.txt");
    let Ok(body) = std::fs::read_to_string(&file) else { return };
    text("Linked Player crashed last time", &body, true, Some(Box::new(move || {
        let _ = std::fs::remove_file(&file);
    })));
}

// ---------------- Earlier Versions ----------------

pub fn sync_history() {
    let Some(c) = app::with(|a| a.server.clone()) else { return };
    let now = sync::last_synced_data(&c);
    show(
        Dialog::History(History { now, ..Default::default() }),
        Look { kind: "list", title: "Earlier Versions".into(), ok: "Done".into(), cancel: String::new(), text: "Looking…".into(), ..Default::default() },
    );
    runtime::bg_then("sync-history", move || sync::history_days(&c), |r| {
        with(|d| {
            if let Dialog::History(h) = d {
                match r {
                    Ok(days) => h.days = Some(days),
                    Err(e) => h.error = Some(e),
                }
            }
        });
        history_rows();
    });
}

fn history_rows() {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let mut items = Vec::new();
    let mut what = Vec::new();
    let shown = with(|d| {
        // Closed while it was still loading: the dialog open now isn't this one.
        let Dialog::History(h) = d else { return None };
        let mut note = h.error.clone().unwrap_or_default();
        let title = match &h.day {
            None => {
                match &h.days {
                    None if h.error.is_none() => note = "Looking…".into(),
                    Some(days) if days.is_empty() => note = "No copies yet. The first sync of each day saves one.".into(),
                    Some(days) => {
                        if note.is_empty() {
                            note = "A copy of your playlists, favorites and links from each day, the last 7 days.".into();
                        }
                        for (i, (_, name)) in days.iter().enumerate() {
                            items.push(pick_row(i, PICK, name, "", 4));
                        }
                    }
                    None => {}
                }
                "Earlier Versions".to_string()
            }
            Some((_, name)) => {
                match &h.then {
                    None if h.error.is_none() => note = "Looking…".into(),
                    None => {}
                    Some(then) => {
                        if note.is_empty() {
                            note = "Restoring puts back the songs a playlist had that day; songs added since stay.".into();
                        }
                        let fav_missing = crate::core::sync_history::missing_favorites(&h.now, then);
                        let detail = format!(
                            "{} then{}",
                            song_count(then.favorites.len()),
                            if fav_missing > 0 { format!(" · {fav_missing} not favorites now") } else { " · all still there".into() }
                        );
                        let mut it = pick_row(0, PICK, "Favorite Songs", &detail, 0);
                        it.detail = ss("Restore");
                        it.dimmed = fav_missing == 0;
                        items.push(it);
                        what.push(Some(None));
                        for p in crate::core::sync_history::compare(&h.now, then) {
                            let state = if p.deleted {
                                "deleted since".to_string()
                            } else if p.missing_now > 0 {
                                format!("{} not in it now", p.missing_now)
                            } else {
                                "all still there".to_string()
                            };
                            let mut it = pick_row(items.len(), PICK, &p.name, &format!("{} then · {state}", song_count(p.songs_then)), 0);
                            it.detail = ss("Restore");
                            it.dimmed = !(p.deleted || p.missing_now > 0);
                            items.push(it);
                            what.push(Some(Some(p.id.clone())));
                        }
                    }
                }
                format!("Sync Data on {name}")
            }
        };
        h.rows = what;
        Some((title, note, h.day.is_some()))
    });
    let Some((title, note, other_days)) = shown else { return };
    ui.set_dialog_title(ss(&title));
    ui.set_dialog_text(ss(&note));
    ui.set_dialog_actions(ModelRc::new(VecModel::from(if other_days { vec![act("days", "Other Days")] } else { Vec::new() })));
    set_list(items);
}

// ---------------- Songs that can't be found ----------------

/// What a playlist's missing songs were (as far as anything still says), each with Remove, and
/// Replace when the library has a song by that name (a file that was retagged or moved).
pub fn missing_songs(playlist: String) {
    let Some((name, ids)) = app::with(|a| a.playlist(&playlist).map(|p| (p.name.clone(), pages::missing_ids(a, &p.song_ids)))) else { return };
    let songs: Vec<Missing> = app::with(|a| {
        ids.iter()
            .map(|id| {
                let plays: Vec<i64> = a.state.plays.iter().filter(|p| p.song == *id).map(|p| p.start).collect();
                Missing {
                    id: id.clone(),
                    path: id.strip_prefix("file:").map(str::to_string),
                    plays: plays.len(),
                    last_play: plays.iter().copied().max().unwrap_or(0),
                    ..Default::default()
                }
            })
            .collect()
    });
    show(
        Dialog::Missing { playlist: playlist.clone(), songs },
        Look {
            kind: "list",
            title: format!("Can't Be Found in “{name}”"),
            ok: "Done".into(),
            cancel: String::new(),
            actions: vec![act("remove-missing", "Remove All")],
            ..Default::default()
        },
    );
    missing_rows();
    ui_list_label("Looking up names…");
    // Names come from the Last.fm history: the scrobble sent when the song was played here.
    let ids2 = ids.clone();
    let starts: Vec<(String, Vec<i64>)> = app::with(|a| ids2.iter().map(|id| (id.clone(), a.state.plays.iter().filter(|p| p.song == *id).map(|p| p.start).collect())).collect());
    let server = app::with(|a| a.server.clone());
    runtime::bg_then(
        "missing-names",
        move || {
            let mut history = crate::lastfm::read_history();
            history.sort_by_key(|h| h.time);
            let mut out = std::collections::HashMap::new();
            for (id, times) in starts {
                for t in times {
                    let at = history.partition_point(|h| h.time < t - 5);
                    if let Some(h) = history.get(at).filter(|h| (h.time - t).abs() <= 5) {
                        out.insert(id.clone(), (h.title.clone(), h.artist.clone(), h.album.clone()));
                        break;
                    }
                }
            }
            // Then the server, which may still know a song whose file went missing.
            if let Some(c) = server {
                let ask: Vec<String> = ids.iter().filter(|id| !id.starts_with("file:") && !out.contains_key(*id)).take(200).cloned().collect();
                for id in ask {
                    if let Some(n) = crate::subsonic::song_name(&c, &id) {
                        out.insert(id, n);
                    }
                }
            }
            out
        },
        move |names| {
            let found = with(|d| {
                let Dialog::Missing { playlist: p, songs } = d else { return false };
                if *p != playlist {
                    return false;
                }
                for m in songs.iter_mut() {
                    if let Some(n) = names.get(&m.id) {
                        m.name = Some(n.clone());
                    }
                }
                true
            });
            if found {
                ui_list_label("");
                find_replacements();
                missing_rows();
            }
        },
    );
}

fn ui_list_label(text: &str) {
    if let Some(w) = win() {
        w.global::<Ui>().set_dialog_list_label(ss(text));
    }
}

/// Library songs with a missing song's title and artist.
fn find_replacements() {
    let wanted: Vec<(usize, String, String)> = with(|d| match d {
        Dialog::Missing { songs, .. } => songs.iter().enumerate().filter_map(|(i, m)| m.name.as_ref().map(|(t, ar, _)| (i, match_key(t), match_key(ar)))).collect(),
        _ => Vec::new(),
    });
    let found: Vec<(usize, SongRef)> = app::with(|a| {
        wanted
            .iter()
            .filter_map(|(i, t, ar)| {
                a.songs.iter().find(|s| match_key(&s.title) == *t && (match_key(&s.artist) == *ar || match_key(s.library_artist()) == *ar)).map(|s| (*i, s.clone()))
            })
            .collect()
    });
    with(|d| {
        if let Dialog::Missing { songs, .. } = d {
            for (i, s) in found {
                if let Some(m) = songs.get_mut(i) {
                    m.replace = Some(s);
                }
            }
        }
    });
}

fn missing_rows() {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let songs = with(|d| match d {
        Dialog::Missing { songs, .. } => songs.clone(),
        _ => Vec::new(),
    });
    let items: Vec<Item> = songs
        .iter()
        .enumerate()
        .map(|(i, m)| {
            let (title, mut sub) = match (&m.name, &m.path) {
                (Some((t, ar, al)), _) => (t.clone(), [ar.clone(), al.clone()].into_iter().filter(|x| !x.is_empty()).collect::<Vec<_>>().join(" · ")),
                (None, Some(path)) => {
                    let p = std::path::Path::new(path);
                    let stem = p.file_stem().map(|x| x.to_string_lossy().to_string()).unwrap_or_else(|| path.clone());
                    (stem, format!("Was on this PC: {}", p.parent().map(|x| x.display().to_string()).unwrap_or_default()))
                }
                (None, None) => ("Unknown song".to_string(), "No longer on your server".to_string()),
            };
            if m.plays > 0 {
                let played = if m.plays == 1 { "played once".to_string() } else { format!("played {} times", m.plays) };
                sub = format!("{sub}{}{played}, last {}", if sub.is_empty() { "" } else { " · " }, crate::core::stats::short_date(m.last_play));
            }
            if let Some(r) = &m.replace {
                sub = format!("In your library: {} · {}", r.album, sub);
            }
            let mut it = pick_row(i, PICK, &title, &sub, 0);
            it.detail = ss("Remove");
            if m.replace.is_some() {
                it.track = ss("Replace");
            }
            it
        })
        .collect();
    let n = items.len();
    ui.set_dialog_text(ss(if n == 0 {
        "Every song in this playlist can be found now."
    } else {
        "Songs that were deleted, moved or retagged on your server or this PC. Their names come from the server (if it still remembers them) or your Last.fm history. Replace swaps in the library's copy; Remove takes them out of the playlist on every device."
    }));
    ui.set_dialog_actions(ModelRc::new(VecModel::from(if n > 1 { vec![act("remove-missing", "Remove All")] } else { Vec::new() })));
    set_list(items);
}

/// Remove or Replace on a missing song.
fn missing_button(i: usize, replace: bool) {
    let picked = with(|d| match d {
        Dialog::Missing { playlist, songs } if i < songs.len() => {
            if replace && songs[i].replace.is_none() {
                return None;
            }
            Some((playlist.clone(), songs.remove(i)))
        }
        _ => None,
    });
    let Some((playlist, m)) = picked else { return };
    match (replace, &m.replace) {
        (true, Some(s)) => app::with_mut(|a| a.replace_in_playlist(&playlist, &m.id, &s.id)),
        _ => app::with_mut(|a| a.remove_from_playlist(&playlist, &HashSet::from([m.id.clone()]))),
    }
    missing_rows();
}

// ---------------- Song info (tags) ----------------

/// Edit Info: the tags of one song on this PC, or the shared ones of several (an album).
pub fn edit_info(songs: Vec<SongRef>) {
    let songs: Vec<SongRef> = songs.into_iter().filter(|s| s.is_local() && s.path.is_some()).collect();
    let Some(first) = songs.first().cloned() else { return };
    let one = songs.len() == 1;
    type Get = fn(&crate::model::Song) -> String;
    let all: [(&'static str, &str, Get); 8] = [
        ("title", "Title", |s| s.title.clone()),
        ("artist", "Artist", |s| s.artist.clone()),
        ("album", "Album", |s| s.album.clone()),
        ("album_artist", "Album Artist", |s| s.album_artist.clone()),
        ("track", "Track", |s| if s.track > 0 { s.track.to_string() } else { String::new() }),
        ("disc", "Disc", |s| if s.disc > 0 { s.disc.to_string() } else { String::new() }),
        ("year", "Year", |s| if s.year > 0 { s.year.to_string() } else { String::new() }),
        ("genre", "Genre", |s| s.genre.clone()),
    ];
    let mut fields = Vec::new();
    let mut rows = Vec::new();
    for (key, label, get) in all {
        if !one && (key == "title" || key == "track") {
            continue;
        }
        let v = get(&first);
        let mixed = songs.iter().any(|s| get(s) != v);
        let value = if mixed { String::new() } else { v };
        let hint = if mixed {
            "Different on each song: leave empty to keep".to_string()
        } else if key == "album_artist" {
            "Same as the artist".to_string()
        } else {
            String::new()
        };
        rows.push(crate::Field { label: ss(label), value: ss(&value), hint: ss(&hint) });
        fields.push((key, value, mixed));
    }
    TAG_VALUES.with(|t| *t.borrow_mut() = fields.iter().map(|f| f.1.clone()).collect());
    let copies = app::with(|a| songs.iter().any(|s| a.server_copy_of_local.contains_key(&s.id)));
    let mut text = if one {
        "Saved into the file on this PC.".to_string()
    } else {
        format!("Saved into all {} files on this PC. Titles and track numbers stay as they are.", songs.len())
    };
    if copies {
        text.push_str(" Your server keeps its own copy: upload your music again to change it there too.");
    }
    let title = if one { format!("Edit “{}”", first.title) } else { format!("Edit “{}”", first.album) };
    show(Dialog::Tags { songs, fields }, Look { kind: "tags", title, text, ok: "Save".into(), ..Default::default() });
    if let Some(w) = win() {
        w.global::<Ui>().set_dialog_fields(ModelRc::new(VecModel::from(rows)));
    }
}

fn save_tags(songs: Vec<SongRef>, fields: Vec<(&'static str, String, bool)>) {
    let typed = TAG_VALUES.with(|t| std::mem::take(&mut *t.borrow_mut()));
    let mut edit = crate::local_music::TagEdit::default();
    for ((key, before, mixed), now) in fields.iter().zip(typed) {
        let now = now.trim().to_string();
        // Unchanged, or left empty where the songs differ: keep.
        if now == before.trim() || (*mixed && now.is_empty()) {
            continue;
        }
        let slot = match *key {
            "title" => &mut edit.title,
            "artist" => &mut edit.artist,
            "album" => &mut edit.album,
            "album_artist" => &mut edit.album_artist,
            "track" => &mut edit.track,
            "disc" => &mut edit.disc,
            "year" => &mut edit.year,
            _ => &mut edit.genre,
        };
        *slot = Some(now);
    }
    if edit.is_empty() {
        return;
    }
    let paths: Vec<String> = songs.iter().filter_map(|s| s.path.clone()).collect();
    let old_album = songs.first().map(|s| s.album_id.clone()).unwrap_or_default();
    snack("Saving…");
    runtime::bg_then(
        "tags",
        move || crate::local_music::write_tags(&paths, &edit),
        move |results| {
            let mut saved = Vec::new();
            let mut failed = Vec::new();
            for (s, r) in songs.iter().zip(results) {
                match r {
                    Ok(song) => saved.push(song),
                    Err(e) => {
                        crate::debug_log::warn("library", &format!("Couldn't save the tags of \"{}\" ({e})", s.title));
                        failed.push(s.title.clone());
                    }
                }
            }
            let new_album = saved.first().map(|s| s.album_id.clone());
            let n = saved.len();
            if n > 0 {
                app::with_mut(|a| {
                    for song in saved {
                        if let Some(x) = a.local_songs.iter_mut().find(|x| x.id == song.id) {
                            *x = std::sync::Arc::new(song);
                        }
                    }
                    a.rebuild_library();
                });
                crate::player::refresh_songs();
                runtime::notify(runtime::changed::LIBRARY);
                crate::debug_log::info("library", &format!("Saved tags into {n} files"));
            }
            if let Some(new) = new_album {
                super::follow_album(&old_album, &new);
            }
            snack(match (n, failed.len()) {
                (_, 0) => "Saved".to_string(),
                (0, 1) => format!("Couldn't save “{}”. Is it open in another app?", failed[0]),
                (0, f) => format!("Couldn't save {f} songs. Are they open in another app?"),
                (_, f) => format!("Saved {n}; {f} couldn't be saved"),
            });
        },
    );
}

pub fn eq_import() {
    show(
        Dialog::EqImport,
        Look {
            kind: "eq-import",
            title: "Headphone EQ Profile".into(),
            text: "Paste the profile text (Preamp and Filter lines from AutoEq, Equalizer APO or PEQdB).".into(),
            ok: "Use".into(),
            ..Default::default()
        },
    );
}

// ---------------- Wiring ----------------

pub fn start(w: &AppWindow) {
    let ui = w.global::<Ui>();
    ui.on_dialog_done(done);
    ui.on_dialog_row(row);
    ui.on_dialog_row_button(|i, which| {
        if with(|d| matches!(d, Dialog::Missing { .. })) {
            missing_button(i.max(0) as usize, which == "button2");
        } else {
            row_button(i)
        }
    });
    ui.on_dialog_search(|t| {
        let is_music = with(|d| matches!(d, Dialog::AddMusic { .. }));
        if is_music {
            music_results(&t);
        } else {
            artist_results(&t);
        }
    });
    ui.on_dialog_action(|id| dialog_action(&id));
    ui.on_dialog_field(|i, t| {
        TAG_VALUES.with(|v| {
            if let Some(x) = v.borrow_mut().get_mut(i.max(0) as usize) {
                *x = t.to_string();
            }
        })
    });
    ui.on_dialog_swatch(|i| {
        let argb = if i >= 1000 {
            PRESETS.get((i - 1000) as usize).copied()
        } else {
            win().and_then(|w| w.global::<Ui>().get_dialog_swatches().row_data(i.max(0) as usize)).map(|s| s.argb as u32)
        };
        if let Some(c) = argb {
            choose_color(c as i32);
        }
    });
    ui.on_dialog_hex(|t| {
        if let Some(v) = crate::core::linked::hex_parse(&t) {
            set_chosen(v);
            set_wheel(v as u32);
        }
    });
    ui.on_dialog_wheel_picked(|dx, dy| {
        let (h, s) = crate::color::wheel_pick(dx, dy);
        let v = WHEEL.with(|w| w.get().2);
        wheel_color(h, s, v);
    });
    ui.on_dialog_bright_changed(|v| {
        let (h, s, _) = WHEEL.with(|w| w.get());
        wheel_color(h, s, v.clamp(0.2, 1.0));
    });
}

fn done(ok: bool) {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let input = ui.get_dialog_input().to_string();
    let input2 = ui.get_dialog_input2().to_string();
    let d = with(|d| std::mem::replace(d, Dialog::None));
    close();
    // The color wheel's picture isn't kept while no dialog shows it.
    ui.set_dialog_wheel(slint::Image::default());
    match d {
        Dialog::Name(f) if ok && !input.trim().is_empty() => f(input.trim().to_string()),
        Dialog::Confirm(f) if ok => f(),
        Dialog::Text { on_close, .. } => {
            if let Some(f) = on_close {
                f()
            }
        }
        Dialog::AddMusic { target, picked, .. } if ok && !picked.is_empty() => {
            let n = picked.len();
            if target == FAVORITES {
                app::with_mut(|a| {
                    let songs = a.songs_for(&picked);
                    a.set_favorite(&songs, true);
                });
                snack(format!("Added {}", song_count(n)));
            } else {
                // add_to_playlist says how many were added.
                app::with_mut(|a| a.add_to_playlist(&target, &picked));
            }
        }
        Dialog::Edit { id, art, remove } if ok => {
            app::with_mut(|a| a.edit_playlist(&id, input.trim(), input2.trim(), art, remove));
        }
        Dialog::Color { group, playlist, chosen } if ok => {
            let current = app::with(|a| a.groups_for(playlist.as_deref()).into_iter().find(|g| g.id == group).and_then(|g| g.color));
            if chosen.is_some() && chosen != current {
                app::with_mut(|a| a.set_group_color(&group, chosen, playlist.as_deref()));
            }
        }
        Dialog::Tags { songs, fields } if ok => save_tags(songs, fields),
        Dialog::EqImport if ok => {
            let n = equalizer::import_parametric(&input2, input.trim());
            snack(if n > 0 { format!("Loaded {n} filters") } else { "No filters found".to_string() });
        }
        _ => {}
    }
}

fn row(i: i32) {
    let i = i.max(0) as usize;
    enum Then {
        Nothing,
        Close,
        AddTo(Vec<SongRef>, Option<String>),
        Music,
        Artist(String),
        Day(String, String),
    }
    let then = with(|d| match d {
        Dialog::AddTo(songs, _) if i == 0 => Then::AddTo(songs.clone(), None),
        Dialog::AddTo(songs, lists) => match lists.get(i - 1) {
            Some(id) => Then::AddTo(songs.clone(), Some(id.clone())),
            None => Then::Nothing,
        },
        Dialog::AddMusic { in_list, picked, results, .. } => {
            if let Some(s) = results.get(i) {
                if !in_list.contains(&s.id) {
                    if let Some(at) = picked.iter().position(|x| *x == s.id) {
                        picked.remove(at);
                    } else {
                        picked.push(s.id.clone());
                    }
                }
            }
            Then::Music
        }
        Dialog::Artist { shown, .. } => match shown.get(i) {
            Some(n) => Then::Artist(n.clone()),
            None => Then::Nothing,
        },
        Dialog::History(h) if h.day.is_none() => match h.days.as_ref().and_then(|d| d.get(i)) {
            Some((id, name)) => Then::Day(id.clone(), name.clone()),
            None => Then::Nothing,
        },
        Dialog::Text { .. } => Then::Close,
        _ => Then::Nothing,
    });
    match then {
        Then::AddTo(songs, None) => {
            close();
            name("New Playlist", "", move |n| {
                let ids: Vec<String> = songs.iter().map(|s| s.id.clone()).collect();
                app::with_mut(|a| {
                    a.create_playlist(&n, &ids);
                });
                snack(format!("Added to “{n}”"));
            });
        }
        Then::AddTo(songs, Some(id)) => {
            close();
            let ids: Vec<String> = songs.iter().map(|s| s.id.clone()).collect();
            // add_to_playlist says how many were added (and how many were already there).
            app::with_mut(|a| a.add_to_playlist(&id, &ids));
        }
        Then::Music => music_rows(),
        Then::Artist(n) => {
            close();
            st(|s| s.filters.songs_artist = Some(n));
            rebuild_page(false);
        }
        Then::Day(id, name) => {
            with(|d| {
                if let Dialog::History(h) = d {
                    h.day = Some((id.clone(), name));
                    h.then = None;
                    h.error = None;
                }
            });
            history_rows();
            let Some(c) = app::with(|a| a.server.clone()) else { return };
            let asked = id.clone();
            runtime::bg_then("sync-history", move || sync::history_day(&c, &id), move |r| {
                with(|d| {
                    if let Dialog::History(h) = d {
                        if h.day.as_ref().map(|x| &x.0) != Some(&asked) {
                            return; // another day was opened meanwhile
                        }
                        match r {
                            Ok(t) => h.then = Some(t),
                            Err(e) => h.error = Some(e),
                        }
                    }
                });
                history_rows();
            });
        }
        Then::Close => close(),
        Then::Nothing => {}
    }
}

fn row_button(i: i32) {
    let picked = with(|d| match d {
        Dialog::History(h) => {
            let what = h.rows.get(i.max(0) as usize).cloned().flatten()?;
            Some((what, h.then.clone()?, h.day.clone().map(|d| d.1).unwrap_or_default()))
        }
        _ => None,
    });
    let Some((what, then, day)) = picked else { return };
    let label = match &what {
        None => "favorite songs".to_string(),
        Some(id) => then.playlists.iter().find(|p| p.id == *id).map(|p| format!("“{}”", p.name)).unwrap_or_else(|| "the playlist".into()),
    };
    close();
    sync::restore(then, what);
    snack(format!("Putting back {label} from {day}…"));
}

fn dialog_action(id: &str) {
    match id {
        "auto-name" => {
            let picked = RENAMING.with(|r| r.borrow_mut().take());
            close();
            if let Some((group, playlist)) = picked {
                app::with_mut(|a| a.rename_group(&group, None, playlist.as_deref()));
            }
        }
        "copy" => {
            let body = with(|d| match d {
                Dialog::Text { copy, .. } => copy.clone(),
                _ => String::new(),
            });
            if let Ok(mut c) = arboard::Clipboard::new() {
                let _ = c.set_text(body);
                snack("Copied");
            }
        }
        "choose" => {
            let Some(path) = rfd::FileDialog::new().set_title("Choose an image").add_filter("Images", &["jpg", "jpeg", "png", "webp"]).pick_file() else { return };
            match artwork::playlist_art_from_file(&path) {
                Some(art) => {
                    with(|d| {
                        if let Dialog::Edit { art: a, remove, .. } = d {
                            *a = Some(art);
                            *remove = false;
                        }
                    });
                    edit_preview();
                }
                None => snack("That image couldn't be read"),
            }
        }
        "first" => {
            with(|d| {
                if let Dialog::Edit { art, remove, .. } = d {
                    *art = None;
                    *remove = true;
                }
            });
            edit_preview();
        }
        "auto" => {
            let d = with(|d| std::mem::replace(d, Dialog::None));
            close();
            if let Dialog::Color { group, playlist, .. } = d {
                app::with_mut(|a| a.set_group_color(&group, None, playlist.as_deref()));
            }
        }
        "remove-missing" => {
            let picked = with(|d| match d {
                Dialog::Missing { playlist, songs } => Some((playlist.clone(), std::mem::take(songs))),
                _ => None,
            });
            let Some((playlist, songs)) = picked else { return };
            let ids: HashSet<String> = songs.iter().map(|m| m.id.clone()).collect();
            let n = ids.len();
            app::with_mut(|a| a.remove_from_playlist(&playlist, &ids));
            close();
            snack(format!("Removed {}", song_count(n)));
        }
        "days" => {
            with(|d| {
                if let Dialog::History(h) = d {
                    h.day = None;
                    h.then = None;
                    h.error = None;
                }
            });
            history_rows();
        }
        _ => {}
    }
}

