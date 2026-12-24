//! The music on this PC: every audio file under the folders chosen in Settings → Library. Tags
//! are read with lofty; what was read is remembered per file (path, size, date) in
//! local_library.json (the Kotlin app's file), so a rescan only reads new or changed files.

use crate::model::{match_key, Song};
use lofty::prelude::*;
use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{LazyLock, Mutex};

const EXTENSIONS: &[&str] = &["mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "aif", "aiff", "wma", "ape", "wv", "dsf", "mka", "alac"];

#[derive(Clone, Serialize, Deserialize)]
struct Cached {
    path: String,
    size: i64,
    modified: i64,
    song: Song,
}

pub fn song_id(path: &str) -> String {
    format!("file:{path}")
}

fn meta(p: &Path) -> (i64, i64) {
    match std::fs::metadata(p) {
        Ok(m) => {
            let modified = m.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis() as i64).unwrap_or(0);
            (m.len() as i64, modified)
        }
        Err(_) => (0, 0),
    }
}

fn is_audio(p: &Path) -> bool {
    p.extension().and_then(|e| e.to_str()).map(|e| EXTENSIONS.contains(&e.to_ascii_lowercase().as_str())).unwrap_or(false)
}

/// Scans [folders] (skipping [skip], the downloads folder): lists the audio files, then reads the
/// new or changed ones on several threads. [progress] gets (files read, files found).
pub fn scan(folders: &[String], skip: Option<&Path>, progress: &(dyn Fn(usize, usize) + Sync)) -> Vec<Song> {
    let cache: HashMap<String, Cached> = crate::store::load::<Vec<Cached>>("local_library.json").unwrap_or_default().into_iter().map(|c| (c.path.clone(), c)).collect();
    // Compared folder by folder, any case (so "Linked Player 2" beside it isn't skipped too).
    let lower = |p: &Path| PathBuf::from(p.to_string_lossy().to_lowercase());
    let skip_dir = skip.map(lower);
    let mut files: Vec<PathBuf> = Vec::new();
    for folder in folders {
        let root = Path::new(folder);
        if !root.is_dir() {
            continue;
        }
        let walker = walkdir::WalkDir::new(root).follow_links(false).into_iter().filter_entry(|e| {
            !e.file_type().is_dir() || !skip_dir.as_ref().is_some_and(|s| lower(e.path()).starts_with(s))
        });
        for e in walker.flatten() {
            if e.file_type().is_file() && is_audio(e.path()) {
                files.push(e.into_path());
                if files.len() % 500 == 0 {
                    progress(0, files.len());
                }
            }
        }
    }
    let total = files.len();
    let next = AtomicUsize::new(0);
    let done = AtomicUsize::new(0);
    let results: Mutex<Vec<Option<Cached>>> = Mutex::new(vec![None; total]);
    let threads = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).clamp(2, 8);
    std::thread::scope(|scope| {
        for _ in 0..threads {
            scope.spawn(|| loop {
                let i = next.fetch_add(1, Ordering::Relaxed);
                if i >= total {
                    break;
                }
                let f = &files[i];
                let path = f.to_string_lossy().to_string();
                let (size, modified) = meta(f);
                let item = match cache.get(&path) {
                    Some(old) if old.size == size && old.modified == modified => {
                        let mut c = old.clone();
                        // Older versions named PC albums without their folder: fix without reading again.
                        if c.song.album_id.matches('|').count() < 2 {
                            let artist = if c.song.album_artist.trim().is_empty() { c.song.artist.clone() } else { c.song.album_artist.clone() };
                            c.song.album_id = album_id_for(f, &artist, &c.song.album);
                        }
                        Some(c)
                    }
                    _ => Some(Cached { song: read(f, size, modified), path, size, modified }),
                };
                results.lock().unwrap()[i] = item;
                let n = done.fetch_add(1, Ordering::Relaxed) + 1;
                if n % 100 == 0 || n == total {
                    progress(n, total);
                }
            });
        }
    });
    let out: Vec<Cached> = results.into_inner().unwrap().into_iter().flatten().collect();
    crate::store::save(&out, "local_library.json");
    out.into_iter().map(|c| c.song).collect()
}

