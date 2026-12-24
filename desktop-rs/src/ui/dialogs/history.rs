//! Earlier Versions: the copies of the sync data the server keeps, one for each of the last days,
//! and putting a playlist from one back.

use super::super::{action, icon, list, ss, with_ui};
use super::{pick_row, set_rows, show, then, update, After, Card, Dialog, PickRow};
use crate::app;
use crate::core::sync::SyncData;
use crate::core::sync_history::{compare, missing_favorites};
use crate::model::count;
use crate::runtime::{self, snack};
use crate::subsonic::ServerConfig;
use crate::sync;
use crate::{DialogKind, Mark};

struct History {
    server: ServerConfig,
    serial: u32,
    /// The library as of the last sync, to compare a day with.
    now: SyncData,
    /// The days there's a copy of: playlist id and date. None while they're asked for.
    days: Option<Vec<(String, String)>>,
    /// The day that's open, and its copy once it's here.
    day: Option<(String, String)>,
    then: Option<SyncData>,
    error: Option<String>,
    /// What each row of a day restores (None: the favorite songs).
    rows: Vec<Option<String>>,
}

pub fn sync_history() {
    let Some(server) = app::with(|a| a.server.clone()) else { return };
    let now = sync::read_base(&server);
    let d = History { server: server.clone(), serial: 0, now, days: None, day: None, then: None, error: None, rows: Vec::new() };
    let serial = show(d, Card { kind: DialogKind::List, ok: "Done", cancel: "", ..Default::default() });
    update(serial, |d: &mut History| {
        d.serial = serial;
        d.refresh();
    });
    runtime::bg_then("sync-history", move || sync::history_days(&server), move |r| {
        update(serial, |d: &mut History| {
            match r {
                Ok(days) => d.days = Some(days),
                Err(e) => d.error = Some(e),
            }
            d.refresh();
        });
    });
}

impl History {
    fn refresh(&mut self) {
        let title = self.day.as_ref().map_or("Earlier Versions".into(), |(_, date)| format!("Sync Data on {date}"));
        let (note, rows) = match (&self.error, &self.day, &self.days, &self.then) {
            (Some(e), ..) => (e.as_str(), Vec::new()),
            (_, None, Some(days), _) if days.is_empty() => ("No copies yet. The first sync of each day saves one.", Vec::new()),
            (_, None, Some(days), _) => (
                "A copy of your playlists, favorites and links from each day, the last 7 days.",
                days.iter().map(|(_, date)| pick_row(date, "").mark(Mark::Open)).collect(),
            ),
            (_, Some(_), _, Some(then)) => {
                let (rows, what) = restorable(&self.now, then);
                self.rows = what;
                ("Restoring puts back the songs a playlist had that day; songs added since stay.", rows)
            }
            _ => ("Looking…", Vec::new()),
        };
        with_ui(|ui| {
            ui.set_dialog_title(ss(title));
            ui.set_dialog_text(ss(note));
            ui.set_dialog_actions(list(self.day.iter().map(|_| action("days", "Other Days", icon::NONE))));
        });
        set_rows(rows);
    }
}

/// What a day had, with a Restore button where something is gone since; and what each row restores.
fn restorable(now: &SyncData, then: &SyncData) -> (Vec<PickRow>, Vec<Option<String>>) {
    let row = |name: &str, songs: usize, since: Option<String>| {
        let detail = format!("{} then · {}", count(songs, "song"), since.as_deref().unwrap_or("all still there"));
        pick_row(name, &detail).button("Restore", since.is_some())
    };
    let gone = missing_favorites(now, then);
    let mut rows = vec![row("Favorite Songs", then.favorites.len(), (gone > 0).then(|| format!("{gone} not favorites now")))];
    let mut what = vec![None];
    for p in compare(now, then) {
        let since = if p.deleted { Some("deleted since".into()) } else { (p.missing_now > 0).then(|| format!("{} not in it now", p.missing_now)) };
        rows.push(row(&p.name, p.songs_then, since));
        what.push(Some(p.id));
    }
    (rows, what)
}

impl Dialog for History {
    /// Opens a day.
    fn row(&mut self, i: usize) -> After {
        if self.day.is_some() {
            return After::Stay;
        }
        let Some(day) = self.days.as_ref().and_then(|d| d.get(i)).cloned() else { return After::Stay };
        let (server, serial, id) = (self.server.clone(), self.serial, day.0.clone());
        self.day = Some(day);
        self.refresh();
        runtime::bg_then(
            "sync-history",
            {
                let id = id.clone();
                move || sync::history_day(&server, &id)
            },
            move |r| {
                update(serial, |d: &mut History| {
                    if d.day.as_ref().is_none_or(|day| day.0 != id) {
                        return; // another day was opened meanwhile
                    }
                    match r {
                        Ok(then) => d.then = Some(then),
                        Err(e) => d.error = Some(e),
                    }
                    d.refresh();
                });
            },
        );
        After::Stay
    }

    fn row_button(&mut self, i: usize, _: bool) -> After {
        let (Some(what), Some((_, date)), Some(copy)) = (self.rows.get(i).cloned(), &self.day, self.then.take()) else { return After::Stay };
        let date = date.clone();
        then(move || {
            let name = match &what {
                None => "favorite songs".into(),
                Some(id) => copy.playlists.iter().find(|p| p.id == *id).map_or("the playlist".into(), |p| format!("“{}”", p.name)),
            };
            sync::restore(copy, what);
            snack(format!("Putting back {name} from {date}…"));
        })
    }

    /// Back to the days.
    fn action(&mut self, _: &str) -> After {
        self.day = None;
        self.then = None;
        self.error = None;
        self.refresh();
        After::Stay
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::core::sync::SyncPlaylist;

    #[test]
    fn what_a_day_can_put_back() {
        let list = |id: &str, songs: &[&str]| SyncPlaylist { id: id.into(), name: id.into(), songs: songs.iter().map(|s| s.to_string()).collect(), ..Default::default() };
        let then = SyncData { favorites: vec!["a".into(), "b".into()], playlists: vec![list("Kept", &["a"]), list("Shorter", &["a", "b"]), list("Gone", &["a"])], ..Default::default() };
        let now = SyncData { favorites: vec!["a".into()], playlists: vec![list("Kept", &["a"]), list("Shorter", &["a"])], ..Default::default() };
        let (rows, what) = restorable(&now, &then);
        let shown: Vec<_> = rows.iter().map(|r| (r.item.subtitle.as_str(), !r.item.dimmed)).collect();
        assert_eq!(
            shown,
            [("2 songs then · 1 not favorites now", true), ("1 song then · deleted since", true), ("2 songs then · 1 not in it now", true), ("1 song then · all still there", false)]
        );
        assert_eq!(what, [None, Some("Gone".into()), Some("Shorter".into()), Some("Kept".into())]);
    }
}
