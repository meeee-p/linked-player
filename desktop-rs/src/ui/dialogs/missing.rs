//! A playlist's songs that can't be found: what they were (as far as anything still says), each
//! with Remove, and Replace when the library has a song by that name (a file that was retagged or
//! moved).

use super::super::{action, icon, list, pages, ss, with_ui};
use super::{pick_row, set_rows, show, update, After, Card, Dialog, PickRow};
use crate::app;
use crate::core::stats::short_date;
use crate::lastfm;
use crate::model::{dotted, match_key, SongRef};
use crate::runtime;
use crate::subsonic;
use crate::DialogKind;
use std::collections::{HashMap, HashSet};
use std::path::Path;

/// A song's title, artist and album.
type Name = (String, String, String);

#[derive(Default)]
struct Missing {
    id: String,
    /// When it was played here.
    plays: Vec<i64>,
    name: Option<Name>,
    /// The library's song with the same title and artist.
    replace: Option<SongRef>,
}

struct MissingSongs {
    playlist: String,
    songs: Vec<Missing>,
}

const HELP: &str = "Songs that were deleted, moved or retagged on your server or this PC. Their names come from the server (if it still remembers them) or your Last.fm history. Replace swaps in the library's copy; Remove takes them out of the playlist on every device.";

pub fn missing_songs(playlist: String) {
    let Some((name, songs, server)) = app::with(|a| {
        let p = a.playlist(&playlist)?;
        let plays = |id: &str| a.state.plays.iter().filter(|p| p.song == id).map(|p| p.start).collect();
        let songs: Vec<Missing> = pages::missing_ids(a, &p.song_ids).into_iter().map(|id| Missing { plays: plays(&id), id, ..Default::default() }).collect();
        Some((p.name.clone(), songs, a.server.clone()))
    }) else {
        return;
    };
    let asked: Vec<(String, Vec<i64>)> = songs.iter().map(|m| (m.id.clone(), m.plays.clone())).collect();
    let d = MissingSongs { playlist, songs };
    let serial = show(d, Card { kind: DialogKind::List, title: format!("Can't Be Found in “{name}”"), ok: "Done", cancel: "", ..Default::default() });
    update(serial, |d: &mut MissingSongs| d.refresh());
    with_ui(|ui| ui.set_dialog_list_label(ss("Looking up names…")));
    runtime::bg_then("missing-names", move || find_names(asked, server), move |mut names| {
        update(serial, |d: &mut MissingSongs| {
            app::with(|a| {
                for m in &mut d.songs {
                    m.name = names.remove(&m.id);
                    m.replace = m.name.as_ref().and_then(|(title, artist, _)| {
                        let (title, artist) = (match_key(title), match_key(artist));
                        a.songs.iter().find(|s| match_key(&s.title) == title && [&s.artist, s.library_artist()].iter().any(|x| match_key(x) == artist)).cloned()
                    });
                }
            });
            d.refresh();
            with_ui(|ui| ui.set_dialog_list_label(ss("")));
        });
    });
}

/// Names from the Last.fm history (the scrobble sent when the song was played here), then from the
/// server, which may still know a song whose file went missing.
fn find_names(songs: Vec<(String, Vec<i64>)>, server: Option<subsonic::ServerConfig>) -> HashMap<String, Name> {
    let mut history = lastfm::read_history();
    history.sort_by_key(|h| h.time);
    let scrobble = |t: &i64| {
        let h = history.get(history.partition_point(|h| h.time < t - 5))?;
        (h.time <= t + 5).then(|| (h.title.clone(), h.artist.clone(), h.album.clone()))
    };
    let mut names: HashMap<String, Name> = songs.iter().filter_map(|(id, plays)| Some((id.clone(), plays.iter().find_map(scrobble)?))).collect();
    if let Some(c) = server {
        let ask: Vec<&String> = songs.iter().map(|(id, _)| id).filter(|id| !id.starts_with("file:") && !names.contains_key(*id)).take(200).collect();
        names.extend(ask.into_iter().filter_map(|id| Some((id.clone(), subsonic::song_name(&c, id)?))));
    }
    names
}

impl Missing {
    fn row(&self) -> PickRow {
        let (title, from) = match (&self.name, self.id.strip_prefix("file:")) {
            (Some((title, artist, album)), _) => (title.clone(), dotted([artist, album])),
            (None, Some(path)) => {
                let path = Path::new(path);
                let folder = path.parent().map(|p| p.display().to_string()).unwrap_or_default();
                (path.file_stem().unwrap_or(path.as_os_str()).to_string_lossy().into_owned(), format!("Was on this PC: {folder}"))
            }
            (None, None) => ("Unknown song".into(), "No longer on your server".into()),
        };
        let last = self.plays.iter().max().map(|t| short_date(*t)).unwrap_or_default();
        let played = match self.plays.len() {
            0 => String::new(),
            1 => format!("played once, last {last}"),
            n => format!("played {n} times, last {last}"),
        };
        let found = self.replace.as_ref().map(|s| format!("In your library: {}", s.album)).unwrap_or_default();
        let row = pick_row(&title, &dotted([&found, &from, &played])).button("Remove", true);
        if self.replace.is_some() { row.second_button("Replace") } else { row }
    }
}

impl MissingSongs {
    fn refresh(&self) {
        let n = self.songs.len();
        with_ui(|ui| {
            ui.set_dialog_text(ss(if n == 0 { "Every song in this playlist can be found now." } else { HELP }));
            ui.set_dialog_actions(list((n > 1).then(|| action("remove", "Remove All", icon::NONE))));
        });
        set_rows(self.songs.iter().map(Missing::row).collect());
    }
}

impl Dialog for MissingSongs {
    fn row_button(&mut self, i: usize, replace: bool) -> After {
        if i < self.songs.len() {
            let m = self.songs.remove(i);
            app::with_mut(|a| match &m.replace {
                Some(s) if replace => a.replace_in_playlist(&self.playlist, &m.id, &s.id),
                _ => a.remove_from_playlist(&self.playlist, &HashSet::from([m.id])),
            });
            self.refresh();
        }
        After::Stay
    }

    fn action(&mut self, _: &str) -> After {
        let ids = self.songs.drain(..).map(|m| m.id).collect();
        app::with_mut(|a| a.remove_from_playlist(&self.playlist, &ids));
        After::Close
    }
}
