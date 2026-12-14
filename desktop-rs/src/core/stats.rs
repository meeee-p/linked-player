//! The numbers behind Stats (port of StatsEngine.kt). Times are epoch seconds; days and buckets
//! follow the PC's time zone. Weeks start on Monday.
use chrono::{Datelike, Duration, Local, LocalResult, NaiveDate, TimeZone};
use std::collections::{BTreeSet, HashMap, HashSet};

#[derive(Clone, Debug)]
pub struct StatsPlay {
    pub time: i64,
    pub artist: String,
    pub title: String,
    pub album: String,
    pub song_id: Option<String>,
    pub from_app: bool,
    pub artist_key: String,
    pub song_key: String,
    pub album_key: String,
    pub length: i64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Span {
    Day,
    Week,
    Month,
    Year,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Bucket {
    pub start: i64,
    pub end: i64,
    pub plays: usize,
}

#[derive(Clone, Debug)]
pub struct Entry {
    pub key: String,
    pub name: String,
    pub detail: String,
    pub plays: usize,
    pub app_plays: usize,
    pub song_id: Option<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    Song,
    Artist,
    Album,
}

impl Kind {
    pub fn name(self) -> &'static str {
        match self {
            Kind::Song => "Song",
            Kind::Artist => "Artist",
            Kind::Album => "Album",
        }
    }
    pub fn parse(s: &str) -> Kind {
        match s {
            "Artist" => Kind::Artist,
            "Album" => Kind::Album,
            _ => Kind::Song,
        }
    }
}

pub struct Summary {
    pub plays: usize,
    pub app_plays: usize,
    pub artists: usize,
    pub songs: usize,
    pub seconds: i64,
    pub top_songs: Vec<Entry>,
    pub top_artists: Vec<Entry>,
    pub top_albums: Vec<Entry>,
    pub recent: Vec<StatsPlay>,
    pub unit: Span,
    pub buckets: Vec<Bucket>,
    /// Plays by weekday (0 = Monday) and hour.
    pub heat: [[usize; 24]; 7],
    pub busiest_day: Option<i64>,
    pub busiest_day_plays: usize,
    pub discoveries: Vec<Entry>,
    pub days_listened: usize,
}

pub struct Streaks {
    pub longest: usize,
    pub longest_end: Option<i64>,
    pub current: usize,
}

pub struct Detail {
    pub plays: usize,
    pub app_plays: usize,
    pub first: Option<i64>,
    pub last: Option<i64>,
    pub unit: Span,
    pub buckets: Vec<Bucket>,
    pub top_songs: Vec<Entry>,
    pub top_albums: Vec<Entry>,
    pub name: String,
    pub detail: String,
    pub song_id: Option<String>,
}

pub fn day(t: i64, offset: i64) -> i64 {
    (t + offset).div_euclid(86_400)
}

pub fn offset_now() -> i64 {
    Local::now().offset().local_minus_utc() as i64
}

pub fn lower_bound(plays: &[StatsPlay], t: i64) -> usize {
    plays.partition_point(|p| p.time < t)
}

struct Counter<'a> {
    first: &'a StatsPlay,
    plays: usize,
    app: usize,
    song_id: Option<String>,
}

fn add<'a>(m: &mut HashMap<String, Counter<'a>>, key: &str, p: &'a StatsPlay) {
    let c = m.entry(key.to_string()).or_insert(Counter { first: p, plays: 0, app: 0, song_id: None });
    c.plays += 1;
    if p.from_app {
        c.app += 1;
    }
    if c.song_id.is_none() {
        c.song_id = p.song_id.clone();
    }
}

fn top(d: &HashMap<String, Counter>, n: usize, name: impl Fn(&StatsPlay) -> String, detail: impl Fn(&StatsPlay) -> String) -> Vec<Entry> {
    let mut v: Vec<(&String, &Counter)> = d.iter().collect();
    v.sort_by(|a, b| b.1.plays.cmp(&a.1.plays).then(a.0.cmp(b.0)));
    v.into_iter()
        .take(n)
        .map(|(k, c)| Entry { key: k.clone(), name: name(c.first), detail: detail(c.first), plays: c.plays, app_plays: c.app, song_id: c.song_id.clone() })
        .collect()
}

