//! The library's types, in the phones' JSON shapes, and small text helpers.

use crate::core::shuffle::name_key;
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::sync::Arc;
use unicode_normalization::UnicodeNormalization;

/// A song: from the server (id = the server's song id) or a file in one of the PC's music folders
/// (id = "file:" + its path).
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Song {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub album_artist: String,
    /// The server's album id, or "file-album:…" for the PC's own songs.
    pub album_id: String,
    pub duration: f64,
    pub track: i32,
    pub disc: i32,
    pub year: i32,
    pub genre: String,
    /// When it was added (seconds).
    pub created: i64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cover_art: Option<String>,
    pub suffix: String,
    pub bit_rate: i32,
    pub sample_rate: i32,
    pub bit_depth: i32,
    pub size: i64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub server_path: Option<String>,
    /// ReplayGain from the server (dB), read by Navidrome from the file's tags.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub track_gain: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub album_gain: Option<f64>,
}

impl Song {
    pub fn is_local(&self) -> bool {
        self.id.starts_with("file:")
    }
    /// Found on YouTube Music (`youtube.rs`): it isn't in the library, and never in what syncs.
    pub fn is_youtube(&self) -> bool {
        crate::youtube::is_id(&self.id)
    }
    /// The artist the library files it under (the album artist when there is one).
    pub fn library_artist(&self) -> &str {
        if self.album_artist.trim().is_empty() { &self.artist } else { &self.album_artist }
    }
}

pub type SongRef = Arc<Song>;

#[derive(Clone, Debug)]
pub struct Album {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub year: i32,
    pub songs: Vec<SongRef>,
    pub created: i64,
}

#[derive(Clone, Debug)]
pub struct Artist {
    pub name: String,
    pub albums: Vec<Arc<Album>>,
    pub songs: Vec<SongRef>,
}

/// Songs that belong together: shuffle plays them back to back, in this order.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct LinkGroup {
    pub id: String,
    pub song_ids: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub color: Option<i32>,
    /// A name given by hand; none = the automatic one (`core::linked::auto_name`).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Playlist {
    pub id: String,
    pub name: String,
    pub description: String,
    pub favorite: bool,
    pub song_ids: Vec<String>,
    /// Links that only apply inside this playlist (they win over library-wide ones).
    pub groups: Vec<LinkGroup>,
    /// A custom image (JPEG, base64), or none for the first song's cover.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub art: Option<String>,
}

/// A counted play (seconds).
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct PlayRecord {
    pub song: String,
    pub start: i64,
    pub length: i64,
}

/// A History entry, at [at] milliseconds.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct HistoryEntry {
    pub song: String,
    pub at: i64,
}

/// Everything that only exists in this app, kept the same on every device through the server.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct LibraryState {
    /// Favorite songs, newest first.
    pub favorites: Vec<String>,
    pub favorite_albums: BTreeSet<String>,
    /// By name key.
    pub favorite_artists: BTreeSet<String>,
    pub groups: Vec<LinkGroup>,
    pub playlists: Vec<Playlist>,
    pub plays: Vec<PlayRecord>,
    pub history: Vec<HistoryEntry>,
    pub history_cleared_at: i64,
}

/// A name for matching across devices: "The", case, accents, spaces and punctuation ignored.
pub fn match_key(s: &str) -> String {
    name_key(s).nfd().filter(|c| c.is_alphanumeric()).flat_map(char::to_lowercase).collect()
}

/// The letter a name files under ("The Beatles" under B, numbers under #).
pub fn index_letter(name: &str) -> char {
    let c = name_key(name).nfd().find(|c| c.is_alphanumeric()).map(|c| c.to_ascii_uppercase());
    match c {
        Some(c) if c.is_ascii_uppercase() => c,
        _ => '#',
    }
}

/// "3:07" or "1:02:03".
pub fn format_time(seconds: f64) -> String {
    if !seconds.is_finite() || seconds < 0.0 {
        return "0:00".into();
    }
    let s = seconds as i64;
    if s >= 3600 { format!("{}:{:02}:{:02}", s / 3600, (s % 3600) / 60, s % 60) } else { format!("{}:{:02}", s / 60, s % 60) }
}

/// "1,234".
pub fn digits(n: usize) -> String {
    let s = n.to_string();
    let mut out = String::new();
    for (i, c) in s.chars().enumerate() {
        if i > 0 && (s.len() - i) % 3 == 0 {
            out.push(',');
        }
        out.push(c);
    }
    out
}

/// "1 song", "1,234 songs".
pub fn count(n: usize, what: &str) -> String {
    format!("{} {what}{}", digits(n), if n == 1 { "" } else { "s" })
}