/// What was found last time, for a quick start (the real scan follows in the background).
pub fn cached() -> Vec<Song> {
    crate::store::load::<Vec<Cached>>("local_library.json").unwrap_or_default().into_iter().map(|c| c.song).collect()
}

fn stem(f: &Path) -> String {
    f.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or_default()
}
fn parent_name(f: &Path) -> Option<String> {
    f.parent().and_then(|p| p.file_name()).map(|s| s.to_string_lossy().to_string())
}
fn ext(f: &Path) -> String {
    f.extension().map(|s| s.to_string_lossy().to_lowercase()).unwrap_or_default()
}

fn read(f: &Path, size: i64, modified: i64) -> Song {
    let path = f.to_string_lossy().to_string();
    let opts = lofty::config::ParseOptions::new().read_cover_art(false);
    let parsed = lofty::probe::Probe::open(f).and_then(|p| p.options(opts).read());
    match parsed {
        Ok(tagged) => {
            let tag = tagged.primary_tag().or_else(|| tagged.first_tag());
            let get = |k: ItemKey| tag.and_then(|t| t.get_string(k)).map(|s| s.trim().to_string()).unwrap_or_default();
            let nonempty = |s: String, d: String| if s.is_empty() { d } else { s };
            let title = nonempty(get(ItemKey::TrackTitle), stem(f));
            let artist = nonempty(get(ItemKey::TrackArtist), "Unknown artist".into());
            let album = nonempty(get(ItemKey::AlbumTitle), parent_name(f).unwrap_or_else(|| "Unknown album".into()));
            let mut album_artist = get(ItemKey::AlbumArtist);
            if album_artist == artist {
                album_artist.clear();
            }
            let year = tag.and_then(|t| t.date()).map(|d| d.year as i32).unwrap_or_else(|| {
                let y = get(ItemKey::Year);
                y.get(..4).and_then(|y| y.parse().ok()).unwrap_or(0)
            });
            let props = tagged.properties();
            let id_artist = if album_artist.is_empty() { artist.clone() } else { album_artist.clone() };
            Song {
                id: song_id(&path),
                album_id: album_id_for(f, &id_artist, &album),
                title,
                artist,
                album,
                album_artist,
                duration: props.duration().as_secs_f64(),
                track: tag.and_then(|t| t.track()).unwrap_or(0) as i32,
                disc: tag.and_then(|t| t.disk()).unwrap_or(0) as i32,
                year,
                genre: get(ItemKey::Genre),
                created: modified / 1000,
                suffix: ext(f),
                bit_rate: props.audio_bitrate().unwrap_or(0) as i32,
                sample_rate: props.sample_rate().unwrap_or(0) as i32,
                bit_depth: props.bit_depth().unwrap_or(0) as i32,
                size,
                path: Some(path),
                ..Default::default()
            }
        }
        // Unreadable tags: still list the file by its name.
        Err(_) => {
            let album = parent_name(f).unwrap_or_else(|| "Unknown album".into());
            Song {
                id: song_id(&path),
                title: stem(f),
                artist: "Unknown artist".into(),
                album_id: album_id_for(f, "", &parent_name(f).unwrap_or_default()),
                album,
                created: modified / 1000,
                suffix: ext(f),
                size,
                path: Some(path),
                ..Default::default()
            }
        }
    }
}

/// Changes to a file's tags: None keeps a field, an empty text removes it.
#[derive(Clone, Default, Debug)]
pub struct TagEdit {
    pub title: Option<String>,
    pub artist: Option<String>,
    pub album: Option<String>,
    pub album_artist: Option<String>,
    pub track: Option<String>,
    pub disc: Option<String>,
    pub year: Option<String>,
    pub genre: Option<String>,
}

