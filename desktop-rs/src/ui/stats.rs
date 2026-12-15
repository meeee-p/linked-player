//! Listening Stats, as on the phones: this app's plays on every device (server sync) or
//! Everything (joined with the Last.fm history). A scrobble came from Linked Player when one of
//! its plays started within 5 seconds of it. All the counting happens off the window's thread.

use super::pages::{group_digits, kind, plays_text, Cover, Header, Page, Row};
use super::{open, rebuild_page, ss, st, win, Route};
use crate::app;
use crate::core::stats::{self, Bucket, Detail, Kind, Span, StatsPlay, Streaks, Summary};
use crate::model::{ago_text, match_key, SongRef};
use crate::runtime::{self, changed};
use crate::{lastfm, player};
use crate::{AppWindow, Bar, Choice, Habit, Ui};
use slint::{ComponentHandle, ModelRc, SharedString, VecModel};
use std::cell::RefCell;
use std::collections::HashMap;
use std::sync::Arc;

struct Data {
    plays: Vec<StatsPlay>,
    streaks: Streaks,
    year_ago: Vec<StatsPlay>,
}

#[derive(Clone, PartialEq)]
struct DataKey {
    everything: bool,
    plays: usize,
    songs: u64,
    history: u64,
}

enum Shown {
    Summary(Arc<Summary>),
    Detail(Arc<Detail>),
}

#[derive(Default)]
struct State {
    everything: bool,
    period: usize,
    data_key: Option<DataKey>,
    data: Option<Arc<Data>>,
    busy: bool,
    /// What the current page shows, for which page.
    shown_for: String,
    shown: Option<Shown>,
    shown_busy: String,
    buckets: Vec<Bucket>,
    unit: Option<Span>,
    selected: i32,
    heat: [[usize; 24]; 7],
    recap_keys: Vec<(String, usize)>,
    entity_song: Option<SongRef>,
    entity_kind: Option<Kind>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::new(State { selected: -1, ..Default::default() });
    /// Whether this run already brought the Last.fm history in by itself (once is enough).
    static AUTO_IMPORT: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with(|s| f(&mut s.borrow_mut()))
}

const PERIODS: [(&str, &str); 3] = [("month", "Month"), ("year", "Year"), ("all", "All Time")];

fn start_of(period: usize) -> i64 {
    use chrono::{Datelike, Local, TimeZone};
    if period == 2 {
        return 0;
    }
    let now = Local::now();
    let month = if period == 1 { 1 } else { now.month() };
    Local.with_ymd_and_hms(now.year(), month, 1, 0, 0, 0).earliest().map(|d| d.timestamp()).unwrap_or(0)
}

fn bucket_label(b: &Bucket, unit: Span) -> String {
    match unit {
        Span::Day => stats::fmt("%a %-d %b", b.start),
        Span::Week => format!("Week of {}", stats::fmt("%-d %b", b.start)),
        Span::Month => stats::fmt("%B %Y", b.start),
        Span::Year => stats::fmt("%Y", b.start),
    }
}

fn listened(seconds: i64) -> String {
    let m = seconds / 60;
    let h = m / 60;
    if m < 60 {
        format!("{m} min")
    } else if h < 100 {
        format!("{h} h {} m", m % 60)
    } else {
        format!("{} h", group_digits(h as usize))
    }
}

fn hour(h: usize) -> String {
    match h {
        0 => "12 AM".into(),
        1..=11 => format!("{h} AM"),
        12 => "12 PM".into(),
        _ => format!("{} PM", h - 12),
    }
}

