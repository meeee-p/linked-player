//! The Settings and Server pages: fills the `Settings` global and handles its switches.

use super::{choice, copy, dialogs, list, menus, ss, win};
use crate::app::{self, App, ThemeMode};
use crate::model::{ago_text, count, digits, StreamQuality};
use crate::runtime::{self, changed, notify, snack};
use crate::store::{self, prefs};
use crate::{debug_log, downloads, equalizer, lastfm, offline, player, subsonic, sync, youtube};
use crate::{AppWindow, Choice, Settings};
use slint::{Color, ComponentHandle, ModelRc, SharedString};
use std::cell::RefCell;

/// Server Status, on the Server page.
#[derive(Default)]
struct Status {
    checking: bool,
    /// The server (address and user) it was last checked for.
    server: String,
    result: Option<Result<subsonic::Status, String>>,
    note: String,
}

thread_local! {
    static STATUS: RefCell<Status> = RefCell::default();
}

fn with_settings(f: impl FnOnce(&Settings)) {
    if let Some(w) = win() {
        f(&w.global::<Settings>());
    }
}

fn choices<const N: usize>(all: [(&str, &str); N]) -> ModelRc<Choice> {
    list(all.map(|(id, label)| choice(id, label)))
}

/// "Looking for music… 3,500 files" or "Reading 1,200 of 20,000 songs (6%)".
pub fn scan_text(a: &App) -> String {
    match (a.scan_done, a.scan_total) {
        (_, 0) => "Looking for music…".into(),
        (0, found) => format!("Looking for music… {} files", digits(found)),
        (done, total) => format!("Reading {} of {} songs ({}%)", digits(done), digits(total), done * 100 / total),
    }
}

pub fn start(w: &AppWindow) {
    let s = w.global::<Settings>();
    start_settings(&s);
    start_server(&s);
}

fn start_settings(s: &Settings) {
    s.set_accent_colors(list(app::ACCENTS.map(|(_, c)| Color::from_argb_encoded(c))));
    s.set_qualities(list(StreamQuality::ALL.iter().map(|q| choice(q.name(), q.label()))));
    s.set_levelings(choices([("no", "Off"), ("track", "By song"), ("album", "By album")]));
    s.set_eq_bands(list(equalizer::BANDS.map(|f| if f >= 1000 { ss(format!("{}k", f / 1000)) } else { ss(f.to_string()) })));
    s.set_eq_presets(list(equalizer::PRESETS.map(|(name, _)| ss(name))));
    s.set_scrobble_percents(choices([("25", "25%"), ("50", "50%"), ("75", "75%"), ("90", "90%")]));
    s.set_scrobble_minutes(choices([("1", "1 min"), ("2", "2 min"), ("4", "4 min"), ("0", "No limit")]));
    s.set_scrobble_shortest(choices([("30", "30 s"), ("60", "1 min"), ("120", "2 min")]));
    s.set_version(ss(format!("Linked Player for Windows {} (build {})", crate::build_info::VERSION, crate::build_info::BUILD)));
    s.set_data_folder(ss(store::dir().display().to_string()));
    s.set_gpu_drawing(prefs::bool(crate::GPU_DRAWING, false));

    s.on_change_theme(|i| app::with_mut(|a| a.change_theme(ThemeMode::ALL.get(i as usize).copied().unwrap_or_default())));
    s.on_change_accent(|i| app::with_mut(|a| a.change_accent(i as usize)));
    s.on_change_gpu_drawing(|on| {
        prefs::set(crate::GPU_DRAWING, on);
        with_settings(|s| s.set_gpu_drawing(on));
        snack("Restart Linked Player to switch");
    });
    s.on_change_art_colors(|on| app::with_mut(|a| a.change_art_colors(on)));
    s.on_change_smart_shuffle(|on| app::with_mut(|a| a.change_smart_shuffle(on)));

    s.on_add_folder(|| {
        if let Some(p) = rfd::FileDialog::new().set_title("Add a music folder").pick_folder() {
            app::with_mut(|a| a.change_music_folders([a.music_folders.clone(), vec![p.display().to_string()]].concat()));
        }
    });
    s.on_remove_folder(|i| {
        app::with_mut(|a| {
            let mut folders = a.music_folders.clone();
            if (i as usize) < folders.len() {
                folders.remove(i as usize);
                a.change_music_folders(folders);
            }
        })
    });
    s.on_rescan(app::scan_local);

    s.on_pick_device(device_menu);
    s.on_change_bit_perfect(player::change_bit_perfect);
    s.on_change_leveling(|m| player::change_leveling(&m));
    s.on_change_eq_enabled(equalizer::change_enabled);
    s.on_change_eq_mode(|m| equalizer::change_mode(&m));
    s.on_eq_gain(|i, g| equalizer::set_gain(i as usize, g as f64));
    s.on_eq_preset(|i| equalizer::use_preset(i as usize));
    s.on_eq_paste(dialogs::eq_import);
    s.on_eq_file(open_eq_file);
    s.on_change_eq_per_device(equalizer::change_per_device);

    s.on_lastfm_sign_in(lastfm::sign_in);
    s.on_lastfm_sign_out(lastfm::sign_out);
    s.on_change_love_favorites(lastfm::change_love_favorites);
    s.on_change_scrobble(|what, v| {
        let key = match what.as_str() {
            "percent" => "scrobblePercent",
            "minutes" => "scrobbleMinutes",
            _ => "scrobbleMinLength",
        };
        prefs::set(key, v.parse().unwrap_or(0));
        notify(changed::LASTFM);
    });

    s.on_change_download_folder(|| {
        if let Some(p) = rfd::FileDialog::new().set_title("Where should downloads go?").pick_folder() {
            downloads::change_folder(&p.display().to_string());
        }
    });
    s.on_change_download_quality(|q| downloads::change_quality(StreamQuality::parse(&q)));

    s.on_copy_log(|| {
        let text = debug_log::text();
        let lines = text.lines().count();
        copy(text);
        with_settings(|s| s.set_log_note(ss(format!("Copied {lines} lines. Paste them to Claude."))));
    });
    s.on_clear_log(|| {
        dialogs::confirm("Clear the debug log?", "Starts it again from now, on this PC.", "Clear", || {
            debug_log::clear();
            with_settings(|s| s.set_log_note(ss("Cleared.")));
        })
    });
    s.on_open_data_folder(|| drop(open::that(store::dir())));
}

