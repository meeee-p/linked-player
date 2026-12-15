//! The Settings and Server pages: fills the `Settings` global and handles its switches.

use super::{checked, dialogs, open_menu, ss, win};
use crate::app::{self, App, ThemeMode};
use crate::model::{ago_text, StreamQuality};
use crate::runtime::{self, changed, snack};
use crate::{debug_log, downloads, equalizer, lastfm, offline, player, store, subsonic, sync};
use crate::{AppWindow, Choice, Settings};
use slint::{Color, ComponentHandle, ModelRc, SharedString, VecModel};
use std::cell::RefCell;

#[derive(Default)]
struct Status {
    checking: bool,
    result: Option<Result<subsonic::Status, String>>,
    note: String,
    checked_for: String,
}

thread_local! {
    static STATUS: RefCell<Status> = RefCell::new(Status::default());
    static CONNECTING: RefCell<bool> = const { RefCell::new(false) };
}

fn choices(v: impl IntoIterator<Item = (String, String)>) -> ModelRc<Choice> {
    ModelRc::new(VecModel::from(v.into_iter().map(|(id, label)| Choice { id: ss(&id), label: ss(&label) }).collect::<Vec<_>>()))
}

/// "Looking for music… 3,500 files" or "Reading 1,200 of 20,000 songs (6%)".
pub fn scan_text(a: &App) -> String {
    use super::pages::group_digits;
    if a.scan_total == 0 {
        "Looking for music…".into()
    } else if a.scan_done == 0 {
        format!("Looking for music… {} files", group_digits(a.scan_total))
    } else {
        format!("Reading {} of {} songs ({}%)", group_digits(a.scan_done), group_digits(a.scan_total), a.scan_done * 100 / a.scan_total.max(1))
    }
}