pub fn start(w: &AppWindow) {
    let ui = w.global::<Ui>();
    ui.set_stats_periods(ModelRc::new(VecModel::from(PERIODS.iter().map(|(id, l)| Choice { id: ss(id), label: ss(l) }).collect::<Vec<_>>())));
    ui.on_stats_pick_source(|id| {
        with(|s| s.everything = id == "everything");
        let (everything, count, updated) = (with(|s| s.everything), lastfm::with(|l| l.history_count), lastfm::with(|l| l.history_updated));
        if everything && count > 0 && crate::model::now_ms() - updated > 3_600_000 {
            lastfm::update_history();
        }
        rebuild_page(false);
    });
    ui.on_stats_pick_period(|id| {
        with(|s| {
            s.period = PERIODS.iter().position(|(p, _)| *p == id.as_str()).unwrap_or(0);
            s.selected = -1;
        });
        rebuild_page(false);
    });
    ui.on_chart_select(|i| {
        with(|s| s.selected = i);
        show_selection();
    });
    ui.on_chart_open(|| {
        let picked = with(|s| s.buckets.get(s.selected.max(0) as usize).copied().zip(s.unit));
        if let Some((b, unit)) = picked {
            open(Route::StatsDetail(format!("period/{}/{}/{}", b.start, b.end, bucket_label(&b, unit))));
        }
    });
    ui.on_heat_select(|c| {
        let Some(w) = win() else { return };
        let ui = w.global::<Ui>();
        ui.set_heat_selected(c);
        let days = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
        let (d, h) = ((c / 24).clamp(0, 6) as usize, (c % 24).max(0) as usize);
        let n = with(|s| s.heat[d][h]);
        ui.set_heat_text(ss(&format!("{}s, {}–{}: {}", days[d], hour(h), hour((h + 1) % 24), plays_text(n))));
    });
    ui.on_recap_open(|i| {
        let key = with(|s| s.recap_keys.get(i.max(0) as usize).cloned());
        if let Some((key, k)) = key {
            let kind = if k == 0 { "Artist" } else { "Song" };
            open(Route::StatsDetail(format!("entity/{kind}/{key}")));
        }
    });
    ui.on_lastfm_import(|| {
        lastfm::update_history();
        with(|s| s.everything = true);
        rebuild_page(false);
    });
    refresh_lastfm(&ui);
}

pub fn refresh(what: u32) {
    if what & changed::LASTFM == 0 {
        return;
    }
    if let Some(w) = win() {
        refresh_lastfm(&w.global::<Ui>());
    }
    let on_stats = st(|s| matches!(s.stack.last(), Some(Route::Stats) | Some(Route::StatsDetail(_))));
    if on_stats {
        rebuild_page(false);
    }
}

fn refresh_lastfm(ui: &Ui) {
    let (signed, count, updated, busy, status) = lastfm::with(|l| (l.signed_in(), l.history_count, l.history_updated, l.history_busy, l.history_status.clone()));
    ui.set_lastfm_import_title(ss(if count == 0 { "Import your Last.fm history" } else { "Update from Last.fm" }));
    let detail = if !signed {
        "Sign in to Last.fm in Settings to bring in your listening from other apps and devices.".to_string()
    } else if busy {
        status.unwrap_or_else(|| "Importing…".into())
    } else if let Some(s) = status {
        s
    } else if count == 0 {
        "Brings in every scrobble, from any app, so you can see all your listening and which plays came from Linked Player. Taken from your server if another device already imported it.".into()
    } else {
        format!("{} scrobbles · updated {} · checks daily", group_digits(count as usize), ago_text(updated))
    };
    ui.set_lastfm_import_detail(ss(&detail));
    ui.set_lastfm_import_enabled(signed && !busy);
    ui.set_lastfm_import_busy(busy);
    let sources: Vec<Choice> = if signed {
        vec![Choice { id: ss("app"), label: ss("Linked Player") }, Choice { id: ss("everything"), label: ss("Everything") }]
    } else {
        vec![Choice { id: ss("app"), label: ss("Linked Player") }]
    };
    ui.set_stats_sources(ModelRc::new(VecModel::from(sources)));
}

