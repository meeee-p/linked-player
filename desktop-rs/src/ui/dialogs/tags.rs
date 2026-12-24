//! Edit Info: the tags of one song on this PC, or the shared ones of several (an album).

use super::super::{list, nav, ss, with_ui};
use super::{show, update, Card, Dialog, Typed, SERIAL};
use crate::local_music::{self, TagEdit, TagField};
use crate::model::{Song, SongRef};
use crate::runtime::{self, snack};
use crate::{app, debug_log, player};
use crate::{DialogKind, Field, Ui};
use std::sync::Arc;
use TagField::*;

const FIELDS: [(TagField, &str); 8] =
    [(Title, "Title"), (Artist, "Artist"), (Album, "Album"), (AlbumArtist, "Album Artist"), (Track, "Track"), (Disc, "Disc"), (Year, "Year"), (Genre, "Genre")];

struct Input {
    field: TagField,
    before: String,
    now: String,
    /// The songs differ in this one: left empty, it's kept.
    mixed: bool,
}

impl Input {
    fn changed(&self) -> Option<(TagField, String)> {
        let now = self.now.trim();
        (now != self.before.trim() && !(self.mixed && now.is_empty())).then(|| (self.field, now.to_string()))
    }
}

struct Tags {
    songs: Vec<SongRef>,
    inputs: Vec<Input>,
}

fn value(s: &Song, field: TagField) -> String {
    let number = |n: i32| if n > 0 { n.to_string() } else { String::new() };
    match field {
        Title => s.title.clone(),
        Artist => s.artist.clone(),
        Album => s.album.clone(),
        AlbumArtist => s.album_artist.clone(),
        Track => number(s.track),
        Disc => number(s.disc),
        Year => number(s.year),
        Genre => s.genre.clone(),
    }
}

/// The fields for [songs]: what they share. Titles and track numbers only for one song.
fn inputs(songs: &[SongRef]) -> Vec<Input> {
    let one = songs.len() == 1;
    let shown = FIELDS.iter().map(|(f, _)| *f).filter(|f| one || !matches!(f, Title | Track));
    shown
        .map(|field| {
            let first = value(&songs[0], field);
            let mixed = songs.iter().any(|s| value(s, field) != first);
            let before = if mixed { String::new() } else { first };
            Input { field, now: before.clone(), before, mixed }
        })
        .collect()
}

pub fn edit_info(songs: Vec<SongRef>) {
    let songs: Vec<SongRef> = songs.into_iter().filter(|s| s.is_local() && s.path.is_some()).collect();
    let Some(first) = songs.first() else { return };
    let (name, mut text) = match songs.len() {
        1 => (&first.title, "Saved into the file on this PC.".to_string()),
        n => (&first.album, format!("Saved into all {n} files on this PC. Titles and track numbers stay as they are.")),
    };
    if app::with(|a| songs.iter().any(|s| a.server_copy_of_local.contains_key(&s.id))) {
        text.push_str(" Your server keeps its own copy: upload your music again to change it there too.");
    }
    let card = Card { kind: DialogKind::Tags, title: format!("Edit “{name}”"), text, ok: "Save", ..Default::default() };
    let inputs = inputs(&songs);
    with_ui(|ui| {
        ui.set_dialog_fields(list(inputs.iter().map(|i| Field {
            label: ss(FIELDS.iter().find(|f| f.0 == i.field).map_or("", |f| f.1)),
            value: ss(&i.before),
            hint: ss(match i.field {
                _ if i.mixed => "Different on each song: leave empty to keep",
                AlbumArtist => "Same as the artist",
                _ => "",
            }),
        })))
    });
    show(Tags { songs, inputs }, card);
}

pub fn start(ui: &Ui) {
    ui.on_dialog_field(|i, text| {
        update(SERIAL.get(), |d: &mut Tags| {
            if let Some(x) = d.inputs.get_mut(i as usize) {
                x.now = text.to_string();
            }
        })
    });
}

impl Dialog for Tags {
    fn done(self: Box<Self>, ok: bool, _: Typed) {
        let edit: TagEdit = self.inputs.iter().filter_map(Input::changed).collect();
        if ok && !edit.is_empty() {
            save(self.songs, edit);
        }
    }
}

fn save(songs: Vec<SongRef>, edit: TagEdit) {
    let paths: Vec<String> = songs.iter().filter_map(|s| s.path.clone()).collect();
    snack("Saving…");
    runtime::bg_then("tags", move || local_music::write_tags(&paths, &edit), move |results| {
        let (mut saved, mut failed) = (Vec::new(), Vec::new());
        for (s, r) in songs.iter().zip(results) {
            match r {
                Ok(song) => saved.push(Arc::new(song)),
                Err(e) => {
                    debug_log::warn("library", &format!("Couldn't save the tags of \"{}\" ({e})", s.title));
                    failed.push(&s.title);
                }
            }
        }
        let n = saved.len();
        if n > 0 {
            nav::follow_album(&songs[0].album_id, &saved[0].album_id);
            app::with_mut(|a| {
                for song in saved {
                    if let Some(x) = a.local_songs.iter_mut().find(|x| x.id == song.id) {
                        *x = song;
                    }
                }
                a.rebuild_library();
            });
            player::refresh_songs();
            runtime::notify(runtime::changed::LIBRARY);
            debug_log::info("library", &format!("Saved tags into {n} files"));
        }
        snack(match (n, failed.as_slice()) {
            (_, []) => "Saved".into(),
            (0, [title]) => format!("Couldn't save “{title}”. Is it open in another app?"),
            (0, f) => format!("Couldn't save {} songs. Are they open in another app?", f.len()),
            (_, f) => format!("Saved {n}; {} couldn't be saved", f.len()),
        });
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_what_was_changed_is_saved() {
        let song = |title: &str, genre: &str| Arc::new(Song { title: title.into(), album: "Suite".into(), genre: genre.into(), year: 1999, ..Default::default() });
        let mut fields = inputs(&[song("One", "Rock"), song("Two", "Pop")]);
        assert!(fields.iter().all(|i| !matches!(i.field, Title | Track)) && fields.iter().all(|i| i.changed().is_none()));
        for i in &mut fields {
            match i.field {
                Album => i.now = " Suite 2 ".into(),
                Year => i.now = String::new(), // taken out
                _ => {}
            }
        }
        // The genres differ and nothing was typed there: kept.
        assert_eq!(fields.iter().filter_map(Input::changed).collect::<TagEdit>(), [(Album, "Suite 2".to_string()), (Year, String::new())]);
    }
}