/// Local midnight of a date as epoch seconds (the first valid moment of the day around DST changes).
fn midnight(d: NaiveDate) -> i64 {
    let naive = d.and_hms_opt(0, 0, 0).unwrap();
    match Local.from_local_datetime(&naive) {
        LocalResult::Single(t) => t.timestamp(),
        LocalResult::Ambiguous(a, _) => a.timestamp(),
        LocalResult::None => Local.from_local_datetime(&(naive + Duration::hours(1))).earliest().map(|t| t.timestamp()).unwrap_or(0),
    }
}

fn local_date(t: i64) -> NaiveDate {
    Local.timestamp_opt(t, 0).earliest().map(|d| d.date_naive()).unwrap_or_default()
}

fn step(d: NaiveDate, unit: Span) -> NaiveDate {
    match unit {
        Span::Day => d + Duration::days(1),
        Span::Week => d + Duration::days(7),
        Span::Month => d.checked_add_months(chrono::Months::new(1)).unwrap_or(d),
        Span::Year => d.checked_add_months(chrono::Months::new(12)).unwrap_or(d),
    }
}

pub fn buckets(plays: &[StatsPlay], start: i64, end: i64, unit: Span) -> Vec<Bucket> {
    let mut d = local_date(start);
    d = match unit {
        Span::Day => d,
        Span::Week => d - Duration::days(d.weekday().num_days_from_monday() as i64),
        Span::Month => d.with_day(1).unwrap(),
        Span::Year => NaiveDate::from_ymd_opt(d.year(), 1, 1).unwrap(),
    };
    let mut starts = Vec::new();
    while midnight(d) < end && starts.len() < 2000 {
        starts.push(midnight(d));
        d = step(d, unit);
    }
    if starts.is_empty() {
        return Vec::new();
    }
    let mut counts = vec![0usize; starts.len()];
    for p in plays {
        let lo = starts.partition_point(|&s| s <= p.time);
        if lo > 0 {
            counts[lo - 1] += 1;
        }
    }
    let after = midnight(d);
    (0..starts.len()).map(|i| Bucket { start: starts[i], end: if i + 1 < starts.len() { starts[i + 1] } else { after }, plays: counts[i] }).collect()
}

