//! Album art: from the server (getCoverArt) or the PC's files (embedded, or cover.jpg beside them),
//! kept on disk (%LOCALAPPDATA%\Linked Player\covers2, the Kotlin app's cache) and in memory.
//!
//! Faster and leaner than the Kotlin app: covers are decoded and scaled down to the size shown on
//! four worker threads, newest request first (what's on screen now), and the memory cache is
//! capped by bytes (about 48 MB) instead of by count.

use crate::app;
use crate::model::{Playlist, Song};
use crate::runtime::{changed, notify, ui};
use crate::subsonic::md5_hex;
use base64::{engine::general_purpose::STANDARD as BASE64, Engine};
use slint::{Image, Rgba8Pixel, SharedPixelBuffer};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet, VecDeque};
use std::iter::StepBy;
use std::ops::Range;
use std::path::PathBuf;
use std::sync::{Condvar, LazyLock, Mutex};

const MEMORY_LIMIT: usize = 48 * 1024 * 1024;
const WORKERS: usize = 4;

/// What a worker needs to find one cover.
struct Job {
    key: String,
    size: u32,
    path: Option<String>,
    url: Option<String>,
    base64: Option<String>,
}

struct Queue {
    jobs: Mutex<Vec<Job>>,
    cv: Condvar,
}

static QUEUE: LazyLock<Queue> = LazyLock::new(|| {
    for i in 0..WORKERS {
        let _ = std::thread::Builder::new().name(format!("covers-{i}")).stack_size(512 * 1024).spawn(worker);
    }
    Queue { jobs: Mutex::new(Vec::new()), cv: Condvar::new() }
});

#[derive(Default)]
struct Cache {
    images: HashMap<String, (Image, usize)>,
    order: VecDeque<String>,
    bytes: usize,
    waiting: HashSet<String>,
    missing: HashSet<String>,
    /// Called with each cover's key when it arrives (the lists showing it redraw that row).
    listeners: Vec<Box<dyn Fn(&str)>>,
    /// Each arrived cover's color for link bars (`tune`d average), by cover key; kept after the
    /// image itself leaves the cache (a few bytes each).
    colors: HashMap<String, u32>,
    /// Covers whose color a link bar is waiting for.
    want_color: HashSet<String>,
}

thread_local! {
    static CACHE: RefCell<Cache> = RefCell::default();
}

fn dir() -> PathBuf {
    let d = crate::store::cache_dir().join("covers2");
    let _ = std::fs::create_dir_all(&d);
    d
}

/// A PC song's cover is its own album's (by folder); a server song's is the server's cover id.
pub fn key_of(s: &Song, size: u32) -> String {
    let base = if s.is_local() { s.album_id.as_str() } else { s.cover_art.as_deref().unwrap_or(&s.album_id) };
    format!("{base}@{size}")
}

pub fn add_listener(f: impl Fn(&str) + 'static) {
    CACHE.with(|c| c.borrow_mut().listeners.push(Box::new(f)));
}

/// A song's cover, as something for a worker to find.
fn song_job(s: &Song, size: u32) -> Job {
    Job { key: key_of(s, size), size, path: s.path.clone(), url: app::with(|a| a.cover_url(s, size)), base64: None }
}

/// The cover if it's in memory; otherwise asks for it (a listener hears when it's there).
pub fn cover(s: &Song, size: u32) -> Option<Image> {
    cached_or_ask(&key_of(s, size), || song_job(s, size))
}

/// Whether the song turned out to have no cover (rather than one still on its way).
pub fn is_missing(s: &Song, size: u32) -> bool {
    CACHE.with(|c| c.borrow().missing.contains(&key_of(s, size)))
}

/// A playlist's own image (base64 JPEG), if it has one.
pub fn playlist_image(p: &Playlist, size: u32) -> Option<Image> {
    let key = playlist_key(p, size)?;
    cached_or_ask(&key, || Job { key: key.clone(), size, path: None, url: None, base64: p.art.clone() })
}

/// The key a playlist's own image is cached (and announced) under.
pub fn playlist_key(p: &Playlist, size: u32) -> Option<String> {
    let art = p.art.as_ref()?;
    Some(format!("playlist:{}:{}@{size}", p.id, art.len() ^ art.bytes().take(64).fold(0usize, |h, b| h.wrapping_mul(31).wrapping_add(b as usize))))
}

fn cached_or_ask(key: &str, job: impl FnOnce() -> Job) -> Option<Image> {
    let (image, ask) = CACHE.with(|c| {
        let c = &mut *c.borrow_mut();
        let image = c.images.get(key).map(|(i, _)| i.clone());
        let ask = image.is_none() && !c.missing.contains(key) && c.waiting.insert(key.to_string());
        (image, ask)
    });
    if ask {
        QUEUE.jobs.lock().unwrap().push(job());
        QUEUE.cv.notify_one();
    }
    image
}

/// Forgets covers that couldn't be found (after connecting a server, say).
pub fn retry_missing() {
    CACHE.with(|c| c.borrow_mut().missing.clear());
}

