//! Listening Stats, as on the phones: this app's plays on every device (server sync) or
//! Everything (joined with the Last.fm history). A scrobble came from Linked Player when one of
//! its plays started within 5 seconds of it. All the counting happens off the window's thread.

use super::lazy_list::Cover;
use super::page_row::{note, plain, Pick, Row};
use super::pages::{Header, Page};
use super::{choice, list, nav, ss, with_ui, Route};
use crate::app;
use crate::core::stats::{self, Bucket, Detail, Entry, Kind, Span, StatsPlay, Streaks, Summary};
use crate::lastfm;
use crate::model::{ago_text, count, digits, dotted, match_key, now_ms, SongRef};
use crate::runtime;
use crate::{Bar, Habit, Item, RowKind, Ui};
use std::cell::RefCell;
use std::collections::HashMap;
use std::sync::Arc;

/// The plays the numbers are made from.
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

/// What a page shows.
#[derive(Clone)]
enum Numbers {
    Summary(Arc<Summary>),
    Detail(Arc<Detail>),
}

/// The page they're for, its period, and the plays they were made from.
type NumbersKey = (Route, usize, DataKey);

#[derive(Default)]
struct Chart {
    buckets: Vec<Bucket>,
    unit: Option<Span>,
    selected: Option<usize>,
    /// A bar opens a page with that time's plays.
    opens: bool,
}