/// This app's plays, or the Last.fm history joined with them, sorted by time.
fn join(everything: bool, app_plays: Vec<(i64, i64, SongRef)>, by_key: HashMap<String, SongRef>, history: Vec<lastfm::Scrobble>) -> Data {
    let mut keys: HashMap<String, String> = HashMap::new();
    let mut key = |s: &str| keys.entry(s.to_string()).or_insert_with(|| match_key(s)).clone();
    let mut play = |t: i64, artist: &str, title: &str, album: &str, song_id: Option<String>, from_app: bool, length: i64| {
        let a = key(artist);
        let album_key = if album.trim().is_empty() { String::new() } else { format!("{a}|{}", key(album)) };
        StatsPlay {
            time: t,
            artist: artist.to_string(),
            title: title.to_string(),
            album: album.to_string(),
            song_id,
            from_app,
            song_key: format!("{a}|{}", key(title)),
            artist_key: a,
            album_key,
            length,
        }
    };
    let app_play = |p: &(i64, i64, SongRef), play: &mut dyn FnMut(i64, &str, &str, &str, Option<String>, bool, i64) -> StatsPlay| {
        let (start, length, s) = p;
        play(*start, &s.artist, &s.title, &s.album, Some(s.id.clone()), true, if *length > 0 { *length } else { s.duration as i64 })
    };
    let mut out = Vec::new();
    if !everything {
        for p in &app_plays {
            out.push(app_play(p, &mut play));
        }
    } else {
        let starts: Vec<i64> = app_plays.iter().map(|p| p.0).collect();
        let mut used = vec![false; starts.len()];
        let mut claim = |t: i64| -> bool {
            let mut i = starts.partition_point(|x| *x < t - 5);
            while i < starts.len() && starts[i] <= t + 5 {
                if !used[i] {
                    used[i] = true;
                    return true;
                }
                i += 1;
            }
            false
        };
        for h in &history {
            let s = by_key.get(&format!("{}|{}", match_key(&h.artist), match_key(&h.title)));
            let from_app = claim(h.time);
            out.push(play(h.time, &h.artist, &h.title, &h.album, s.map(|x| x.id.clone()), from_app, s.map(|x| x.duration as i64).unwrap_or(0)));
        }
        for (i, p) in app_plays.iter().enumerate() {
            if !used[i] {
                out.push(app_play(p, &mut play));
            }
        }
        out.sort_by_key(|p| p.time);
    }
    let now = chrono::Utc::now().timestamp();
    let offset = stats::offset_now();
    let streaks = stats::streaks(&out, now, offset);
    let year_ago = stats::year_ago(&out);
    Data { plays: out, streaks, year_ago }
}

/// The data for the current source, or None while it's being worked out.
fn data() -> Option<Arc<Data>> {
    let everything = with(|s| s.everything) && lastfm::with(|l| l.signed_in());
    let key = DataKey {
        everything,
        plays: app::with(|a| a.state.plays.len()),
        songs: app::with(|a| a.library_rev),
        history: lastfm::with(|l| l.history_version),
    };
    let (have, busy) = with(|s| (s.data_key.as_ref() == Some(&key) && s.data.is_some(), s.busy));
    if have {
        return with(|s| s.data.clone());
    }
    if !busy {
        with(|s| s.busy = true);
        let (app_plays, by_key) = app::with(|a| {
            let mut plays: Vec<(i64, i64, SongRef)> = a.state.plays.iter().filter_map(|p| a.song(&p.song).map(|s| (p.start, p.length, s))).collect();
            plays.sort_by_key(|p| p.0);
            let by_key: HashMap<String, SongRef> = if everything {
                a.songs.iter().map(|s| (format!("{}|{}", match_key(&s.artist), match_key(&s.title)), s.clone())).collect()
            } else {
                HashMap::new()
            };
            (plays, by_key)
        });
        let k = key.clone();
        runtime::bg_then(
            "stats",
            move || {
                let history = if everything { lastfm::read_history() } else { Vec::new() };
                join(everything, app_plays, by_key, history)
            },
            move |d| {
                with(|s| {
                    s.busy = false;
                    s.data = Some(Arc::new(d));
                    s.data_key = Some(k);
                    s.shown = None;
                    s.shown_for.clear();
                });
                rebuild_page(false);
            },
        );
    }
    // Show the last numbers while new ones are worked out, if they're for the same source.
    with(|s| s.data.clone().filter(|_| s.data_key.as_ref().is_some_and(|k| k.everything == everything)))
}