fn arrived(key: String, pixels: Option<SharedPixelBuffer<Rgba8Pixel>>) {
    let wanted = CACHE.with(|c| {
        let mut c = c.borrow_mut();
        c.waiting.remove(&key);
        let wanted = c.want_color.remove(&key);
        match pixels {
            None => {
                c.missing.insert(key.clone());
            }
            Some(px) => {
                let color = main_color(px.as_bytes(), px.width() as usize, px.height() as usize);
                c.colors.insert(key.clone(), color);
                let bytes = px.width() as usize * px.height() as usize * 4;
                c.images.insert(key.clone(), (Image::from_rgba8(px), bytes));
                c.order.push_back(key.clone());
                c.bytes += bytes;
                while c.bytes > MEMORY_LIMIT {
                    let Some(old) = c.order.pop_front() else { break };
                    if let Some((_, b)) = c.images.remove(&old) {
                        c.bytes -= b;
                    }
                }
            }
        }
        wanted
    });
    // Listeners may read the cache again: call them with it unborrowed.
    let listeners = CACHE.with(|c| std::mem::take(&mut c.borrow_mut().listeners));
    for l in &listeners {
        l(&key);
    }
    CACHE.with(|c| {
        let mut c = c.borrow_mut();
        let added = std::mem::replace(&mut c.listeners, listeners);
        c.listeners.extend(added);
    });
    notify(if wanted { changed::COVERS | changed::ART_COLORS } else { changed::COVERS });
}

/// Gray for black-and-white covers.
pub const GRAY: u32 = 0xFF8E8E93;

/// The size song rows ask for, so a row's cover and its bar color are one download.
const ROW_SIZE: u32 = 120;

/// A song's cover color for its linked group's bar, like the Kotlin app's `GroupArtColors`: None
/// until the cover is in (asked for now; `changed::ART_COLORS` says when), or when it has none.
pub fn art_color(s: &Song) -> Option<u32> {
    let key = key_of(s, ROW_SIZE);
    if let Some(c) = CACHE.with(|c| c.borrow().colors.get(&key).copied()) {
        return Some(c);
    }
    let asked = CACHE.with(|c| {
        let c = &mut *c.borrow_mut();
        !c.missing.contains(&key) && c.want_color.insert(key.clone())
    });
    if asked {
        cover(s, ROW_SIZE);
    }
    None
}

/// Colors found in a group's covers, for the color dialog, like the Kotlin app: each of up to 6
/// albums' covers cut into a 6 × 6 grid, each square's color `tune`d, near-duplicates dropped, at
/// most 10. Read on a background thread; [done] gets them on the window thread.
pub fn cover_colors(songs: &[crate::model::SongRef], done: impl FnOnce(Vec<u32>) + Send + 'static) {
    let mut albums = HashSet::new();
    let jobs: Vec<Job> = songs.iter().filter(|s| albums.insert(s.album_id.clone())).take(6).map(|s| song_job(s, ROW_SIZE)).collect();
    crate::runtime::bg_then(
        "cover-colors",
        move || {
            let covers = jobs.iter().filter_map(|job| decode(&fetch(job)?, job.size));
            let mut colors = distinct(covers.flat_map(|px| grid_colors(px.as_bytes(), px.width() as usize, px.height() as usize)));
            colors.truncate(10);
            colors
        },
        done,
    );
}

/// Each square of a 6 × 6 grid over the picture, averaged and `tune`d.
fn grid_colors(rgba: &[u8], width: usize, height: usize) -> Vec<u32> {
    let (cw, ch) = ((width / 6).max(1), (height / 6).max(1));
    (0..36)
        .filter_map(|i| {
            let (x, y) = (i % 6 * cw, i / 6 * ch);
            average(rgba, width, (x..(x + cw).min(width)).step_by(1), (y..(y + ch).min(height)).step_by(1))
        })
        .collect()
}

/// The whole picture's color, from a grid of pixels (about 24 × 24 of them).
fn main_color(rgba: &[u8], width: usize, height: usize) -> u32 {
    let step = (width / 24).max(1);
    average(rgba, width, (0..width).step_by(step), (0..height).step_by(step)).unwrap_or(GRAY)
}

/// The average of the pixels at these places, `tune`d.
fn average(rgba: &[u8], width: usize, xs: StepBy<Range<usize>>, ys: StepBy<Range<usize>>) -> Option<u32> {
    let (mut sum, mut n) = ([0u64; 3], 0u64);
    for y in ys {
        for x in xs.clone() {
            let i = (y * width + x) * 4;
            if let Some(p) = rgba.get(i..i + 3) {
                for (s, c) in sum.iter_mut().zip(p) {
                    *s += *c as u64;
                }
                n += 1;
            }
        }
    }
    let [r, g, b] = sum.map(|s| s.checked_div(n).unwrap_or(0) as u8);
    (n > 0).then(|| tune(r, g, b))
}