pub fn summary(all: &[StatsPlay], from: i64, to: Option<i64>, unit: Option<Span>, top_count: usize, now: i64, offset: i64) -> Summary {
    let lo = lower_bound(all, from);
    let hi = match to {
        None => all.len(),
        Some(t) => lower_bound(all, t),
    };
    let slice: &[StatsPlay] = if lo < hi { &all[lo..hi] } else { &[] };
    let mut songs = HashMap::new();
    let mut artists = HashMap::new();
    let mut albums = HashMap::new();
    let mut per_day: HashMap<i64, usize> = HashMap::new();
    let mut heat = [[0usize; 24]; 7];
    let mut app = 0;
    let mut seconds = 0;
    for p in slice {
        if p.from_app {
            app += 1;
        }
        seconds += p.length;
        add(&mut songs, &p.song_key, p);
        add(&mut artists, &p.artist_key, p);
        if !p.album_key.is_empty() {
            add(&mut albums, &p.album_key, p);
        }
        let d = day(p.time, offset);
        *per_day.entry(d).or_default() += 1;
        let weekday = (d + 3).rem_euclid(7) as usize;
        let hour = ((p.time + offset).rem_euclid(86_400) / 3600) as usize;
        heat[weekday][hour] += 1;
    }
    let best = per_day.iter().max_by(|a, b| a.1.cmp(b.1).then(b.0.cmp(a.0))).map(|(k, v)| (*k, *v));
    let start = if from > 0 { from } else { slice.first().map(|p| p.time).unwrap_or(now) };
    let end = to.unwrap_or(now);
    let span = end - start;
    let u = unit.unwrap_or(if span <= 40 * 86_400 {
        Span::Day
    } else if span <= 400 * 86_400 {
        Span::Week
    } else if span <= 4 * 366 * 86_400 {
        Span::Month
    } else {
        Span::Year
    });
    let discoveries = if from > 0 && !slice.is_empty() {
        let heard: HashSet<&str> = all[..lo].iter().map(|p| p.artist_key.as_str()).collect();
        let fresh: HashMap<String, Counter> = artists.iter().filter(|(k, _)| !heard.contains(k.as_str())).map(|(k, c)| (k.clone(), Counter { first: c.first, plays: c.plays, app: c.app, song_id: c.song_id.clone() })).collect();
        top(&fresh, 10, |p| p.artist.clone(), |p| format!("first played {}", short_date(p.time)))
    } else {
        Vec::new()
    };
    Summary {
        plays: slice.len(),
        app_plays: app,
        artists: artists.len(),
        songs: songs.len(),
        seconds,
        top_songs: top(&songs, top_count, |p| p.title.clone(), |p| p.artist.clone()),
        top_artists: top(&artists, top_count, |p| p.artist.clone(), |_| String::new()),
        top_albums: top(&albums, top_count, |p| p.album.clone(), |p| p.artist.clone()),
        recent: slice.iter().rev().take(50).cloned().collect(),
        unit: u,
        buckets: if slice.is_empty() { Vec::new() } else { buckets(slice, start, end, u) },
        heat,
        busiest_day: best.map(|(k, _)| k * 86_400 - offset + 43_200),
        busiest_day_plays: best.map(|b| b.1).unwrap_or(0),
        discoveries,
        days_listened: per_day.len(),
    }
}

pub fn streaks(all: &[StatsPlay], now: i64, offset: i64) -> Streaks {
    let days: Vec<i64> = all.iter().map(|p| day(p.time, offset)).collect::<BTreeSet<_>>().into_iter().collect();
    let (mut longest, mut longest_end, mut run, mut prev) = (0usize, None, 0usize, None::<i64>);
    for &d in &days {
        run = if prev == Some(d - 1) { run + 1 } else { 1 };
        if run > longest {
            longest = run;
            longest_end = Some(d * 86_400 - offset + 43_200);
        }
        prev = Some(d);
    }
    let mut current = 0;
    let today = day(now, offset);
    if let Some(&last) = days.last() {
        if last >= today - 1 {
            let mut expect = last;
            for &d in days.iter().rev() {
                if d == expect {
                    current += 1;
                    expect -= 1;
                } else {
                    break;
                }
            }
        }
    }
    Streaks { longest, longest_end, current }
}

/// Plays on this day one year ago, one per song.
pub fn year_ago(all: &[StatsPlay]) -> Vec<StatsPlay> {
    let today = Local::now().date_naive();
    let then = today.checked_sub_months(chrono::Months::new(12)).unwrap_or(today);
    let (start, end) = (midnight(then), midnight(then + Duration::days(1)));
    let mut seen = HashSet::new();
    all[lower_bound(all, start)..lower_bound(all, end)].iter().filter(|p| seen.insert(p.song_key.clone())).cloned().collect()
}