#[derive(Default)]
struct State {
    everything: bool,
    period: usize,
    data: Option<(DataKey, Arc<Data>)>,
    data_busy: bool,
    numbers: Option<(NumbersKey, Numbers)>,
    numbers_busy: Option<NumbersKey>,
    chart: Chart,
    heat: [[usize; 24]; 7],
    /// This run already brought the Last.fm history in by itself (once is enough).
    imported: bool,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::default();
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with_borrow_mut(f)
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
        format!("{} h", digits(h as usize))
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

pub fn start(ui: &Ui) {
    ui.set_stats_periods(list(PERIODS.iter().map(|(id, label)| choice(id, label))));
    ui.on_stats_pick_source(|id| {
        with(|s| s.everything = id == "everything");
        let stale = lastfm::with(|l| l.history_count > 0 && now_ms() - l.history_updated > 3_600_000);
        if id == "everything" && stale {
            lastfm::update_history();
        }
        nav::rebuild();
    });
    ui.on_stats_pick_period(|id| {
        with(|s| s.period = PERIODS.iter().position(|(p, _)| *p == id.as_str()).unwrap_or(0));
        nav::rebuild();
    });
    ui.on_chart_select(|i| {
        with(|s| s.chart.selected = usize::try_from(i).ok());
        with_ui(show_bar);
    });
    ui.on_chart_open(|| {
        let bar = with(|s| Some((*s.chart.buckets.get(s.chart.selected?)?, s.chart.unit?)));
        if let Some((b, unit)) = bar {
            nav::open(Route::StatsPeriod(b.start, b.end, bucket_label(&b, unit)));
        }
    });
    ui.on_heat_select(|c| {
        const DAYS: [&str; 7] = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
        let (d, h) = ((c / 24).clamp(0, 6) as usize, (c % 24).max(0) as usize);
        let plays = with(|s| s.heat[d][h]);
        with_ui(|ui| {
            ui.set_heat_selected(c);
            ui.set_heat_text(ss(format!("{}s, {}–{}: {}", DAYS[d], hour(h), hour((h + 1) % 24), count(plays, "play"))));
        });
    });
    ui.on_lastfm_import(|| {
        lastfm::update_history();
        with(|s| s.everything = true);
        nav::rebuild();
    });
    refresh_lastfm();
}

/// The Last.fm card, and whether there's an Everything to show.
pub fn refresh_lastfm() {
    let app = choice("app", "Linked Player");
    with_ui(|ui| {
        lastfm::with(|l| {
            let detail = if !l.signed_in() {
                "Sign in to Last.fm in Settings to bring in your listening from other apps and devices.".into()
            } else if let Some(s) = &l.history_status {
                s.clone()
            } else if l.history_busy {
                "Importing…".into()
            } else if l.history_count == 0 {
                "Brings in every scrobble, from any app, so you can see all your listening and which plays came from Linked Player. Taken from your server if another device already imported it.".into()
            } else {
                format!("{} scrobbles · updated {} · checks daily", digits(l.history_count as usize), ago_text(l.history_updated))
            };
            ui.set_lastfm_import_title(ss(if l.history_count == 0 { "Import your Last.fm history" } else { "Update from Last.fm" }));
            ui.set_lastfm_import_detail(ss(detail));
            ui.set_lastfm_import_enabled(l.signed_in() && !l.history_busy);
            ui.set_lastfm_import_busy(l.history_busy);
            ui.set_stats_sources(list(if l.signed_in() { vec![app, choice("everything", "Everything")] } else { vec![app] }));
        })
    });
}

// ---------------- The numbers ----------------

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

/// The plays of the current source, or None while they're being worked out.
fn data(everything: bool) -> Option<(DataKey, Arc<Data>)> {
    let key = app::with(|a| DataKey {
        everything,
        plays: a.state.plays.len(),
        songs: a.library_rev,
        history: lastfm::with(|l| l.history_version),
    });
    let have = with(|s| s.data.clone());
    let fresh = have.as_ref().is_some_and(|(k, _)| *k == key);
    if !fresh && !with(|s| std::mem::replace(&mut s.data_busy, true)) {
        let (app_plays, by_key) = app::with(|a| {
            let mut plays: Vec<(i64, i64, SongRef)> = a.state.plays.iter().filter_map(|p| a.song(&p.song).map(|s| (p.start, p.length, s))).collect();
            plays.sort_by_key(|p| p.0);
            let songs = a.songs.iter().filter(|_| everything);
            (plays, songs.map(|s| (format!("{}|{}", match_key(&s.artist), match_key(&s.title)), s.clone())).collect())
        });
        runtime::bg_then(
            "stats",
            move || {
                let history = if everything { lastfm::read_history() } else { Vec::new() };
                join(everything, app_plays, by_key, history)
            },
            move |d| {
                with(|s| {
                    s.data_busy = false;
                    s.data = Some((key, Arc::new(d)));
                });
                nav::rebuild();
            },
        );
    }
    // The last numbers show while new ones are worked out, if they're for the same source.
    have.filter(|(k, _)| k.everything == everything)
}

/// A page's numbers, worked out off the window's thread. None until they're there.
fn numbers(route: &Route, (data_key, data): (DataKey, Arc<Data>), make: impl FnOnce(&Data) -> Numbers + Send + 'static) -> Option<Numbers> {
    let key = (route.clone(), with(|s| s.period), data_key);
    if let Some((k, n)) = with(|s| s.numbers.clone()) {
        if k == key {
            return Some(n);
        }
    }
    if with(|s| s.numbers_busy.replace(key.clone())).as_ref() == Some(&key) {
        return None;
    }
    runtime::bg_then("stats-numbers", move || make(&data), move |n| {
        // One for a page that's no longer wanted is dropped.
        if with(|s| s.numbers_busy.take_if(|k| *k == key)).is_some() {
            with(|s| s.numbers = Some((key, n)));
            nav::rebuild();
        }
    });
    None
}

// ---------------- The pages ----------------

/// The rows of the Stats page or one of its detail pages.
pub fn page(route: &Route) -> Page {
    // Signed in but no Last.fm history here yet: bring it in once (from the server when another
    // device already imported it, else from Last.fm), so Everything has something to show.
    let (signed_in, none_yet) = lastfm::with(|l| (l.signed_in(), l.history_count == 0 && !l.history_busy));
    if signed_in && none_yet && !with(|s| std::mem::replace(&mut s.imported, true)) {
        crate::debug_log::info("lastfm", "No Last.fm history on this PC yet: bringing it in for Stats");
        lastfm::update_history();
    }
    let (everything, period) = with(|s| {
        s.everything &= signed_in;
        (s.everything, s.period)
    });
    with_ui(|ui| {
        ui.set_stats_source(ss(if everything { "everything" } else { "app" }));
        ui.set_stats_period(ss(PERIODS[period].0));
    });
    let page = match route {
        Route::StatsPeriod(from, to, label) => period_page(route, everything, *from, *to, label),
        Route::StatsOf(k, key) => entity_page(route, everything, *k, key),
        _ => main_page(everything, period),
    };
    page.unwrap_or_else(|| {
        let title = match route {
            Route::Stats => MAIN_TITLE,
            Route::StatsPeriod(_, _, label) => label,
            _ => "",
        };
        Page { rows: vec![header(title, *route == Route::Stats), note("Working it out…")], ..Default::default() }
    })
}

const MAIN_TITLE: &str = "Listening Stats";

/// A stats page's title; [choices]: with the source and period to pick.
fn header(title: &str, choices: bool) -> Row {
    Row::Plain(Item { kind: RowKind::StatsHeader, title: ss(title), expanded: choices, ..Default::default() })
}

fn part(kind: RowKind) -> Row {
    plain(kind, "")
}

fn section(title: &str) -> Row {
    plain(RowKind::Section, title)
}

fn song(id: &Option<String>) -> Option<SongRef> {
    app::with(|a| a.song(id.as_ref()?))
}

fn cover(song: &Option<SongRef>, size: u32) -> Cover {
    Cover::of(song.as_slice(), size)
}

fn entries(rows: &mut Vec<Row>, title: &str, entries: &[Entry], k: Kind) {
    if entries.is_empty() {
        return;
    }
    rows.push(section(title));
    let everything = with(|s| s.everything);
    rows.extend(entries.iter().enumerate().map(|(i, e)| {
        let in_app = if everything && e.app_plays > 0 { format!("{} in Linked Player", e.app_plays) } else { String::new() };
        Row::Picture {
            item: Item {
                kind: RowKind::Ranked,
                track: ss((i + 1).to_string()),
                title: ss(&e.name),
                subtitle: ss(dotted([&e.detail, &count(e.plays, "play"), &in_app])),
                round: k == Kind::Artist,
                ..Default::default()
            },
            cover: cover(&song(&e.song_id), 120),
            open: Some(Route::StatsOf(k, e.key.clone())),
            songs: Vec::new(),
        }
    }));
}

fn play_rows(rows: &mut Vec<Row>, plays: &[StatsPlay], source: bool, time: bool) {
    rows.extend(plays.iter().map(|p| {
        let s = song(&p.song_id);
        Row::Picture {
            item: Item {
                kind: RowKind::Play,
                title: ss(&p.title),
                subtitle: ss(if time { dotted([&p.artist, &ago_text(p.time * 1000)]) } else { p.artist.clone() }),
                detail: ss(if !source { "" } else if p.from_app { "Linked" } else { "Elsewhere" }),
                dimmed: !p.from_app,
                ..Default::default()
            },
            cover: cover(&s, 120),
            open: None,
            songs: s.into_iter().collect(),
        }
    }));
}

fn main_page(everything: bool, period: usize) -> Option<Page> {
    let mut rows = vec![header(MAIN_TITLE, true)];
    let done = |rows| Some(Page { rows, ..Default::default() });
    // Everything without a Last.fm history would only repeat Linked Player's numbers.
    if everything && lastfm::with(|l| l.history_count == 0) {
        rows.push(note(lastfm::with(|l| match (l.history_busy, &l.history_status) {
            (true, status) => format!("Bringing in your Last.fm history… {}", status.as_deref().unwrap_or("")),
            _ => "Your Last.fm history isn't on this PC yet. Import it below to see all your listening here.".into(),
        })));
        rows.push(part(RowKind::Lastfm));
        return done(rows);
    }
    let data = data(everything)?;
    let (streaks, year_ago) = (data.1.clone(), data.1.clone());
    let from = start_of(period);
    let Numbers::Summary(s) = numbers(&Route::Stats, data, move |d| {
        Numbers::Summary(Arc::new(stats::summary(&d.plays, from, None, None, 10, now_ms() / 1000, stats::offset_now())))
    })?
    else {
        return None;
    };
    if s.plays == 0 {
        rows.push(note(if everything { "No plays in this period." } else { "No plays counted yet. A song counts once you've played half of it (or 4 minutes)." }));
        rows.push(part(RowKind::Lastfm));
        return done(rows);
    }
    rows.push(recap(&s, everything, period));
    rows.push(section("Plays"));
    set_chart(&s.buckets, s.unit, true);
    rows.push(part(RowKind::Chart));
    entries(&mut rows, "Top Songs", &s.top_songs, Kind::Song);
    entries(&mut rows, "Top Artists", &s.top_artists, Kind::Artist);
    entries(&mut rows, "Top Albums", &s.top_albums, Kind::Album);
    rows.push(section("Listening Habits"));
    set_heat(&s.heat);
    rows.push(part(RowKind::Heat));
    let streaks = &streaks.streaks;
    let day = |t: i64| stats::fmt("%-d %b %Y", t);
    habits([
        (
            s.busiest_day.map_or("–".into(), day),
            "busiest day",
            if s.busiest_day_plays > 0 { count(s.busiest_day_plays, "play") } else { String::new() },
        ),
        (streaks.current.to_string(), "day streak now", String::new()),
        (streaks.longest.to_string(), "longest streak", streaks.longest_end.map(|e| format!("ended {}", day(e))).unwrap_or_default()),
    ]);
    rows.push(part(RowKind::Habits));
    entries(&mut rows, "New to You", &s.discoveries, Kind::Artist);
    let year_ago = &year_ago.year_ago;
    if !year_ago.is_empty() {
        rows.push(section("One Year Ago Today"));
        play_rows(&mut rows, &year_ago[..year_ago.len().min(15)], everything, false);
    }
    if everything {
        rows.push(section("Recent Plays"));
        play_rows(&mut rows, &s.recent[..s.recent.len().min(25)], true, true);
    }
    rows.push(part(RowKind::Lastfm));
    done(rows)
}

/// The card on top: the period's totals, and its top artist and song.
fn recap(s: &Summary, everything: bool, period: usize) -> Row {
    let now = now_ms() / 1000;
    let mut totals = vec![(digits(s.plays), "plays")];
    if !everything || s.seconds > 0 {
        totals.push((listened(s.seconds), if everything { "in your library" } else { "listened" }));
    }
    totals.push(if everything {
        (format!("{}%", (s.app_plays * 100 + s.plays / 2) / s.plays.max(1)), "in Linked Player")
    } else {
        (digits(s.artists), if s.artists == 1 { "artist" } else { "artists" })
    });
    with_ui(|ui| {
        ui.set_recap_title(ss(match period {
            0 => stats::fmt("%B %Y", now),
            1 => stats::fmt("%Y", now),
            _ => "All Time".into(),
        }));
        ui.set_recap_stats(list(totals.iter().map(|(value, label)| habit(value, label, ""))));
    });
    let pick = |k: Kind, e: &Entry, detail: String| Pick {
        name: e.name.clone(),
        detail,
        cover: cover(&song(&e.song_id), 150),
        open: Route::StatsOf(k, e.key.clone()),
    };
    let artist = s.top_artists.first().map(|e| pick(Kind::Artist, e, count(e.plays, "play")));
    let top_song = s.top_songs.first().map(|e| pick(Kind::Song, e, dotted([&e.detail, &count(e.plays, "play")])));
    Row::Recap { picks: artist.into_iter().chain(top_song).collect() }
}

fn period_page(route: &Route, everything: bool, from: i64, to: i64, label: &str) -> Option<Page> {
    let Numbers::Summary(s) = numbers(route, data(everything)?, move |d| {
        Numbers::Summary(Arc::new(stats::summary(&d.plays, from, Some(to), Some(Span::Day), 25, now_ms() / 1000, stats::offset_now())))
    })?
    else {
        return None;
    };
    let mut rows = vec![header(label, false)];
    habits([(s.plays, "plays"), (s.artists, "artists"), (s.songs, "songs")].map(|(n, what)| (digits(n), what, String::new())));
    rows.push(part(RowKind::Habits));
    entries(&mut rows, "Top Songs", &s.top_songs, Kind::Song);
    entries(&mut rows, "Top Artists", &s.top_artists, Kind::Artist);
    entries(&mut rows, "Top Albums", &s.top_albums, Kind::Album);
    Some(Page { rows, ..Default::default() })
}

fn entity_page(route: &Route, everything: bool, k: Kind, key: &str) -> Option<Page> {
    let key = key.to_string();
    let Numbers::Detail(x) = numbers(route, data(everything)?, move |d| Numbers::Detail(Arc::new(stats::detail(&d.plays, k, &key, now_ms() / 1000))))? else {
        return None;
    };
    let s = song(&x.song_id);
    let mut rows = vec![header(&x.name, false)];
    rows.push(Row::Entity {
        item: Item {
            kind: RowKind::Entity,
            subtitle: ss(&x.detail),
            detail: ss(match (&s, k) {
                (None, _) => "",
                (_, Kind::Song) => "Play",
                _ => "Open in Library",
            }),
            round: k == Kind::Artist,
            ..Default::default()
        },
        is: s.clone().map(|s| (k, s)),
    });
    habits([
        (digits(x.plays), "plays", String::new()),
        (x.first.map_or("–".into(), stats::short_date), "first played", String::new()),
        (x.last.map_or("–".into(), |t| ago_text(t * 1000)), "last played", String::new()),
    ]);
    if everything {
        with_ui(|ui| {
            ui.set_share_fraction(x.app_plays as f32 / x.plays.max(1) as f32);
            ui.set_share_app(ss(format!("{} in Linked Player", digits(x.app_plays))));
            ui.set_share_elsewhere(ss(format!("{} elsewhere", digits(x.plays - x.app_plays))));
        });
        rows.push(part(RowKind::Share));
    }
    rows.push(section("Plays Over Time"));
    set_chart(&x.buckets, x.unit, false);
    rows.push(part(RowKind::Chart));
    entries(&mut rows, "Top Songs", &x.top_songs, Kind::Song);
    entries(&mut rows, "Top Albums", &x.top_albums, Kind::Album);
    Some(Page { rows, header: Header { cover: cover(&s, 400), ..Default::default() }, ..Default::default() })
}

// ---------------- The cards ----------------

fn set_chart(buckets: &[Bucket], unit: Span, opens: bool) {
    let max = buckets.iter().map(|b| b.plays).max().unwrap_or(0).max(1);
    with(|s| {
        // Another chart: no bar is picked.
        let selected = s.chart.selected.filter(|_| s.chart.buckets == buckets);
        s.chart = Chart { buckets: buckets.to_vec(), unit: Some(unit), selected, opens };
    });
    with_ui(|ui| {
        ui.set_chart(list(buckets.iter().map(|b| Bar { value: b.plays as f32 / max as f32, ..Default::default() })));
        ui.set_chart_note(ss(format!("most in one bar: {}", count(max, "play"))));
        show_bar(ui);
    });
}

/// The picked bar's plays, over the chart and under it.
fn show_bar(ui: &Ui) {
    let (selected, bar, opens) = with(|s| (s.chart.selected, s.chart.selected.and_then(|i| Some((*s.chart.buckets.get(i)?, s.chart.unit?))), s.chart.opens));
    ui.set_chart_selected(selected.map_or(-1, |i| i as i32));
    ui.set_chart_pick_open(bar.is_some() && opens);
    let Some((b, unit)) = bar else {
        ui.set_chart_top_text(ss(" "));
        return;
    };
    let (label, plays) = (bucket_label(&b, unit), count(b.plays, "play"));
    ui.set_chart_top_text(ss(&plays));
    if opens {
        ui.set_chart_pick_title(ss(label));
        ui.set_chart_pick_detail(ss(plays));
    } else {
        ui.set_chart_note(ss(format!("{label}: {plays}")));
    }
}

fn set_heat(heat: &[[usize; 24]; 7]) {
    let most = heat.iter().flatten().copied().max().unwrap_or(0).max(1);
    let new = with(|s| std::mem::replace(&mut s.heat, *heat) != *heat);
    with_ui(|ui| {
        ui.set_heat(list(heat.iter().flatten().map(|n| *n as f32 / most as f32).collect::<Vec<_>>()));
        ui.set_heat_counts(list(heat.iter().flatten().map(|n| *n as i32).collect::<Vec<_>>()));
        if new {
            ui.set_heat_selected(-1);
            ui.set_heat_text(ss(" "));
        }
    });
}

fn habit(value: &str, label: &str, detail: &str) -> Habit {
    Habit { value: ss(value), label: ss(label), detail: ss(detail) }
}

fn habits(three: [(String, &str, String); 3]) {
    with_ui(|ui| ui.set_habits(list(three.iter().map(|(value, label, detail)| habit(value, label, detail)))));
}
