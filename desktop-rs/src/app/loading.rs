//! Reading the music in the background: the PC's folders and the server's library.

use super::*;
use crate::debug_log;
use crate::runtime::{bg_then, later};
use crate::subsonic;

impl App {
    pub fn change_music_folders(&mut self, list: Vec<String>) {
        self.music_folders = crate::core::sync::distinct(list);
        keep("musicFolders", self.music_folders.join("\n"), 0);
        later(0, scan_local);
    }

    pub fn disconnect(&mut self) {
        self.server = None;
        store::delete("server.json");
        self.server_songs.clear();
        store::delete("server_library.json");
        crate::sync::reset();
        self.library_status = None;
        self.rebuild_library();
        notify(changed::SERVER);
    }
}

/// Starts everything at launch: the PC scan, the server's library, offline checks, the Last.fm check.
pub fn start() {
    scan_local();
    if with(|a| a.server.is_some()) {
        sync_library(true);
    }
    crate::offline::start();
    // Scrobbles that waited while the PC was offline.
    later(15_000, crate::lastfm::flush);
    // A PC stays on for days: look for new Last.fm scrobbles every hour (fetched once a day).
    fn hourly() {
        crate::lastfm::refresh_if_due();
        later(60 * 60_000, hourly);
    }
    later(30_000, hourly);
}

/// Reads the PC's music folders again (new or changed files only).
pub fn scan_local() {
    let folders = with_mut(|a| {
        // Folders changed (or a rescan was asked for) during a scan: once more after it.
        a.scan_again = a.local_scanning;
        if a.scan_again {
            return None;
        }
        a.local_scanning = true;
        (a.scan_done, a.scan_total) = (0, 0);
        notify(changed::SCAN);
        Some(a.music_folders.clone())
    });
    let Some(folders) = folders else { return };
    let skip = crate::downloads::folder();
    bg_then(
        "scan",
        move || {
            let t0 = std::time::Instant::now();
            let progress = |done: usize, total: usize| {
                crate::runtime::ui(move || {
                    with_mut(|a| (a.scan_done, a.scan_total) = (done, total));
                    notify(changed::SCAN);
                })
            };
            let found = crate::local_music::scan(&folders, Some(&skip), &progress);
            debug_log::info("library", &format!("Read {} songs from {} PC folders in {} s", found.len(), folders.len(), t0.elapsed().as_secs()));
            found
        },
        |found| {
            with_mut(|a| {
                a.local_songs = found.into_iter().map(Arc::new).collect();
                a.local_scanning = false;
                a.rebuild_library();
                a.library_ready = true;
            });
            notify(changed::SCAN);
            if with(|a| a.scan_again) {
                scan_local();
            }
            crate::player::restore();
            crate::player::refresh_songs();
            crate::sync::sync();
        },
    );
}

/// Gets every song on the server again.
pub fn sync_library(quiet: bool) {
    let c = with_mut(|a| {
        let c = a.server.clone()?;
        if a.library_syncing {
            return None;
        }
        a.library_syncing = true;
        if !quiet {
            a.library_status = Some("Syncing…".into());
        }
        notify(changed::SERVER);
        Some(c)
    });
    let Some(c) = c else { return };
    let from = c.clone();
    bg_then(
        "server-library",
        move || {
            let t0 = std::time::Instant::now();
            let r = subsonic::all_songs(&c);
            if let Ok(found) = &r {
                debug_log::info("server", &format!("Song list read from the server: {} songs in {} s", found.len(), t0.elapsed().as_secs()));
                store::save(found, "server_library.json");
            }
            r
        },
        move |r| {
            // Disconnected (or connected to another server) meanwhile: these aren't its songs.
            let now = with(|a| a.server.clone());
            if now.as_ref() != Some(&from) {
                with_mut(|a| a.library_syncing = false);
                store::delete("server_library.json");
                notify(changed::SERVER);
                if now.is_some() {
                    sync_library(quiet);
                }
                return;
            }
            with_mut(|a| {
                a.library_syncing = false;
                match r {
                    Ok(found) => {
                        let n = found.len();
                        a.server_songs = found.into_iter().map(Arc::new).collect();
                        a.rebuild_library();
                        // Covers that weren't there before (no server yet, or offline) get another try.
                        crate::artwork::retry_missing();
                        if !quiet {
                            a.library_status = Some(format!("Up to date: {}.", count(n, "song")));
                        }
                    }
                    Err(e) => {
                        debug_log::warn("server", &format!("Library sync failed ({e})"));
                        a.library_status = Some(e);
                    }
                }
            });
            notify(changed::SERVER);
            crate::player::refresh_songs();
            crate::sync::sync();
        },
    );
}

/// Connects to a server (checks it answers first).
pub fn connect(url: &str, user: &str, password: &str) {
    let c = subsonic::make_config(url, user, password);
    with_mut(|a| (a.connecting, a.library_status) = (true, None));
    notify(changed::SERVER);
    bg_then(
        "connect",
        {
            let c = c.clone();
            move || subsonic::call(&c, "ping", &[]).map(|_| ())
        },
        move |r| match r {
            Ok(()) => {
                store::save(&c, "server.json");
                with_mut(|a| {
                    // Another server or user: a sync before its songs are here must not name this PC's songs by the old ones.
                    if a.server.as_ref().is_some_and(|old| (&old.url, &old.user) != (&c.url, &c.user)) {
                        store::delete("server_library.json");
                        a.server_songs.clear();
                        a.rebuild_library();
                    }
                    a.server = Some(c);
                    a.connecting = false;
                });
                crate::sync::reset();
                sync_library(false);
            }
            Err(e) => {
                debug_log::warn("server", &format!("Couldn't connect ({e})"));
                with_mut(|a| (a.connecting, a.library_status) = (false, Some(e)));
                notify(changed::SERVER);
            }
        },
    );
}