/// What the page shows (a summary or a detail), worked out off the window's thread.
fn shown(route_key: &str, data: &Arc<Data>, make: impl FnOnce(Arc<Data>) -> Shown + Send + 'static) -> Option<Shown> {
    let ready = with(|s| {
        if s.shown_for == route_key {
            s.shown.as_ref().map(|x| match x {
                Shown::Summary(a) => Shown::Summary(a.clone()),
                Shown::Detail(a) => Shown::Detail(a.clone()),
            })
        } else {
            None
        }
    });
    if ready.is_some() {
        return ready;
    }
    if with(|s| s.shown_busy == route_key) {
        return None;
    }
    with(|s| s.shown_busy = route_key.to_string());
    let d = data.clone();
    let k = route_key.to_string();
    runtime::bg_then(
        "stats-summary",
        move || make(d),
        move |x| {
            with(|s| {
                s.shown_for = k;
                s.shown = Some(x);
                s.shown_busy.clear();
                s.selected = -1;
            });
            rebuild_page(false);
        },
    );
    None
}

fn header(title: &str, segments: bool) -> Row {
    Row::Stats { kind: kind::STATS_HEADER, title: title.into(), expanded: segments }
}

fn section(title: &str) -> Row {
    Row::Plain { kind: kind::SECTION, title: title.into(), subtitle: String::new(), detail: String::new() }
}

fn note(text: &str) -> Row {
    Row::Plain { kind: kind::NOTE, title: text.into(), subtitle: String::new(), detail: String::new() }
}

fn song(id: &Option<String>) -> Option<SongRef> {
    id.as_ref().and_then(|id| app::with(|a| a.song(id)))
}

fn cover_of(id: &Option<String>, size: u32) -> Cover {
    song(id).map(|s| Cover::Song(s, size)).unwrap_or(Cover::None)
}

fn entries(rows: &mut Vec<Row>, title: &str, list: &[stats::Entry], k: Kind, everything: bool) {
    if list.is_empty() {
        return;
    }
    rows.push(section(title));
    for (i, e) in list.iter().enumerate() {
        let mut parts = Vec::new();
        if !e.detail.trim().is_empty() {
            parts.push(e.detail.clone());
        }
        parts.push(plays_text(e.plays));
        if everything && e.app_plays > 0 {
            parts.push(format!("{} in Linked Player", e.app_plays));
        }
        rows.push(Row::StatEntry {
            rank: i + 1,
            title: e.name.clone(),
            subtitle: parts.join(" · "),
            cover: cover_of(&e.song_id, 120),
            round: k == Kind::Artist,
            open: format!("entity/{}/{}", k.name(), e.key),
        });
    }
}

fn play_rows(rows: &mut Vec<Row>, list: &[StatsPlay], source: bool, time: bool) {
    for p in list {
        let s = song(&p.song_id);
        rows.push(Row::PlayRow {
            title: p.title.clone(),
            subtitle: if time { format!("{} · {}", p.artist, ago_text(p.time * 1000)) } else { p.artist.clone() },
            cover: s.clone().map(|s| Cover::Song(s, 120)).unwrap_or(Cover::None),
            right: if source { (if p.from_app { "Linked" } else { "Elsewhere" }).into() } else { String::new() },
            from_app: p.from_app,
            song: s,
        });
    }
}