/// "Rock · 1999": the parts that aren't empty, with a dot between them.
pub fn dotted<S: AsRef<str>>(parts: impl IntoIterator<Item = S>) -> String {
    let mut out = String::new();
    for p in parts {
        let p = p.as_ref();
        if !p.trim().is_empty() {
            out += if out.is_empty() { "" } else { " · " };
            out += p;
        }
    }
    out
}

/// "12 songs, 48 minutes".
pub fn length_text(songs: &[SongRef]) -> String {
    let minutes = (songs.iter().map(|s| s.duration).sum::<f64>() / 60.0) as usize;
    let time = if minutes >= 60 { format!("{} hr {} min", minutes / 60, minutes % 60) } else { count(minutes, "minute") };
    format!("{}, {time}", count(songs.len(), "song"))
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

/// "just now", "5 min ago", "2 hr ago", "yesterday", "3 days ago". [at] in milliseconds.
pub fn ago_text(at: i64) -> String {
    let min = (now_ms() - at) / 60_000;
    match min {
        m if m < 1 => "just now".into(),
        m if m < 60 => format!("{m} min ago"),
        m if m < 24 * 60 => format!("{} hr ago", m / 60),
        m if m < 48 * 60 => "yesterday".into(),
        m => format!("{} days ago", m / (24 * 60)),
    }
}

/// A setting with a few choices: each one's name (as settings.json has it), its label on screen,
/// and the one used when nothing (or something unknown) was saved.
macro_rules! choice {
    ($(#[$meta:meta])* pub enum $name:ident: $default:ident { $($variant:ident = $label:literal),+ $(,)? }) => {
        $(#[$meta])*
        #[derive(Clone, Copy, Debug, PartialEq, Eq)]
        pub enum $name { $($variant),+ }
        #[allow(dead_code)] // not every setting shows its labels
        impl $name {
            pub const ALL: &[$name] = &[$($name::$variant),+];
            pub fn label(self) -> &'static str {
                match self { $($name::$variant => $label),+ }
            }
            pub fn name(self) -> &'static str {
                match self { $($name::$variant => stringify!($variant)),+ }
            }
            pub fn parse(name: &str) -> $name {
                Self::ALL.iter().copied().find(|x| x.name() == name).unwrap_or($name::$default)
            }
        }
        impl Default for $name {
            fn default() -> $name { $name::$default }
        }
    };
}

choice! {
    /// Streaming quality: Original sends the file as is; the others ask the server for MP3.
    pub enum StreamQuality: Original { Original = "Original", High = "320 kbps", Medium = "192 kbps", Low = "128 kbps" }
}

impl StreamQuality {
    pub fn kbps(self) -> i32 {
        match self {
            Self::Original => 0,
            Self::High => 320,
            Self::Medium => 192,
            Self::Low => 128,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_and_letters() {
        assert_eq!(match_key("The Beatles"), "beatles");
        assert_eq!(match_key("Beyoncé – Halo!"), "beyoncehalo");
        assert_eq!(index_letter("The Beatles"), 'B');
        assert_eq!(index_letter("Élan"), 'E');
        assert_eq!(index_letter("2Pac"), '#');
        assert_eq!(format_time(187.0), "3:07");
        assert_eq!(format_time(3723.0), "1:02:03");
        assert_eq!((count(1, "song"), count(0, "play"), count(1234567, "song")), ("1 song".into(), "0 plays".into(), "1,234,567 songs".into()));
        assert_eq!(dotted(["", "Rock", " ", "1999"]), "Rock · 1999");
        assert_eq!((StreamQuality::parse("Low"), StreamQuality::parse("?")), (StreamQuality::Low, StreamQuality::Original));
    }

    #[test]
    fn song_json_matches_kotlin() {
        let s = Song { id: "a".into(), title: "T".into(), album_id: "al".into(), ..Default::default() };
        let j = serde_json::to_string(&s).unwrap();
        assert!(j.contains("\"albumArtist\":\"\"") && j.contains("\"albumId\":\"al\"") && !j.contains("coverArt"));
        let back: Song = serde_json::from_str(r#"{"id":"x","title":"t","artist":"a","album":"b","albumId":"c","unknown":1}"#).unwrap();
        assert_eq!(back.album_id, "c");
        let st: LibraryState = serde_json::from_str(r#"{"favorites":["a"],"favoriteAlbums":["x"],"groups":[{"id":"g","songIds":["a","b"],"color":-1}]}"#).unwrap();
        assert_eq!(st.groups[0].color, Some(-1));
    }
}
