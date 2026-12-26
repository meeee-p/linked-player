//! Dialogs: one card over the dimmed window. Each one is a struct with what it's about, and says
//! what its buttons and rows do ([Dialog]); [Card] is how it looks (dialogs.slint draws it by kind).

mod color;
mod history;
mod missing;
mod music;
mod playlist;
mod tags;

pub use color::group_color;
pub use history::sync_history;
pub use missing::missing_songs;
pub use music::{add_music, add_to_playlist, pick_artist};
pub use playlist::{delete_playlist, edit_playlist, new_playlist, rename_group};
pub use tags::edit_info;

use super::lazy_list::{Cover, LazyList, LazyRow};
use super::{action, copy, icon, list, ss, with_ui};
use crate::core::audio_format;
use crate::model::StreamQuality;
use crate::player::{self, Source};
use crate::runtime::snack;
use crate::{equalizer, store};
use crate::{Action, DialogKind, Item, Mark, RowKind, Ui};
use slint::SharedString;
use std::any::Any;
use std::cell::{Cell, RefCell};
use std::rc::Rc;

/// What a dialog does. Its methods may close it or open another: it's set aside while one runs.
trait Dialog: Any {
    /// It was closed, with its right-hand button (or Enter) when [ok].
    fn done(self: Box<Self>, _ok: bool, _typed: Typed) {}
    /// A row of its list was clicked.
    fn row(&mut self, _i: usize) -> After {
        After::Stay
    }
    /// A button in a row was clicked ([second]: the one before it).
    fn row_button(&mut self, _i: usize, _second: bool) -> After {
        After::Stay
    }
    /// One of its extra buttons, at the bottom left.
    fn action(&mut self, _id: &str) -> After {
        After::Stay
    }
    fn search(&mut self, _text: &str) {}
    fn cover_arrived(&mut self) {}
}

/// What's in the dialog's text fields.
struct Typed {
    text: String,
    more: String,
}

/// What happens after a click in a dialog.
enum After {
    Stay,
    Close,
    /// Closes, then does this.
    Do(Box<dyn FnOnce()>),
}

fn then(f: impl FnOnce() + 'static) -> After {
    After::Do(Box::new(f))
}

/// How a dialog looks, and what's in it when it opens.
struct Card {
    /// "name", "confirm", "text", "list", "edit-playlist", "color", "tags" or "eq-import".
    kind: DialogKind,
    title: String,
    text: String,
    /// The right-hand button; "" for none.
    ok: &'static str,
    danger: bool,
    cancel: &'static str,
    /// A list's search box.
    search: bool,
    placeholder: String,
    input: String,
    input2: String,
    actions: Vec<Action>,
}

impl Default for Card {
    fn default() -> Self {
        Card {
            kind: DialogKind::None,
            title: String::new(),
            text: String::new(),
            ok: "OK",
            danger: false,
            cancel: "Cancel",
            search: false,
            placeholder: String::new(),
            input: String::new(),
            input2: String::new(),
            actions: Vec::new(),
        }
    }
}

/// A row in a dialog's list.
#[derive(Clone)]
struct PickRow {
    item: Item,
    cover: Cover,
}

fn pick_row(title: &str, subtitle: &str) -> PickRow {
    PickRow { item: Item { kind: RowKind::Pick, title: ss(title), subtitle: ss(subtitle), ..Default::default() }, cover: Cover::None }
}

impl PickRow {
    fn mark(self, mark: Mark) -> PickRow {
        PickRow { item: Item { mark, ..self.item }, ..self }
    }
    fn cover(self, cover: Cover) -> PickRow {
        PickRow { cover, ..self }
    }
    /// An artist's cover is round.
    fn round(self) -> PickRow {
        PickRow { item: Item { round: true, ..self.item }, ..self }
    }
    fn button(self, label: &str, enabled: bool) -> PickRow {
        PickRow { item: Item { detail: ss(label), dimmed: !enabled, ..self.item }, ..self }
    }
    fn second_button(self, label: &str) -> PickRow {
        PickRow { item: Item { track: ss(label), ..self.item }, ..self }
    }
}