fn set_chart(buckets: &[Bucket], unit: Span, pick: bool) {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let max = buckets.iter().map(|b| b.plays).max().unwrap_or(0).max(1);
    let bars: Vec<Bar> = buckets.iter().map(|b| Bar { value: b.plays as f32 / max as f32, label: SharedString::default() }).collect();
    ui.set_chart(ModelRc::new(VecModel::from(bars)));
    let changed = with(|s| {
        let c = s.buckets != buckets;
        s.buckets = buckets.to_vec();
        s.unit = Some(unit);
        if c {
            s.selected = -1;
        }
        c
    });
    if changed {
        ui.set_chart_selected(-1);
    }
    ui.set_chart_note(ss(&format!("most in one bar: {}", plays_text(max))));
    with(|s| s.entity_kind = if pick { None } else { s.entity_kind });
    show_selection_with(pick);
}

fn show_selection() {
    let pick = with(|s| s.entity_kind.is_none());
    show_selection_with(pick);
}

fn show_selection_with(pick: bool) {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let (sel, b, unit) = with(|s| (s.selected, s.buckets.get(s.selected.max(0) as usize).copied(), s.unit));
    ui.set_chart_selected(sel);
    match (sel >= 0, b, unit) {
        (true, Some(b), Some(unit)) => {
            ui.set_chart_top_text(ss(&format!("{} plays", b.plays)));
            ui.set_chart_pick_open(pick);
            ui.set_chart_pick_title(ss(&bucket_label(&b, unit)));
            ui.set_chart_pick_detail(ss(&plays_text(b.plays)));
            if !pick {
                ui.set_chart_note(ss(&format!("{}: {}", bucket_label(&b, unit), plays_text(b.plays))));
            }
        }
        _ => {
            ui.set_chart_top_text(ss(" "));
            ui.set_chart_pick_open(false);
        }
    }
}

fn set_heat(heat: &[[usize; 24]; 7]) {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let most = heat.iter().flat_map(|r| r.iter()).copied().max().unwrap_or(0).max(1);
    let mut v = Vec::with_capacity(168);
    let mut counts = Vec::with_capacity(168);
    for row in heat {
        for n in row {
            v.push(*n as f32 / most as f32);
            counts.push(*n as i32);
        }
    }
    ui.set_heat(ModelRc::new(VecModel::from(v)));
    ui.set_heat_counts(ModelRc::new(VecModel::from(counts)));
    if with(|s| s.heat != *heat) {
        ui.set_heat_selected(-1);
        ui.set_heat_text(ss(" "));
    }
    with(|s| s.heat = *heat);
}

fn habits(list: Vec<(String, &str, String)>) {
    if let Some(w) = win() {
        let v: Vec<Habit> = list.into_iter().map(|(value, label, detail)| Habit { value: ss(&value), label: ss(label), detail: ss(&detail) }).collect();
        w.global::<Ui>().set_habits(ModelRc::new(VecModel::from(v)));
    }
}

/// The rows of the Stats page or one of its detail pages.
pub fn page(route: &Route) -> Page {
    // Signed in but no Last.fm history here yet: bring it in once (from the server when another
    // device already imported it, else from Last.fm), so Everything has something to show.
    let (signed, count, busy) = lastfm::with(|l| (l.signed_in(), l.history_count, l.history_busy));
    if signed && count == 0 && !busy && !AUTO_IMPORT.with(|t| t.replace(true)) {
        crate::debug_log::info("lastfm", "No Last.fm history on this PC yet: bringing it in for Stats");
        lastfm::update_history();
    }
    let everything = with(|s| s.everything) && lastfm::with(|l| l.signed_in());
    if !lastfm::with(|l| l.signed_in()) {
        with(|s| s.everything = false);
    }
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        ui.set_stats_source(ss(if everything { "everything" } else { "app" }));
        ui.set_stats_period(ss(PERIODS[with(|s| s.period)].0));
    }
    match route {
        Route::StatsDetail(r) if r.starts_with("period/") => period_page(r, everything),
        Route::StatsDetail(r) => entity_page(r, everything),
        _ => main_page(everything),
    }
}