impl TagEdit {
    pub fn is_empty(&self) -> bool {
        [&self.title, &self.artist, &self.album, &self.album_artist, &self.track, &self.disc, &self.year, &self.genre].iter().all(|f| f.is_none())
    }
}

/// A whole number from a tag field ("3", "3/12"), or None for an empty one.
pub fn number(text: &str) -> Option<u32> {
    text.trim().split('/').next().and_then(|n| n.trim().parse().ok())
}

/// Writes [edit] into the file at [path] (in its own tag type: ID3v2, Vorbis comments, MP4…),
/// then reads it back. Covers and other tags in the file are kept.
fn write_one(path: &str, edit: &TagEdit) -> Result<Song, String> {
    use lofty::config::WriteOptions;
    use lofty::tag::items::Timestamp;
    use lofty::tag::Tag;
    let f = Path::new(path);
    let mut tagged = lofty::read_from_path(f).map_err(|e| e.to_string())?;
    if tagged.primary_tag().is_none() {
        let kind = tagged.primary_tag_type();
        tagged.insert_tag(Tag::new(kind));
    }
    let tag = tagged.primary_tag_mut().ok_or_else(|| "this kind of file can't hold tags".to_string())?;
    let clean = |v: &String| v.trim().to_string();
    if let Some(v) = &edit.title {
        if v.trim().is_empty() { tag.remove_title() } else { tag.set_title(clean(v)) }
    }
    if let Some(v) = &edit.artist {
        if v.trim().is_empty() { tag.remove_artist() } else { tag.set_artist(clean(v)) }
    }
    if let Some(v) = &edit.album {
        if v.trim().is_empty() { tag.remove_album() } else { tag.set_album(clean(v)) }
    }
    if let Some(v) = &edit.genre {
        if v.trim().is_empty() { tag.remove_genre() } else { tag.set_genre(clean(v)) }
    }
    if let Some(v) = &edit.album_artist {
        if v.trim().is_empty() {
            tag.remove_key(ItemKey::AlbumArtist);
        } else {
            tag.insert_text(ItemKey::AlbumArtist, clean(v));
        }
    }
    if let Some(v) = &edit.track {
        match number(v) {
            Some(n) => tag.set_track(n),
            None => tag.remove_track(),
        }
    }
    if let Some(v) = &edit.disc {
        match number(v) {
            Some(n) => tag.set_disk(n),
            None => tag.remove_disk(),
        }
    }
    if let Some(v) = &edit.year {
        match number(v).filter(|y| (1000..=9999).contains(y)) {
            Some(y) => tag.set_date(Timestamp { year: y as u16, ..Default::default() }),
            None => tag.remove_date(),
        }
    }
    tagged.save_to_path(f, WriteOptions::default()).map_err(|e| e.to_string())?;
    let (size, modified) = meta(f);
    Ok(read(f, size, modified))
}

/// Writes [edit] into each file (paths) and updates the remembered tags; one result per file.
pub fn write_tags(paths: &[String], edit: &TagEdit) -> Vec<Result<Song, String>> {
    let results: Vec<Result<Song, String>> = paths.iter().map(|p| write_one(p, edit)).collect();
    let mut cache: Vec<Cached> = crate::store::load::<Vec<Cached>>("local_library.json").unwrap_or_default();
    for (p, r) in paths.iter().zip(&results) {
        if let Ok(song) = r {
            let (size, modified) = meta(Path::new(p));
            match cache.iter_mut().find(|c| c.path == *p) {
                Some(c) => {
                    c.song = song.clone();
                    c.size = size;
                    c.modified = modified;
                }
                None => cache.push(Cached { path: p.clone(), size, modified, song: song.clone() }),
            }
        }
    }
    crate::store::save(&cache, "local_library.json");
    results
}

/// Java's String.hashCode (over UTF-16), so album ids match the ones the Kotlin app saved.
pub fn java_hash(s: &str) -> i32 {
    s.encode_utf16().fold(0i32, |h, c| h.wrapping_mul(31).wrapping_add(c as i32))
}