pub fn start(w: &AppWindow) {
    let s = w.global::<Settings>();
    s.set_accent_colors(ModelRc::new(VecModel::from(app::ACCENTS.iter().map(|(_, c)| Color::from_argb_encoded(*c)).collect::<Vec<_>>())));
    s.set_accent_names(ModelRc::new(VecModel::from(app::ACCENTS.iter().map(|(n, _)| ss(n)).collect::<Vec<_>>())));
    s.set_levelings(choices([("no", "Off"), ("track", "By song"), ("album", "By album")].map(|(a, b)| (a.to_string(), b.to_string()))));
    s.set_qualities(choices(StreamQuality::ALL.iter().map(|q| (q.name().to_string(), q.label().to_string()))));
    s.set_eq_bands(ModelRc::new(VecModel::from(
        equalizer::BANDS.iter().map(|f| ss(&if *f >= 1000 { format!("{}k", f / 1000) } else { f.to_string() })).collect::<Vec<_>>(),
    )));
    s.set_eq_presets(ModelRc::new(VecModel::from(equalizer::PRESETS.iter().map(|(n, _)| ss(n)).collect::<Vec<_>>())));
    s.set_version(ss(&format!("Linked Player for Windows {} (build {})", crate::build_info::VERSION, crate::build_info::BUILD)));
    s.set_data_folder(ss(&store::dir().display().to_string()));

    s.on_change_theme(|i| app::with_mut(|a| a.change_theme(ThemeMode::ALL[(i.max(0) as usize).min(2)])));
    s.on_change_accent(|i| app::with_mut(|a| a.change_accent(i.max(0) as usize)));
    s.set_gpu_drawing(store::prefs::bool(crate::GPU_DRAWING, false));
    s.on_change_gpu_drawing(|on| {
        store::prefs::set_bool(crate::GPU_DRAWING, on);
        if let Some(w) = win() {
            w.global::<Settings>().set_gpu_drawing(on);
        }
        runtime::snack("Restart Linked Player to switch");
    });
    s.on_change_art_colors(|on| app::with_mut(|a| a.change_art_colors(on)));
    s.on_change_smart_shuffle(|on| app::with_mut(|a| a.change_smart_shuffle(on)));
    s.on_add_folder(|| {
        if let Some(p) = rfd::FileDialog::new().set_title("Add a music folder").pick_folder() {
            let mut list = app::with(|a| a.music_folders.clone());
            list.push(p.display().to_string());
            app::with_mut(|a| a.change_music_folders(list));
        }
    });
    s.on_remove_folder(|i| {
        let mut list = app::with(|a| a.music_folders.clone());
        if (i as usize) < list.len() {
            list.remove(i as usize);
            app::with_mut(|a| a.change_music_folders(list));
        }
    });
    s.on_rescan(app::scan_local);
    s.on_refresh_devices(player::refresh_devices);
    s.on_change_device(|d| player::change_device(&d));
    s.on_change_bit_perfect(player::change_bit_perfect);
    s.on_change_leveling(|m| player::change_leveling(&m));
    s.on_change_eq_enabled(equalizer::change_enabled);
    s.on_change_eq_mode(|m| equalizer::change_mode(&m));
    s.on_eq_gain(|i, g| equalizer::set_gain(i.max(0) as usize, g as f64));
    s.on_eq_preset(|i| equalizer::use_preset(i.max(0) as usize));
    s.on_eq_import(dialogs::eq_import);
    s.on_change_eq_per_device(equalizer::change_per_device);
    s.on_lastfm_sign_in(lastfm::sign_in);
    s.on_lastfm_sign_out(lastfm::sign_out);
    s.on_change_love_favorites(lastfm::change_love_favorites);
    s.set_scrobble_percents(choices(["25", "50", "75", "90"].map(|p| (p.to_string(), format!("{p}%")))));
    s.set_scrobble_minutes(choices([("1", "1 min"), ("2", "2 min"), ("4", "4 min"), ("0", "No limit")].map(|(a, b)| (a.to_string(), b.to_string()))));
    s.set_scrobble_shortest(choices([("30", "30 s"), ("60", "1 min"), ("120", "2 min")].map(|(a, b)| (a.to_string(), b.to_string()))));
    s.on_change_scrobble(|what, v| {
        let key = match what.as_str() {
            "percent" => "scrobblePercent",
            "minutes" => "scrobbleMinutes",
            _ => "scrobbleMinLength",
        };
        store::prefs::set_long(key, v.parse().unwrap_or(0));
        runtime::notify(runtime::changed::LASTFM);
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
        if let Ok(mut c) = arboard::Clipboard::new() {
            let _ = c.set_text(text);
        }
        if let Some(w) = win() {
            w.global::<Settings>().set_log_note(ss(&format!("Copied {lines} lines. Paste them to Claude.")));
        }
    });
    s.on_clear_log(|| {
        dialogs::confirm("Clear the debug log?", "Starts it again from now, on this PC.", "Clear", || {
            debug_log::clear();
            if let Some(w) = win() {
                w.global::<Settings>().set_log_note(ss("Cleared."));
            }
        })
    });
    s.on_open_data_folder(|| {
        let _ = open::that(store::dir());
    });

    s.on_connect(|| {
        let Some(w) = win() else { return };
        let s = w.global::<Settings>();
        let (url, user, pw) = (s.get_url_input().to_string(), s.get_user_input().to_string(), s.get_password_input().to_string());
        s.set_password_input(SharedString::default());
        CONNECTING.with(|c| *c.borrow_mut() = true);
        app::connect(url.trim(), user.trim(), &pw);
        runtime::notify(changed::SERVER);
    });
    s.on_disconnect(|| {
        dialogs::confirm("Disconnect from the server?", "Its songs leave your library on this PC. Your playlists and favorites stay on the server.", "Disconnect", || {
            app::with_mut(|a| a.disconnect())
        })
    });
    s.on_sync_library(|| {
        app::sync_library(false);
        sync::sync();
    });
    s.on_refresh_status(|| check_status(true));
    s.on_start_scan(|| {
        let Some(c) = app::with(|a| a.server.clone()) else { return };
        runtime::bg_then("scan", move || subsonic::start_scan(&c), |r| {
            let note = match r {
                Ok(()) => {
                    debug_log::info("server", "Asked the server to scan");
                    "Scanning the server's music…".to_string()
                }
                Err(e) => e,
            };
            STATUS.with(|s| s.borrow_mut().note = note);
            runtime::notify(changed::SERVER);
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
}

/// Server Status: is it up, what it is, how much music, when it last scanned.
fn check_status(force: bool) {
    let Some(c) = app::with(|a| a.server.clone()) else { return };
    let key = format!("{}|{}", c.url, c.user);
    let go = STATUS.with(|s| {
        let mut s = s.borrow_mut();
        if s.checking || (!force && s.checked_for == key) {
            return false;
        }
        s.checking = true;
        s.checked_for = key;
        true
    });
    if !go {
        return;
    }
    runtime::notify(changed::SERVER);
    runtime::bg_then("status", move || subsonic::status(&c), |r| {
        STATUS.with(|s| {
            let mut s = s.borrow_mut();
            s.checking = false;
            s.result = Some(r);
        });
        runtime::notify(changed::SERVER);
    });
}

/// Header buttons that belong to these pages (the output device menu, opening an EQ file).
pub fn action(id: &str, x: f32, y: f32) {
    match id {
        "device" => {
            player::refresh_devices();
            let (devices, current) = player::with(|p| (p.devices.clone(), player::device()));
            let items = devices
                .into_iter()
                .map(|d| {
                    let label = if d.name == "auto" { "Windows default".to_string() } else { d.description.clone() };
                    let on = d.name == current;
                    checked(label, on, move || player::change_device(&d.name))
                })
                .collect();
            open_menu(x, y, items);
        }
        "eq-file" => {
            let Some(path) = rfd::FileDialog::new().set_title("Open an EQ profile").add_filter("EQ profile", &["txt", "cfg", "csv"]).pick_file() else { return };
            let text = std::fs::read_to_string(&path).unwrap_or_default();
            let name = path.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
            let n = equalizer::import_parametric(&text, &name);
            snack(if n > 0 { format!("Loaded {n} filters") } else { "No filters found in that file".to_string() });
        }
        _ => {}
    }
}

pub fn refresh(w: &AppWindow, what: u32) {
    if what & (changed::SETTINGS | changed::SERVER | changed::SYNC | changed::LASTFM | changed::EQ | changed::SCAN | changed::LIBRARY | changed::DOWNLOADS | changed::PLAYBACK) == 0 {
        return;
    }
    let s = w.global::<Settings>();
    struct A {
        theme: i32,
        accent: i32,
        folders: Vec<String>,
        scanning: bool,
        scan: String,
        local: usize,
        art_colors: bool,
        smart: bool,
        server: Option<subsonic::ServerConfig>,
        server_songs: usize,
        syncing_library: bool,
        library_status: Option<String>,
        quality: StreamQuality,
        hide: bool,
        hidden: usize,
        better: bool,
    }
    let a = app::with(|a| A {
        theme: match a.theme {
            ThemeMode::System => 0,
            ThemeMode::Light => 1,
            ThemeMode::Dark => 2,
        },
        accent: a.accent as i32,
        folders: a.music_folders.clone(),
        scanning: a.local_scanning,
        scan: scan_text(a),
        local: a.local_songs.len(),
        art_colors: a.art_colors,
        smart: a.smart_shuffle,
        server: a.server.clone(),
        server_songs: a.server_songs.len(),
        syncing_library: a.library_syncing,
        library_status: a.library_status.clone(),
        quality: a.quality,
        hide: a.hide_copies,
        hidden: a.hidden_copies,
        better: a.prefer_better_copy,
    });
    s.set_theme(a.theme);
    s.set_accent(a.accent);
    s.set_folders(ModelRc::new(VecModel::from(a.folders.iter().map(|f| ss(f)).collect::<Vec<_>>())));
    s.set_scanning(a.scanning);
    s.set_scan_text(ss(&a.scan));
    s.set_local_count(ss(&format!("{} on this PC", song_count(a.local))));
    s.set_art_colors(a.art_colors);
    s.set_smart_shuffle(a.smart);

    // Sound
    let (devices, device, bit_perfect, leveling, available) = player::with(|p| (p.devices.clone(), player::device(), p.bit_perfect, p.leveling.clone(), p.available));
    let device_label = devices
        .iter()
        .find(|d| d.name == device)
        .map(|d| if d.name == "auto" { "Windows default".to_string() } else { d.description.clone() })
        .unwrap_or_else(|| if device == "auto" { "Windows default".into() } else { device.clone() });
    s.set_device(ss(&device_label));
    s.set_bit_perfect(bit_perfect);
    s.set_leveling(ss(&leveling));
    s.set_playback_note(ss(if available { "Playback: libmpv, WASAPI" } else { "Playback isn't available: libmpv-2.dll is missing." }));

    // Equalizer
    equalizer::with(|e| {
        s.set_eq_enabled(e.enabled);
        s.set_eq_mode(ss(&e.mode));
        s.set_eq_gains(ModelRc::new(VecModel::from(e.gains.iter().map(|g| *g as f32).collect::<Vec<_>>())));
        s.set_eq_per_device(e.per_device);
        s.set_eq_summary(ss(&if e.filters.is_empty() {
            "No profile yet.".to_string()
        } else {
            format!("{}: {} filters, preamp {} dB", if e.profile_name.trim().is_empty() { "Profile" } else { e.profile_name.as_str() }, e.filters.len(), e.preamp)
        }));
    });

    // Last.fm
    s.set_lastfm_configured(lastfm::is_configured());
    lastfm::with(|l| {
        s.set_lastfm_user(ss(&if l.signed_in() { l.user.clone().unwrap_or_default() } else { String::new() }));
        s.set_lastfm_busy(l.busy);
        s.set_lastfm_status(ss(l.status.as_deref().unwrap_or("")));
        s.set_love_favorites(l.love_favorites);
        let n = l.pending_count();
        s.set_lastfm_pending(ss(&if n > 0 { format!("{n} scrobbles waiting to be sent") } else { "All scrobbles sent".to_string() }));
    });
    let (percent, minutes, shortest) = player::scrobble_rule();
    s.set_scrobble_percent(ss(&percent.to_string()));
    s.set_scrobble_minute(ss(&minutes.to_string()));
    s.set_scrobble_short(ss(&shortest.to_string()));
    s.set_scrobble_note(ss(&scrobble_note(percent, minutes, shortest)));

    // Downloads
    s.set_download_folder(ss(&downloads::folder().display().to_string()));
    s.set_download_quality(ss(downloads::quality().name()));
    let n = downloads::count();
    s.set_download_count(ss(&if n == 0 { String::new() } else { format!("{} downloaded", song_count(n)) }));

    // Server
    let connecting = CONNECTING.with(|c| {
        let mut c = c.borrow_mut();
        if a.server.is_some() || a.library_status.as_deref() != Some("Connecting…") {
            *c = a.library_status.as_deref() == Some("Connecting…");
        }
        *c
    });
    s.set_connecting(connecting);
    s.set_connected(a.server.is_some());
    if let Some(c) = &a.server {
        s.set_server_user(ss(&c.user));
        s.set_server_name(ss(&c.url));
        s.set_server_songs(ss(&format!("{} on the server", song_count(a.server_songs))));
        s.set_connect_error(SharedString::default());
        check_status(false);
    } else {
        s.set_connect_error(ss(a.library_status.as_deref().filter(|x| *x != "Connecting…").unwrap_or("")));
    }
    s.set_library_status(ss(a.library_status.as_deref().unwrap_or("")));
    s.set_library_syncing(a.syncing_library);
    STATUS.with(|st| {
        let st = st.borrow();
        s.set_status_checking(st.checking);
        s.set_status_note(ss(&st.note));
        let (color, title, lines) = match &st.result {
            None => (0xff8e8e93u32, "Checking…".to_string(), Vec::new()),
            Some(Err(e)) => (0xffff3b30, "Not reachable".to_string(), vec![e.clone()]),
            Some(Ok(x)) => {
                let mut lines = vec![format!("{} {}", x.software, x.version).trim().to_string()];
                if x.songs > 0 {
                    lines.push(format!("{} on the server{}", song_count(x.songs as usize), if x.folders > 0 { format!(" in {} folders", x.folders) } else { String::new() }));
                }
                if x.scanning {
                    lines.push("Scanning for new music now…".into());
                } else if x.last_scan > 0 {
                    lines.push(format!("Last scanned {}", ago_text(x.last_scan)));
                }
                (0xff34c759, format!("Online · answers in {} ms", x.ping_ms), lines)
            }
        };
        s.set_status_color(Color::from_argb_encoded(color));
        s.set_status_title(ss(&title));
        s.set_status_lines(ModelRc::new(VecModel::from(lines.iter().map(|l| ss(l)).collect::<Vec<_>>())));
    });
    s.set_stream_quality(ss(a.quality.name()));
    s.set_hide_copies(a.hide);
    s.set_hidden_note(ss(&if a.hide && a.hidden > 0 { format!("{} server songs are also on this PC, so only the PC's copy is shown.", a.hidden) } else { String::new() }));
    s.set_better_copy(a.better);
    sync::with(|x| {
        s.set_sync_enabled(x.enabled);
        s.set_syncing(x.syncing);
        s.set_copy_to_navidrome(x.copy_to_navidrome);
        let error = x.last_error.is_some() && !x.syncing;
        s.set_sync_error(error);
        s.set_sync_status(ss(&if x.syncing {
            "Syncing…".to_string()
        } else if let Some(e) = &x.last_error {
            e.clone()
        } else if x.last_synced > 0 {
            format!("Last synced {}", ago_text(x.last_synced))
        } else {
            "Not synced yet".to_string()
        }));
    });
    s.set_offline_on(offline::manual() || offline::unreachable());
    s.set_offline_note(ss(if offline::unreachable() { "On now: the server can't be reached." } else { "" }));
}

fn song_count(n: usize) -> String {
    if n == 1 {
        "1 song".into()
    } else {
        format!("{} songs", super::pages::group_digits(n))
    }
}

/// The scrobble rule in words, under its chips.
fn scrobble_note(percent: i64, minutes: i64, shortest: i64) -> String {
    let short = if shortest >= 60 { format!("{} min", shortest / 60) } else { format!("{shortest} s") };
    let when = if minutes > 0 {
        format!("A song is scrobbled once you've played {percent}% of it or {minutes} min, whichever comes first")
    } else {
        format!("A song is scrobbled once you've played {percent}% of it")
    };
    format!("{when}. Songs of {short} or less aren't scrobbled. Play counts in Stats keep the usual rule (half a song or 4 min).")
}