fn loading(title: &str, segments: bool) -> Page {
    Page { rows: vec![header(title, segments), note("Working it out…")], header: Header::default(), ..Default::default() }
}

fn main_page(everything: bool) -> Page {
    let title = "Listening Stats";
    // Everything without a Last.fm history would only repeat Linked Player's numbers.
    let (count, busy, status) = lastfm::with(|l| (l.history_count, l.history_busy, l.history_status.clone()));
    if everything && count == 0 {
        let text = if busy {
            format!("Bringing in your Last.fm history… {}", status.unwrap_or_default())
        } else {
            "Your Last.fm history isn't on this PC yet. Import it below to see all your listening here.".to_string()
        };
        return Page { rows: vec![header(title, true), note(&text), Row::Stats { kind: kind::LASTFM, title: String::new(), expanded: false }], ..Default::default() };
    }
    let Some(data) = data() else { return loading(title, true) };
    let period = with(|s| s.period);
    let key = format!("main|{everything}|{period}|{}", data.plays.len());
    let from = start_of(period);
    let Some(Shown::Summary(s)) = shown(&key, &data, move |d| {
        let now = chrono::Utc::now().timestamp();
        Shown::Summary(Arc::new(stats::summary(&d.plays, from, None, None, 10, now, stats::offset_now())))
    }) else {
        return loading(title, true);
    };
    let mut rows = vec![header(title, true)];
    if s.plays == 0 {
        rows.push(note(if everything { "No plays in this period." } else { "No plays counted yet. A song counts once you've played half of it (or 4 minutes)." }));
        rows.push(Row::Stats { kind: kind::LASTFM, title: String::new(), expanded: false });
        return Page { rows, ..Default::default() };
    }
    // The recap card.
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        let now = chrono::Utc::now().timestamp();
        ui.set_recap_title(ss(&match period {
            0 => stats::fmt("%B %Y", now),
            1 => stats::fmt("%Y", now),
            _ => "All Time".into(),
        }));
        let mut st = vec![(group_digits(s.plays), "plays".to_string())];
        if !everything || s.seconds > 0 {
            st.push((listened(s.seconds), if everything { "in your library".into() } else { "listened".into() }));
        }
        if everything {
            st.push((format!("{}%", (s.app_plays * 100 + s.plays / 2) / s.plays.max(1)), "in Linked Player".into()));
        } else {
            st.push((group_digits(s.artists), if s.artists == 1 { "artist".into() } else { "artists".into() }));
        }
        ui.set_recap_stats(ModelRc::new(VecModel::from(st.into_iter().map(|(v, l)| Habit { value: ss(&v), label: ss(&l), detail: SharedString::default() }).collect::<Vec<_>>())));
        let mut keys = Vec::new();
        match s.top_artists.first() {
            Some(a) => {
                ui.set_recap_artist(ss(&a.name));
                ui.set_recap_artist_detail(ss(&plays_text(a.plays)));
                keys.push((a.key.clone(), 0));
            }
            None => ui.set_recap_artist(SharedString::default()),
        }
        match s.top_songs.first() {
            Some(x) => {
                ui.set_recap_song(ss(&x.name));
                ui.set_recap_song_detail(ss(&format!("{} · {}", x.detail, plays_text(x.plays))));
                keys.push((x.key.clone(), 1));
            }
            None => ui.set_recap_song(SharedString::default()),
        }
        with(|st| st.recap_keys = keys);
        recap_images(&s);
    }
    set_chart(&s.buckets, s.unit, true);
    rows.push(Row::Stats { kind: kind::RECAP, title: String::new(), expanded: false });
    rows.push(section("Plays"));
    rows.push(Row::Stats { kind: kind::CHART, title: String::new(), expanded: false });
    entries(&mut rows, "Top Songs", &s.top_songs, Kind::Song, everything);
    entries(&mut rows, "Top Artists", &s.top_artists, Kind::Artist, everything);
    entries(&mut rows, "Top Albums", &s.top_albums, Kind::Album, everything);
    rows.push(section("Listening Habits"));
    set_heat(&s.heat);
    rows.push(Row::Stats { kind: kind::HEAT, title: String::new(), expanded: false });
    habits(vec![
        (
            s.busiest_day.map(|d| stats::fmt("%-d %b %Y", d)).unwrap_or_else(|| "–".into()),
            "busiest day",
            if s.busiest_day_plays > 0 { plays_text(s.busiest_day_plays) } else { String::new() },
        ),
        (data.streaks.current.to_string(), "day streak now", String::new()),
        (
            data.streaks.longest.to_string(),
            "longest streak",
            data.streaks.longest_end.map(|e| format!("ended {}", stats::fmt("%-d %b %Y", e))).unwrap_or_default(),
        ),
    ]);
    rows.push(Row::Stats { kind: kind::HABITS, title: String::new(), expanded: false });
    entries(&mut rows, "New to You", &s.discoveries, Kind::Artist, everything);
    if !data.year_ago.is_empty() {
        rows.push(section("One Year Ago Today"));
        play_rows(&mut rows, &data.year_ago[..data.year_ago.len().min(15)], everything, false);
    }
    if everything {
        rows.push(section("Recent Plays"));
        play_rows(&mut rows, &s.recent[..s.recent.len().min(25)], true, true);
    }
    rows.push(Row::Stats { kind: kind::LASTFM, title: String::new(), expanded: false });
    Page { rows, ..Default::default() }
}