static DISC_DIR: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(cd|disc|disk)\s*\d+.*").unwrap());

/// An album on the PC: its name, artist and folder (so two albums with the same name stay apart).
/// "CD1" / "Disc 2" folders count as their parent folder.
pub fn album_id_for(f: &Path, artist: &str, album: &str) -> String {
    let mut dir = f.parent();
    if let Some(d) = dir {
        if d.file_name().map(|n| DISC_DIR.is_match(&n.to_string_lossy())).unwrap_or(false) {
            dir = d.parent();
        }
    }
    let hash = dir.map(|d| java_hash(&d.to_string_lossy().to_lowercase())).unwrap_or(0);
    format!("file-album:{}|{}|{}", match_key(artist), match_key(album), hash)
}

/// The cover embedded in a file (or a cover.jpg / folder.jpg next to it).
pub fn artwork(path: &str) -> Option<Vec<u8>> {
    if let Ok(tagged) = lofty::read_from_path(path) {
        for t in tagged.tags() {
            if let Some(p) = t.pictures().first() {
                return Some(p.data().to_vec());
            }
        }
    }
    let dir = Path::new(path).parent()?;
    for name in ["cover.jpg", "folder.jpg", "cover.png", "front.jpg", "Cover.jpg", "Folder.jpg"] {
        let f = dir.join(name);
        if f.is_file() {
            return std::fs::read(f).ok();
        }
    }
    None
}

#[cfg(test)]
mod tests {
    #[test]
    fn tag_numbers() {
        assert_eq!(super::number("3"), Some(3));
        assert_eq!(super::number(" 3/12 "), Some(3));
        assert_eq!(super::number(""), None);
        assert_eq!(super::number("x"), None);
    }

    /// Writes tags into a real (silent) WAV file and reads them back.
    #[test]
    fn writes_and_reads_back() {
        let dir = std::env::temp_dir().join(format!("lp-tags-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let f = dir.join("song.wav");
        // 1 s of 8-bit mono silence at 8 kHz.
        let data = vec![128u8; 8000];
        let mut wav = Vec::new();
        wav.extend(b"RIFF");
        wav.extend(&(36 + data.len() as u32).to_le_bytes());
        wav.extend(b"WAVEfmt ");
        wav.extend(&16u32.to_le_bytes());
        wav.extend(&1u16.to_le_bytes());
        wav.extend(&1u16.to_le_bytes());
        wav.extend(&8000u32.to_le_bytes());
        wav.extend(&8000u32.to_le_bytes());
        wav.extend(&1u16.to_le_bytes());
        wav.extend(&8u16.to_le_bytes());
        wav.extend(b"data");
        wav.extend(&(data.len() as u32).to_le_bytes());
        wav.extend(&data);
        std::fs::write(&f, wav).unwrap();
        let path = f.to_string_lossy().to_string();
        let edit = super::TagEdit {
            title: Some("New Title".into()),
            artist: Some("Someone".into()),
            album: Some("An Album".into()),
            track: Some("4".into()),
            year: Some("2004".into()),
            ..Default::default()
        };
        let song = super::write_one(&path, &edit).unwrap();
        assert_eq!(song.title, "New Title");
        assert_eq!(song.artist, "Someone");
        assert_eq!(song.album, "An Album");
        assert_eq!(song.track, 4);
        assert_eq!(song.year, 2004);
        // An empty field removes the tag; the others stay.
        let song = super::write_one(&path, &super::TagEdit { track: Some(String::new()), ..Default::default() }).unwrap();
        assert_eq!(song.track, 0);
        assert_eq!(song.title, "New Title");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn java_hash_matches() {
        assert_eq!(super::java_hash("hello"), 99162322);
        assert_eq!(super::java_hash("c:\\users\\me\\music\\album"), "c:\\users\\me\\music\\album".encode_utf16().fold(0i32, |h, c| h.wrapping_mul(31).wrapping_add(c as i32)));
        assert_eq!(super::java_hash(""), 0);
    }
}