fn start_server(s: &Settings) {
    s.on_connect(|| {
        with_settings(|s| {
            app::connect(s.get_url_input().trim(), s.get_user_input().trim(), &s.get_password_input());
            s.set_password_input(SharedString::default());
        })
    });
    s.on_disconnect(|| {
        dialogs::confirm(
            "Disconnect from the server?",
            "Its songs leave your library on this PC. Your playlists and favorites stay on the server.",
            "Disconnect",
            || app::with_mut(|a| a.disconnect()),
        )
    });
    s.on_sync_library(|| {
        app::sync_library(false);
        sync::sync();
    });
    s.on_refresh_status(|| check_status(true));
    s.on_start_scan(|| {
        let Some(c) = app::with(|a| a.server.clone()) else { return };
        runtime::bg_then("scan", move || subsonic::start_scan(&c), |r| {
            if r.is_ok() {
                debug_log::info("server", "Asked the server to scan");
            }
            STATUS.with_borrow_mut(|s| s.note = r.err().unwrap_or_else(|| "Scanning the server's music…".into()));
            notify(changed::SERVER);
            runtime::later(3000, || check_status(true));
        });
    });
    s.on_change_stream_quality(|q| app::with_mut(|a| a.change_quality(StreamQuality::parse(&q))));
    s.on_change_hide_copies(|on| app::with_mut(|a| a.change_hide_copies(on)));
    s.on_change_better_copy(|on| app::with_mut(|a| a.change_prefer_better_copy(on)));
    s.on_change_sync(sync::change_enabled);
    s.on_sync_now(sync::sync);
    s.on_sync_history(dialogs::sync_history);
    s.on_change_copy_to_navidrome(sync::change_copy_to_navidrome);
    s.on_change_offline(offline::change_manual);
    s.set_youtube_input(ss(youtube::address()));
    s.on_change_youtube(youtube::change_on);
    s.on_check_youtube(|| {
        with_settings(|s| {
            youtube::check(&s.get_youtube_input());
            s.set_youtube_input(ss(youtube::address()));
        })
    });
}

/// Is the server up, what it is, how much music, when it last scanned. Unless [force]d, only once
/// for each server.
fn check_status(force: bool) {
    let Some(c) = app::with(|a| a.server.clone()) else { return };
    let server = format!("{}|{}", c.url, c.user);
    let skip = STATUS.with_borrow_mut(|s| {
        let skip = s.checking || (!force && s.server == server);
        if !skip {
            s.checking = true;
            s.server = server;
        }
        skip
    });
    if skip {
        return;
    }
    notify(changed::SERVER);
    runtime::bg_then("status", move || subsonic::status(&c), |r| {
        STATUS.with_borrow_mut(|s| {
            s.checking = false;
            s.result = Some(r);
        });
        notify(changed::SERVER);
    });
}

fn device_name(d: &player::AudioDevice) -> String {
    if d.name == "auto" { "Windows default".into() } else { d.description.clone() }
}