fn recap_images(s: &Summary) {
    let Some(w) = win() else { return };
    let ui = w.global::<Ui>();
    let a = s.top_artists.first().and_then(|e| song(&e.song_id)).and_then(|x| crate::artwork::cover(&x, 150));
    ui.set_recap_artist_has_image(a.is_some());
    ui.set_recap_artist_image(a.unwrap_or_default());
    let b = s.top_songs.first().and_then(|e| song(&e.song_id)).and_then(|x| crate::artwork::cover(&x, 150));
    ui.set_recap_song_has_image(b.is_some());
    ui.set_recap_song_image(b.unwrap_or_default());
}

fn period_page(r: &str, everything: bool) -> Page {
    let parts: Vec<&str> = r.trim_start_matches("period/").splitn(3, '/').collect();
    let (from, to, label) = (parts.first().and_then(|x| x.parse().ok()).unwrap_or(0i64), parts.get(1).and_then(|x| x.parse().ok()).unwrap_or(0i64), parts.get(2).copied().unwrap_or(""));
    let Some(data) = data() else { return loading(label, false) };
    let key = format!("{r}|{everything}|{}", data.plays.len());
    let Some(Shown::Summary(s)) = shown(&key, &data, move |d| {
        let now = chrono::Utc::now().timestamp();
        Shown::Summary(Arc::new(stats::summary(&d.plays, from, Some(to), Some(Span::Day), 25, now, stats::offset_now())))
    }) else {
        return loading(label, false);
    };
    let mut rows = vec![header(label, false)];
    habits(vec![
        (group_digits(s.plays), "plays", String::new()),
        (group_digits(s.artists), "artists", String::new()),
        (group_digits(s.songs), "songs", String::new()),
    ]);
    rows.push(Row::Stats { kind: kind::HABITS, title: String::new(), expanded: false });
    entries(&mut rows, "Top Songs", &s.top_songs, Kind::Song, everything);
    entries(&mut rows, "Top Artists", &s.top_artists, Kind::Artist, everything);
    entries(&mut rows, "Top Albums", &s.top_albums, Kind::Album, everything);
    Page { rows, ..Default::default() }
}

