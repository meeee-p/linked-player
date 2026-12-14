//! Album art: from the server (getCoverArt) or the PC's files (embedded, or cover.jpg beside them),
//! kept on disk (%LOCALAPPDATA%\Linked Player\covers2, the Kotlin app's cache) and in memory.
//!
//! Faster and leaner than the Kotlin app: covers are decoded and scaled down to the size shown on
//! four worker threads, newest request first (what's on screen now), and the memory cache is
//! capped by bytes (about 48 MB) instead of by count.

use crate::app;
use crate::model::{Playlist, Song};
use crate::runtime::{changed, notify, ui};
use md5::{Digest, Md5};
use slint::{Image, Rgba8Pixel, SharedPixelBuffer};
use std::cell::RefCell;
use std::collections::{HashMap, HashSet, VecDeque};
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

struct Cache {
    images: HashMap<String, (Image, usize)>,
    order: VecDeque<String>,
    bytes: usize,
    waiting: HashSet<String>,
    missing: HashSet<String>,
    /// Called with each cover's key when it arrives (the lists showing it redraw that row).
    listeners: Vec<Box<dyn Fn(&str)>>,
}

thread_local! {
    static CACHE: RefCell<Cache> = RefCell::new(Cache {
        images: HashMap::new(),
        order: VecDeque::new(),
        bytes: 0,
        waiting: HashSet::new(),
        missing: HashSet::new(),
        listeners: Vec::new(),
    });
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

/// The cover if it's in memory; otherwise asks for it (a listener hears when it's there).
pub fn cover(s: &Song, size: u32) -> Option<Image> {
    let key = key_of(s, size);
    if let Some(img) = cached(&key) {
        return Some(img);
    }
    request(&key, || {
        let url = app::with(|a| a.cover_url(s, size));
        Job { key: key.clone(), size, path: s.path.clone(), url, base64: None }
    });
    None
}

/// A playlist's own image (base64 JPEG), if it has one.
pub fn playlist_image(p: &Playlist, size: u32) -> Option<Image> {
    let art = p.art.as_ref()?;
    let key = playlist_key(p, size)?;
    if let Some(img) = cached(&key) {
        return Some(img);
    }
    request(&key, || Job { key: key.clone(), size, path: None, url: None, base64: Some(art.clone()) });
    None
}

/// The key a playlist's own image is cached (and announced) under.
pub fn playlist_key(p: &Playlist, size: u32) -> Option<String> {
    let art = p.art.as_ref()?;
    Some(format!("playlist:{}:{}@{size}", p.id, art.len() ^ art.bytes().take(64).fold(0usize, |h, b| h.wrapping_mul(31).wrapping_add(b as usize))))
}

/// A playlist's cover: its own image, or the first song's cover.
pub fn playlist_cover(p: &Playlist, size: u32) -> Option<Image> {
    if p.art.is_some() {
        return playlist_image(p, size);
    }
    let first = app::with(|a| p.song_ids.iter().find_map(|id| a.song(id)))?;
    cover(&first, size)
}

fn cached(key: &str) -> Option<Image> {
    CACHE.with(|c| c.borrow().images.get(key).map(|(i, _)| i.clone()))
}

fn request(key: &str, job: impl FnOnce() -> Job) {
    let ask = CACHE.with(|c| {
        let mut c = c.borrow_mut();
        if c.missing.contains(key) || c.waiting.contains(key) {
            return false;
        }
        c.waiting.insert(key.to_string());
        true
    });
    if ask {
        let q = &*QUEUE;
        q.jobs.lock().unwrap().push(job());
        q.cv.notify_one();
    }
}

/// Forgets covers that couldn't be found (after connecting a server, say).
pub fn retry_missing() {
    CACHE.with(|c| c.borrow_mut().missing.clear());
}

fn arrived(key: String, pixels: Option<SharedPixelBuffer<Rgba8Pixel>>) {
    CACHE.with(|c| {
        let mut c = c.borrow_mut();
        c.waiting.remove(&key);
        match pixels {
            None => {
                c.missing.insert(key.clone());
            }
            Some(px) => {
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
    notify(changed::COVERS);
}

fn worker() {
    let q = &*QUEUE;
    loop {
        let job = {
            let mut jobs = q.jobs.lock().unwrap();
            loop {
                // Newest first: what's on screen right now.
                if let Some(j) = jobs.pop() {
                    break j;
                }
                jobs = q.cv.wait(jobs).unwrap();
            }
        };
        let px = fetch(&job).and_then(|bytes| decode(&bytes, job.size));
        let key = job.key;
        ui(move || arrived(key, px));
    }
}

fn fetch(job: &Job) -> Option<Vec<u8>> {
    if let Some(b) = &job.base64 {
        use base64::Engine;
        return base64::engine::general_purpose::STANDARD.decode(b.trim()).ok();
    }
    // Named by a hash of the whole key, like the Kotlin app (it shares this folder).
    let name: String = Md5::digest(job.key.as_bytes()).iter().map(|b| format!("{b:02x}")).collect();
    let file = dir().join(format!("{name}.img"));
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
    use base64::Engine;
    Some(base64::engine::general_purpose::STANDARD.encode(out))
}