fn device_menu(x: f32, y: f32) {
    player::refresh_devices();
    let all = player::with(|p| p.devices.iter().map(|d| (d.name.clone(), device_name(d))).collect::<Vec<_>>());
    menus::open(x, y, menus::choices(all, player::device(), |name| player::change_device(name)));
}

fn open_eq_file() {
    let Some(path) = rfd::FileDialog::new().set_title("Open an EQ profile").add_filter("EQ profile", &["txt", "cfg", "csv"]).pick_file() else { return };
    let name = path.file_stem().unwrap_or_default().to_string_lossy();
    match equalizer::import_parametric(&std::fs::read_to_string(&path).unwrap_or_default(), &name) {
        0 => snack("No filters found in that file"),
        n => snack(format!("Loaded {n} filters")),
    }
}

// ---------------- What they show ----------------

pub fn refresh(what: u32) {
    use changed::*;
    let any = |these: u32| what & these != 0;
    if !any(SETTINGS | SERVER | SYNC | LASTFM | EQ | SCAN | LIBRARY | DOWNLOADS) {
        return;
    }
    with_settings(|s| {
        if any(SETTINGS | SCAN | LIBRARY) {
            refresh_library(s);
        }
        if any(SETTINGS | EQ) {
            refresh_sound(s);
        }
        if any(LASTFM) {
            refresh_lastfm(s);
        }
        if any(SETTINGS | DOWNLOADS) {
            s.set_download_folder(ss(downloads::folder().display().to_string()));
            s.set_download_quality(ss(downloads::quality().name()));
            let n = downloads::count();
            s.set_download_count(ss(if n == 0 { String::new() } else { format!("{} downloaded", count(n, "song")) }));
        }
        if any(SETTINGS | SERVER | LIBRARY) {
            refresh_server(s);
            refresh_youtube(s);
        }
        if any(SERVER | SYNC) {
            refresh_sync(s);
        }
    });
}

fn refresh_library(s: &Settings) {
    app::with(|a| {
        s.set_theme(a.theme as i32);
        s.set_accent(a.accent as i32);
        s.set_folders(list(a.music_folders.iter().map(ss)));
        s.set_scanning(a.local_scanning);
        s.set_scan_text(ss(scan_text(a)));
        s.set_local_count(ss(format!("{} on this PC", count(a.local_songs.len(), "song"))));
        s.set_art_colors(a.art_colors);
        s.set_smart_shuffle(a.smart_shuffle);
    });
}

fn refresh_sound(s: &Settings) {
    let device = player::device();
    player::with(|p| {
        let known = p.devices.iter().find(|d| d.name == device).map(device_name);
        s.set_device(ss(known.unwrap_or_else(|| if device == "auto" { "Windows default".into() } else { device })));
        s.set_bit_perfect(p.bit_perfect);
        s.set_leveling(ss(&p.leveling));
        s.set_playback_note(ss(if p.available { "Playback: libmpv, WASAPI" } else { "Playback isn't available: libmpv-2.dll is missing." }));
    });
    equalizer::with(|e| {
        s.set_eq_per_device(e.per_device);
        let e = &e.now;
        s.set_eq_enabled(e.enabled);
        s.set_eq_mode(ss(&e.mode));
        s.set_eq_gains(list(e.gains.iter().map(|g| *g as f32)));
        let name = Some(e.profile_name.trim()).filter(|n| !n.is_empty()).unwrap_or("Profile");
        s.set_eq_summary(ss(match e.filters.len() {
            0 => "No profile yet.".into(),
            n => format!("{name}: {n} filters, preamp {} dB", e.preamp),
        }));
    });
}

fn refresh_lastfm(s: &Settings) {
    s.set_lastfm_configured(lastfm::is_configured());
    lastfm::with(|l| {
        s.set_lastfm_user(ss(l.user.as_deref().filter(|_| l.signed_in()).unwrap_or("")));
        s.set_lastfm_busy(l.busy);
        s.set_lastfm_status(ss(l.status.as_deref().unwrap_or("")));
        s.set_love_favorites(l.love_favorites);
        s.set_lastfm_pending(ss(match l.pending_count() {
            0 => "All scrobbles sent".into(),
            n => format!("{} waiting to be sent", count(n, "scrobble")),
        }));
    });
    let (percent, minutes, shortest) = player::scrobble_rule();
    s.set_scrobble_percent(ss(percent.to_string()));
    s.set_scrobble_minute(ss(minutes.to_string()));
    s.set_scrobble_short(ss(shortest.to_string()));
    s.set_scrobble_note(ss(scrobble_note(percent, minutes, shortest)));
}