fn entity_page(r: &str, everything: bool) -> Page {
    let rest = r.trim_start_matches("entity/");
    let (kind_name, key) = rest.split_once('/').unwrap_or((rest, ""));
    let k = Kind::parse(kind_name);
    let Some(data) = data() else { return loading("", false) };
    let cache = format!("{r}|{everything}|{}", data.plays.len());
    let key2 = key.to_string();
    let Some(Shown::Detail(x)) = shown(&cache, &data, move |d| Shown::Detail(Arc::new(stats::detail(&d.plays, k, &key2, chrono::Utc::now().timestamp())))) else {
        return loading("", false);
    };
    let s = song(&x.song_id);
    with(|st| {
        st.entity_song = s.clone();
        st.entity_kind = Some(k);
    });
    if let Some(w) = win() {
        let ui = w.global::<Ui>();
        let img = s.as_ref().and_then(|s| crate::artwork::cover(s, 400));
        ui.set_hero_has_image(img.is_some());
        ui.set_hero_image(img.unwrap_or_default());
        if everything {
            ui.set_share_fraction(if x.plays == 0 { 0.0 } else { x.app_plays as f32 / x.plays as f32 });
            ui.set_share_app(ss(&format!("{} in Linked Player", group_digits(x.app_plays))));
            ui.set_share_elsewhere(ss(&format!("{} elsewhere", group_digits(x.plays - x.app_plays))));
        }
    }
    habits(vec![
        (group_digits(x.plays), "plays", String::new()),
        (x.first.map(stats::short_date).unwrap_or_else(|| "–".into()), "first played", String::new()),
        (x.last.map(|t| ago_text(t * 1000)).unwrap_or_else(|| "–".into()), "last played", String::new()),
    ]);
    let mut rows = vec![header(&x.name, false)];
    rows.push(Row::Entity {
        subtitle: x.detail.clone(),
        button: if s.is_some() { (if k == Kind::Song { "Play" } else { "Open in Library" }).into() } else { String::new() },
        round: k == Kind::Artist,
    });
    if everything {
        rows.push(Row::Stats { kind: kind::SHARE, title: String::new(), expanded: false });
    }
    rows.push(section("Plays Over Time"));
    with(|st| st.entity_kind = Some(k));
    set_chart(&x.buckets, x.unit, false);
    with(|st| st.entity_kind = Some(k));
    rows.push(Row::Stats { kind: kind::CHART, title: String::new(), expanded: false });
    entries(&mut rows, "Top Songs", &x.top_songs, Kind::Song, everything);
    entries(&mut rows, "Top Albums", &x.top_albums, Kind::Album, everything);
    Page { rows, ..Default::default() }
}

/// The entity page's button: Play the song, or open the artist or album in the library.
pub fn open_entity() {
    let (s, k) = with(|st| (st.entity_song.clone(), st.entity_kind));
    let (Some(s), Some(k)) = (s, k) else { return };
    match k {
        Kind::Song => player::play(vec![s], 0, None),
        Kind::Artist => open(Route::Artist(s.library_artist().to_string())),
        Kind::Album => open(Route::Album(s.album_id.clone())),
    }
}

pub fn cover_arrived(key: &str) {
    let on_stats = st(|s| matches!(s.stack.last(), Some(Route::Stats) | Some(Route::StatsDetail(_))));
    if !on_stats || !(key.ends_with("@150") || key.ends_with("@400")) {
        return;
    }
    let shown = with(|s| match &s.shown {
        Some(Shown::Summary(x)) => Some(x.clone()),
        _ => None,
    });
    match shown {
        Some(s) => recap_images(&s),
        None => {
            let s = with(|st| st.entity_song.clone());
            if let (Some(s), Some(w)) = (s, win()) {
                let img = crate::artwork::cover(&s, 400);
                let ui = w.global::<Ui>();
                ui.set_hero_has_image(img.is_some());
                ui.set_hero_image(img.unwrap_or_default());
            }
        }
    }
}