impl LazyRow for PickRow {
    type Context = ();

    fn item(&self, i: usize, list: &LazyList<PickRow>) -> Item {
        Item { image: list.cover(i, &self.cover), ..self.item.clone() }
    }
}

thread_local! {
    static OPEN: RefCell<Option<Box<dyn Dialog>>> = const { RefCell::new(None) };
    /// Which dialog is open, counting them: something that was looked up for one that's closed by
    /// now doesn't land in the next.
    static SERIAL: Cell<u32> = const { Cell::new(0) };
    static ROWS: Rc<LazyList<PickRow>> = Rc::default();
}

/// Opens a dialog; its number, for [update].
fn show(d: impl Dialog, card: Card) -> u32 {
    set_rows(Vec::new());
    with_ui(|ui| {
        ui.set_dialog_title(ss(card.title));
        ui.set_dialog_text(ss(card.text));
        ui.set_dialog_ok(ss(card.ok));
        ui.set_dialog_ok_enabled(true);
        ui.set_dialog_danger(card.danger);
        ui.set_dialog_cancel(ss(card.cancel));
        ui.set_dialog_has_search(card.search);
        ui.set_dialog_placeholder(ss(card.placeholder));
        ui.set_dialog_input(ss(card.input));
        ui.set_dialog_input2(ss(card.input2));
        ui.set_dialog_list_label(SharedString::default());
        ui.set_dialog_actions(list(card.actions));
        ui.set_dialog(card.kind);
    });
    OPEN.set(Some(Box::new(d)));
    SERIAL.set(SERIAL.get() + 1);
    SERIAL.get()
}

fn set_rows(rows: Vec<PickRow>) {
    ROWS.with(|list| list.set(rows, ()));
}

fn close() {
    OPEN.take();
    set_rows(Vec::new());
    with_ui(|ui| ui.set_dialog(DialogKind::None));
}

/// Changes dialog [serial], if it's still the open one.
fn update<D: Dialog>(serial: u32, f: impl FnOnce(&mut D)) {
    if SERIAL.get() != serial {
        return;
    }
    OPEN.with_borrow_mut(|d| {
        if let Some(d) = d.as_deref_mut().and_then(|d| (d as &mut dyn Any).downcast_mut()) {
            f(d);
        }
    });
}

fn call(f: impl FnOnce(&mut dyn Dialog) -> After) {
    let Some(mut d) = OPEN.take() else { return };
    match f(&mut *d) {
        After::Stay => OPEN.set(Some(d)),
        After::Close => close(),
        After::Do(f) => {
            close();
            f();
        }
    }
}

fn done(ok: bool) {
    let typed = with_ui(|ui| Typed { text: ui.get_dialog_input().trim().to_string(), more: ui.get_dialog_input2().to_string() });
    let d = OPEN.take();
    close();
    if let (Some(d), Some(typed)) = (d, typed) {
        d.done(ok, typed);
    }
}

pub fn cover_arrived(key: &str) {
    ROWS.with(|list| list.cover_arrived(key));
    OPEN.with_borrow_mut(|d| {
        if let Some(d) = d {
            d.cover_arrived();
        }
    });
}

pub fn start(ui: &Ui) {
    ui.set_dialog_list(ROWS.with(|list| list.clone().model()));
    ui.on_dialog_done(done);
    ui.on_dialog_row(|i| call(|d| d.row(i as usize)));
    ui.on_dialog_row_button(|i, second| call(|d| d.row_button(i as usize, second)));
    ui.on_dialog_action(|id| call(|d| d.action(&id)));
    ui.on_dialog_search(|text| {
        call(|d| {
            d.search(&text);
            After::Stay
        })
    });
    color::start(ui);
    tags::start(ui);
}

// ---------------- Simple ones ----------------

struct Name<F>(F);

impl<F: FnOnce(String) + 'static> Dialog for Name<F> {
    fn done(self: Box<Self>, ok: bool, typed: Typed) {
        if ok && !typed.text.is_empty() {
            (self.0)(typed.text);
        }
    }
}