pub fn detail(all: &[StatsPlay], kind: Kind, key: &str, now: i64) -> Detail {
    let mine: Vec<StatsPlay> = all
        .iter()
        .filter(|p| match kind {
            Kind::Song => p.song_key == key,
            Kind::Artist => p.artist_key == key,
            Kind::Album => p.album_key == key,
        })
        .cloned()
        .collect();
    let mut songs = HashMap::new();
    let mut albums = HashMap::new();
    for p in &mine {
        add(&mut songs, &p.song_key, p);
        if !p.album_key.is_empty() {
            add(&mut albums, &p.album_key, p);
        }
    }
    let first = mine.first();
    let span = now - first.map(|p| p.time).unwrap_or(now);
    let unit = if span <= 60 * 86_400 {
        Span::Week
    } else if span <= 4 * 366 * 86_400 {
        Span::Month
    } else {
        Span::Year
    };
    Detail {
        plays: mine.len(),
        app_plays: mine.iter().filter(|p| p.from_app).count(),
        first: first.map(|p| p.time),
        last: mine.last().map(|p| p.time),
        unit,
        buckets: first.map(|f| buckets(&mine, f.time, now, unit)).unwrap_or_default(),
        top_songs: if kind == Kind::Song { Vec::new() } else { top(&songs, 15, |p| p.title.clone(), |p| p.album.clone()) },
        top_albums: if kind == Kind::Artist { top(&albums, 10, |p| p.album.clone(), |_| String::new()) } else { Vec::new() },
        name: first.map(|p| match kind {
            Kind::Song => p.title.clone(),
            Kind::Artist => p.artist.clone(),
            Kind::Album => p.album.clone(),
        }).unwrap_or_default(),
        detail: if kind == Kind::Artist { String::new() } else { first.map(|p| p.artist.clone()).unwrap_or_default() },
        song_id: mine.iter().find_map(|p| p.song_id.clone()),
    }
}

/// "Dec 14, 2026".
pub fn short_date(t: i64) -> String {
    Local.timestamp_opt(t, 0).earliest().map(|d| d.format("%b %-d, %Y").to_string()).unwrap_or_default()
}

pub fn fmt(pattern: &str, t: i64) -> String {
    Local.timestamp_opt(t, 0).earliest().map(|d| d.format(pattern).to_string()).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    fn play(t: i64, artist: &str, title: &str, app: bool) -> StatsPlay {
        let a = artist.to_lowercase();
        StatsPlay { time: t, artist: artist.into(), title: title.into(), album: "Album".into(), song_id: Some("1".into()), from_app: app, artist_key: a.clone(), song_key: format!("{a}|{}", title.to_lowercase()), album_key: format!("{a}|album"), length: 200 }
    }
    const DAY: i64 = 86_400;
    #[test]
    fn summary_counts_the_period_only() {
        let all = vec![play(10 * DAY + 3600, "A", "one", true), play(11 * DAY + 7200, "A", "two", false), play(11 * DAY + 7300, "B", "three", true)];
        let s = summary(&all, 11 * DAY, None, None, 10, 12 * DAY, 0);
        assert_eq!(s.plays, 2);
        assert_eq!(s.app_plays, 1);
        assert_eq!(s.artists, 2);
        assert_eq!(s.seconds, 400);
        assert_eq!(s.heat[0][2], 2);
        assert_eq!(s.busiest_day_plays, 2);
        assert_eq!(s.discoveries.iter().map(|e| e.name.clone()).collect::<Vec<_>>(), vec!["B"]);
    }
    #[test]
    fn streaks_count_days_in_a_row() {
        let all: Vec<StatsPlay> = [1, 2, 3, 7, 8].iter().map(|d| play(d * DAY + 100, "A", &format!("x{d}"), true)).collect();
        let s = streaks(&all, 8 * DAY + 500, 0);
        assert_eq!(s.longest, 3);
        assert_eq!(s.current, 2);
        assert_eq!(streaks(&all, 20 * DAY, 0).current, 0);
    }
    #[test]
    fn detail_of_an_artist() {
        let all = vec![play(DAY, "A", "one", true), play(2 * DAY, "B", "two", true), play(3 * DAY, "A", "one", true), play(4 * DAY, "A", "three", true)];
        let d = detail(&all, Kind::Artist, "a", 5 * DAY);
        assert_eq!(d.plays, 3);
        assert_eq!(d.first, Some(DAY));
        assert_eq!(d.last, Some(4 * DAY));
        assert_eq!(d.top_songs[0].name, "one");
        assert_eq!(d.top_songs[0].plays, 2);
        assert_eq!(d.buckets.iter().map(|b| b.plays).sum::<usize>(), 3);
    }
}