/// Without the ones that look like an earlier one.
fn distinct(colors: impl IntoIterator<Item = u32>) -> Vec<u32> {
    let mut out: Vec<u32> = Vec::new();
    for c in colors {
        if !out.iter().any(|o| close(*o, c)) {
            out.push(c);
        }
    }
    out
}

/// Two colors a person wouldn't tell apart in a swatch row.
fn close(a: u32, b: u32) -> bool {
    let d = |s: u32| ((a >> s) & 0xFF) as i32 - ((b >> s) & 0xFF) as i32;
    d(16).pow(2) + d(8).pow(2) + d(0).pow(2) < 30 * 30
}

/// A bar color: the cover's hue kept, made vivid and bright enough to show as a thin bar; gray
/// when there's almost no color (Java's RGBtoHSB / HSBtoRGB, as in the Kotlin app).
pub fn tune(r: u8, g: u8, b: u8) -> u32 {
    let (hue, sat, bright) = crate::color::to_hsb((r as u32) << 16 | (g as u32) << 8 | b as u32);
    if sat < 0.12 {
        return GRAY;
    }
    crate::color::from_hsb(hue, sat.max(0.5), bright.max(0.7))
}

fn worker() {
    loop {
        // Newest first: what's on screen right now.
        let Some(job) = QUEUE.cv.wait_while(QUEUE.jobs.lock().unwrap(), |jobs| jobs.is_empty()).unwrap().pop() else { continue };
        let px = fetch(&job).and_then(|bytes| decode(&bytes, job.size));
        let key = job.key;
        ui(move || arrived(key, px));
    }
}

fn fetch(job: &Job) -> Option<Vec<u8>> {
    if let Some(b) = &job.base64 {
        return BASE64.decode(b.trim()).ok();
    }
    // Named by a hash of the whole key, like the Kotlin app (it shares this folder).
    let file = dir().join(format!("{}.img", md5_hex(&job.key)));
    if let Ok(b) = std::fs::read(&file) {
        return Some(b);
    }
    // A PC song: the cover in its file (or folder) first, the server's copy's cover if there's none.
    let bytes = job.path.as_deref().and_then(crate::local_music::artwork).or_else(|| {
        let b = crate::http::get_bytes(job.url.as_deref()?)?;
        (b.len() > 100).then_some(b)
    })?;
    let _ = std::fs::write(&file, &bytes);
    Some(bytes)
}

/// Decodes and scales to [size] (square, cropped like the screens show it).
pub fn decode(bytes: &[u8], size: u32) -> Option<SharedPixelBuffer<Rgba8Pixel>> {
    let img = image::load_from_memory(bytes).ok()?;
    let img = if img.width() > size || img.height() > size { img.resize_to_fill(size, size, image::imageops::FilterType::Triangle) } else { img };
    let rgba = img.to_rgba8();
    Some(SharedPixelBuffer::clone_from_slice(rgba.as_raw(), rgba.width(), rgba.height()))
}

/// For the playlist editor: a picked image as a 600 px JPEG, base64 (like the phones' SyncArt).
pub fn playlist_art_from_file(path: &std::path::Path) -> Option<String> {
    let img = image::open(path).ok()?;
    // Fits within 600 px, like the Kotlin app (the screens crop it to a square when they show it).
    let img = if img.width() > 600 || img.height() > 600 { img.resize(600, 600, image::imageops::FilterType::Lanczos3) } else { img };
    let img = img.to_rgb8();
    let mut out = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, 85).encode_image(&img).ok()?;
    Some(BASE64.encode(out))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn colors_for_link_bars() {
        // Gray covers stay gray.
        assert_eq!(tune(120, 120, 125), GRAY);
        assert_eq!(tune(10, 10, 10), GRAY);
        // A dull dark red becomes a vivid, bright red.
        let c = tune(90, 30, 30);
        let (r, g, b) = ((c >> 16) & 0xFF, (c >> 8) & 0xFF, c & 0xFF);
        assert!(r >= 178 && g < r / 2 && g == b, "{r} {g} {b}");
        // Pure colors keep their hue.
        assert_eq!(tune(0, 0, 255), 0xFF0000FF);
        assert_eq!(tune(0, 255, 0), 0xFF00FF00);
        // Averaging: half red, half blue pixels make a purple.
        let px: Vec<u8> = (0..4).flat_map(|i| if i % 2 == 0 { [255, 0, 0, 255] } else { [0, 0, 255, 255] }).collect();
        assert_eq!(main_color(&px, 2, 2), tune(127, 0, 127));
    }

    #[test]
    fn cover_swatches() {
        // A 12 × 12 picture: left half red, right half blue → red and blue squares, nothing else.
        let px: Vec<u8> = (0..144).flat_map(|i| if i % 12 < 6 { [200, 20, 20, 255] } else { [20, 20, 200, 255] }).collect();
        assert_eq!(distinct(grid_colors(&px, 12, 12)).len(), 2);
        assert!(close(0xFF102030, 0xFF112131) && !close(0xFFFF0000, 0xFF0000FF));
    }
}