/// Asks for a name (new playlist, save Up Next).
pub fn name(title: &str, initial: &str, done: impl FnOnce(String) + 'static) {
    show(Name(done), Card { kind: DialogKind::Name, title: title.into(), input: initial.into(), placeholder: "Name".into(), ..Default::default() });
}

struct Confirm<F>(F);

impl<F: FnOnce() + 'static> Dialog for Confirm<F> {
    fn done(self: Box<Self>, ok: bool, _: Typed) {
        if ok {
            (self.0)();
        }
    }
}

pub fn confirm(title: &str, text: &str, ok: &'static str, done: impl FnOnce() + 'static) {
    show(Confirm(done), Card { kind: DialogKind::Confirm, title: title.into(), text: text.into(), ok, danger: true, ..Default::default() });
}

/// "Linked Player crashed last time", with the details to copy. The file goes once it's been seen.
struct Crash(String);

impl Dialog for Crash {
    fn done(self: Box<Self>, _: bool, _: Typed) {
        store::delete("last_crash.txt");
    }
    fn action(&mut self, _: &str) -> After {
        if copy(self.0.clone()) {
            snack("Copied");
        }
        After::Stay
    }
}

pub fn crash_report() {
    let Ok(text) = std::fs::read_to_string(store::file("last_crash.txt")) else { return };
    let title = "Linked Player crashed last time".into();
    let card = Card { kind: DialogKind::Text, title, text: text.clone(), ok: "Close", cancel: "", actions: vec![action("copy", "Copy details", icon::NONE)], ..Default::default() };
    show(Crash(text), card);
}

/// Something to read.
struct Text;

impl Dialog for Text {}

/// What's known about the playing song's sound.
pub fn quality() {
    let lines = player::with(|p| {
        let song = p.current()?;
        let playable = p.playable.as_ref()?;
        let from = &playable.song;
        // What YouTube sends is only known once it plays ("Decoded").
        let codec = (!from.is_youtube()).then(|| audio_format::codec(&from.suffix, from.bit_depth, from.bit_rate));
        let mut lines: Vec<String> = codec.iter().map(|c| audio_format::describe(c)).collect();
        let known = [
            (from.bit_rate > 0, format!("Bit rate: {} kbps", from.bit_rate)),
            (from.sample_rate > 0, format!("Sample rate: {} Hz", from.sample_rate)),
            (from.bit_depth > 0, format!("Bit depth: {}-bit", from.bit_depth)),
            (!p.format_info.is_empty(), format!("Decoded: {}", p.format_info)),
            (!p.output_info.is_empty(), format!("To the device: {}", p.output_info)),
            (from.id != song.id, "This PC's copy is compressed, so the server's lossless copy is playing.".into()),
        ];
        lines.extend(known.into_iter().filter(|(known, _)| *known).map(|(_, text)| text));
        let source = match playable.source {
            Source::Streaming if playable.quality == Some(StreamQuality::Original) => "Streaming the original file.",
            Source::Streaming => "Streaming as MP3 (the server converts it).",
            Source::YouTube => "Streaming from YouTube Music, through your server.",
            Source::Downloaded => "Playing the downloaded file.",
            Source::Local => "Playing the file on this PC.",
        };
        lines.push(source.into());
        if p.bit_perfect {
            lines.push("Bit-perfect: the app has the device to itself (WASAPI exclusive) and sends the samples untouched.".into());
        }
        Some(lines.join("\n"))
    });
    if let Some(text) = lines {
        show(Text, Card { kind: DialogKind::Text, title: "Audio Quality".into(), text, cancel: "", ..Default::default() });
    }
}

struct EqImport;

impl Dialog for EqImport {
    fn done(self: Box<Self>, ok: bool, typed: Typed) {
        if ok {
            match equalizer::import_parametric(&typed.more, &typed.text) {
                0 => snack("No filters found"),
                n => snack(format!("Loaded {n} filters")),
            }
        }
    }
}

pub fn eq_import() {
    let text = "Paste the profile text (Preamp and Filter lines from AutoEq, Equalizer APO or PEQdB).".into();
    show(EqImport, Card { kind: DialogKind::EqImport, title: "Headphone EQ Profile".into(), text, ok: "Use", ..Default::default() });
}
