//! Playlists: a new one, editing one's name, words and image, deleting it; and naming a linked group.

use super::super::lazy_list::Cover;
use super::super::{action, icon, nav, with_ui, Route};
use super::{confirm, name, show, then, After, Card, Dialog, Typed};
use crate::app::{self, GroupAt};
use crate::artwork;
use crate::core::linked;
use crate::model::Playlist;
use crate::runtime::snack;
use crate::DialogKind;

pub fn new_playlist() {
    name("New Playlist", "", |n| {
        let id = app::with_mut(|a| a.create_playlist(&n, &[]));
        nav::root(Route::Playlist(id));
    });
}

pub fn delete_playlist(id: String) {
    let Some(name) = app::with(|a| a.playlist(&id).map(|p| p.name.clone())) else { return };
    let text = "The songs stay in your library. Only the playlist (and its links) is removed, on every device.";
    confirm(&format!("Delete “{name}”?"), text, "Delete", move || {
        nav::root(Route::Recent);
        app::with_mut(|a| a.delete_playlist(&id));
    });
}

// ---------------- Editing one ----------------

struct Edit {
    /// The playlist as it is, with the image picked here.
    playlist: Playlist,
    image_changed: bool,
}

pub fn edit_playlist(id: String) {
    let Some(playlist) = app::with(|a| a.playlist(&id).cloned()) else { return };
    let card = Card {
        kind: DialogKind::EditPlaylist,
        title: "Edit Playlist".into(),
        ok: "Save",
        input: playlist.name.clone(),
        input2: playlist.description.clone(),
        ..Default::default()
    };
    let d = Edit { playlist, image_changed: false };
    d.preview();
    show(d, card);
}

impl Edit {
    fn preview(&self) {
        let own = self.playlist.art.is_some();
        let image = if own {
            artwork::playlist_image(&self.playlist, 200)
        } else {
            let first = app::with(|a| self.playlist.song_ids.iter().find_map(|id| a.song(id)));
            Cover::of(first.as_slice(), 200).load().ok()
        };
        with_ui(|ui| {
            ui.set_dialog_image(image.unwrap_or_default());
            ui.set_dialog_own_image(own);
        });
    }

    fn pick_image(&mut self, art: Option<String>) {
        self.playlist.art = art;
        self.image_changed = true;
        self.preview();
    }
}

impl Dialog for Edit {
    fn action(&mut self, id: &str) -> After {
        if id == "first" {
            self.pick_image(None);
        } else if let Some(path) = rfd::FileDialog::new().set_title("Choose an image").add_filter("Images", &["jpg", "jpeg", "png", "webp"]).pick_file() {
            match artwork::playlist_art_from_file(&path) {
                Some(art) => self.pick_image(Some(art)),
                None => snack("That image couldn't be read"),
            }
        }
        After::Stay
    }

    fn done(self: Box<Self>, ok: bool, typed: Typed) {
        if ok {
            let Edit { playlist: p, image_changed } = *self;
            app::with_mut(|a| a.edit_playlist(&p.id, &typed.text, &typed.more, image_changed.then_some(p.art)));
        }
    }

    fn cover_arrived(&mut self) {
        self.preview();
    }
}

// ---------------- A linked group's name ----------------

/// Its own name, or back to the automatic one (made from its songs).
struct Rename(GroupAt);

pub fn rename_group(at: GroupAt) {
    let Some((name, automatic)) = app::with(|a| {
        let g = a.group_at(&at)?;
        let songs = a.songs_for(&g.song_ids);
        let titles: Vec<&str> = songs.iter().map(|s| s.title.as_str()).collect();
        Some((g.name.clone(), linked::auto_name(&titles)))
    }) else {
        return;
    };
    let card = Card {
        kind: DialogKind::Name,
        title: "Rename Linked Group".into(),
        placeholder: automatic,
        ok: "Rename",
        actions: name.iter().map(|_| action("automatic", "Use Automatic Name", icon::NONE)).collect(),
        input: name.unwrap_or_default(),
        ..Default::default()
    };
    show(Rename(at), card);
}

impl Dialog for Rename {
    fn action(&mut self, _: &str) -> After {
        let at = self.0.clone();
        then(move || app::with_mut(|a| a.rename_group(&at, None)))
    }
    fn done(self: Box<Self>, ok: bool, typed: Typed) {
        if ok && !typed.text.is_empty() {
            app::with_mut(|a| a.rename_group(&self.0, Some(&typed.text)));
        }
    }
}