/// The scrobble rule in words, under its chips.
fn scrobble_note(percent: i64, minutes: i64, shortest: i64) -> String {
    let or_minutes = if minutes > 0 { format!(" or {minutes} min, whichever comes first") } else { String::new() };
    let short = if shortest >= 60 { format!("{} min", shortest / 60) } else { format!("{shortest} s") };
    format!(
        "A song is scrobbled once you've played {percent}% of it{or_minutes}. Songs of {short} or less aren't scrobbled. Play counts in Stats keep the usual rule (half a song or 4 min)."
    )
}

fn refresh_server(s: &Settings) {
    let connected = app::with(|a| {
        s.set_connecting(a.connecting);
        s.set_connected(a.server.is_some());
        let status = a.library_status.as_deref().unwrap_or("");
        s.set_connect_error(ss(if a.server.is_none() { status } else { "" }));
        s.set_library_status(ss(status));
        s.set_library_syncing(a.library_syncing);
        if let Some(c) = &a.server {
            s.set_server_user(ss(&c.user));
            s.set_server_name(ss(&c.url));
            s.set_server_songs(ss(format!("{} on the server", count(a.server_songs.len(), "song"))));
        }
        s.set_stream_quality(ss(a.quality.name()));
        s.set_hide_copies(a.hide_copies);
        let hidden = a.local_copy_of_server.len();
        s.set_hidden_note(ss(if hidden > 0 { format!("{} server songs are also on this PC, so only the PC's copy is shown.", digits(hidden)) } else { String::new() }));
        s.set_better_copy(a.prefer_better_copy);
        a.server.is_some()
    });
    s.set_offline_on(offline::manual() || offline::unreachable());
    s.set_offline_note(ss(if offline::unreachable() { "On now: the server can't be reached." } else { "" }));
    if connected {
        check_status(false);
    }
    STATUS.with_borrow(|st| {
        s.set_status_checking(st.checking);
        s.set_status_note(ss(&st.note));
        let (color, title, lines) = match &st.result {
            None => (0xff8e8e93, "Checking…".into(), Vec::new()),
            Some(Err(e)) => (0xffff3b30, "Not reachable".into(), vec![e.clone()]),
            Some(Ok(x)) => (0xff34c759, format!("Online · answers in {} ms", x.ping_ms), status_lines(x)),
        };
        s.set_status_color(Color::from_argb_encoded(color));
        s.set_status_title(ss(title));
        s.set_status_lines(list(lines.iter().map(ss)));
    });
}

fn refresh_youtube(s: &Settings) {
    use youtube::Check;
    s.set_youtube_on(youtube::switched_on());
    let check = youtube::last_check();
    s.set_youtube_checking(check == Check::Busy);
    s.set_youtube_checked(!matches!(check, Check::Never | Check::Busy));
    let (color, status, note) = match check {
        Check::Works(ms, version) => {
            let took = format!("Working · found a test song and opened it in {:.1} s", ms as f64 / 1000.0);
            (0xff34c759, took, format!("yt-dlp {version}. If songs stop playing, update the helper on the server first."))
        }
        Check::Problem(text) => (0xffff3b30, "Not working".into(), text),
        _ => Default::default(),
    };
    s.set_youtube_color(Color::from_argb_encoded(color));
    s.set_youtube_status(ss(status));
    s.set_youtube_note(ss(note));
}

fn status_lines(x: &subsonic::Status) -> Vec<String> {
    let mut lines = vec![format!("{} {}", x.software, x.version).trim().to_string()];
    if x.songs > 0 {
        let folders = if x.folders > 0 { format!(" in {}", count(x.folders as usize, "folder")) } else { String::new() };
        lines.push(format!("{} on the server{folders}", count(x.songs as usize, "song")));
    }
    if x.scanning {
        lines.push("Scanning for new music now…".into());
    } else if x.last_scan > 0 {
        lines.push(format!("Last scanned {}", ago_text(x.last_scan)));
    }
    lines
}

fn refresh_sync(s: &Settings) {
    sync::with(|x| {
        s.set_sync_enabled(x.enabled);
        s.set_syncing(x.syncing);
        s.set_copy_to_navidrome(x.copy_to_navidrome);
        s.set_sync_error(x.last_error.is_some() && !x.syncing);
        s.set_sync_status(ss(match &x.last_error {
            _ if x.syncing => "Syncing…".into(),
            Some(e) => e.clone(),
            None if x.last_synced > 0 => format!("Last synced {}", ago_text(x.last_synced)),
            None => "Not synced yet".into(),
        }));
    });
}

#[cfg(test)]
mod tests {
    use super::scrobble_note;

    #[test]
    fn scrobble_rule_in_words() {
        assert!(scrobble_note(50, 4, 30).starts_with("A song is scrobbled once you've played 50% of it or 4 min, whichever comes first. Songs of 30 s or less"));
        assert!(scrobble_note(90, 0, 120).starts_with("A song is scrobbled once you've played 90% of it. Songs of 2 min or less"));
    }
}
