//! The music server (Navidrome or another Subsonic server). Port of Subsonic.kt: same requests.
//! The password is never stored: Subsonic accepts md5(password + salt) with the salt.

use crate::core::mirror;
use crate::http::{agent, enc, BODY_LIMIT};
use crate::json::{at, flag, int, list, some_text, text};
use crate::model::{Song, StreamQuality};
use md5::{Digest, Md5};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};

const API: &str = "1.16.1";
const CLIENT: &str = "LinkedPlayer";
/// The hidden playlist holding the sync data (the same name on every device).
pub const SYNC_PLAYLIST: &str = "Linked Player sync data (don't edit or delete)";

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct ServerConfig {
    pub url: String,
    pub user: String,
    pub salt: String,
    pub token: String,
}

impl ServerConfig {
    /// Names this server and user in what's kept for them.
    pub fn owner(&self) -> String {
        format!("{}|{}", self.url, self.user)
    }
}

pub type Res<T> = Result<T, String>;

pub fn md5_hex(text: &str) -> String {
    Md5::digest(text.as_bytes()).iter().map(|b| format!("{b:02x}")).collect()
}

pub fn make_config(url: &str, user: &str, password: &str) -> ServerConfig {
    let bytes: [u8; 8] = rand::random();
    let salt: String = bytes.iter().map(|b| format!("{b:02x}")).collect();
    let mut u = url.trim().trim_end_matches('/').to_string();
    if !u.starts_with("http://") && !u.starts_with("https://") {
        u = format!("http://{u}");
    }
    ServerConfig { url: u, user: user.trim().to_string(), token: md5_hex(&format!("{password}{salt}")), salt }
}

fn query(c: &ServerConfig, params: &[(&str, &str)], multi: &[(&str, String)]) -> String {
    let base = [("u", c.user.as_str()), ("t", &c.token), ("s", &c.salt), ("v", API), ("c", CLIENT), ("f", "json")];
    base.iter()
        .chain(params.iter())
        .map(|(k, v)| format!("{}={}", enc(k), enc(v)))
        .chain(multi.iter().map(|(k, v)| format!("{}={}", enc(k), enc(v))))
        .collect::<Vec<_>>()
        .join("&")
}

pub fn url(c: &ServerConfig, method: &str, params: &[(&str, &str)]) -> String {
    format!("{}/rest/{}?{}", c.url, method, query(c, params, &[]))
}

const UNREACHABLE: &str = "Couldn't reach the server. Check the address and that it's running.";

/// One API call. With [post] (or repeated [multi] parameters), the parameters go in a form body.
pub fn call_with(c: &ServerConfig, method: &str, params: &[(&str, &str)], post: bool, multi: &[(&str, String)]) -> Res<Value> {
    let res = if post || !multi.is_empty() {
        agent()
            .post(&format!("{}/rest/{}", c.url, method))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .send(query(c, params, multi))
    } else {
        agent().get(&url(c, method, params)).call()
    };
    let mut res = res.map_err(|_| UNREACHABLE.to_string())?;
    let code = res.status().as_u16();
    if !(200..300).contains(&code) {
        return Err(format!("The server answered with error {code}. Check the address."));
    }
    let body = res.body_mut().with_config().limit(BODY_LIMIT).read_to_vec().map_err(|_| UNREACHABLE.to_string())?;
    let mut root: Value = serde_json::from_slice(&body).map_err(|_| "That address isn't a Subsonic music server.".to_string())?;
    let root = root.get_mut("subsonic-response").map(Value::take).ok_or("That address isn't a Subsonic music server.")?;
    if text(&root, "status") != "ok" {
        return Err(match int(&root, "error/code") {
            40 | 41 => "Wrong username or password.".into(),
            _ => some_text(&root, "error/message").unwrap_or("The server returned an error.".into()),
        });
    }
    Ok(root)
}

pub fn call(c: &ServerConfig, method: &str, params: &[(&str, &str)]) -> Res<Value> {
    call_with(c, method, params, false, &[])
}

pub fn post(c: &ServerConfig, method: &str, params: &[(&str, &str)]) -> Res<Value> {
    call_with(c, method, params, true, &[])
}

/// What the server still knows about a song id (Navidrome keeps a song whose file went missing
/// until the missing files are purged): title, artist, album.
pub fn song_name(c: &ServerConfig, id: &str) -> Option<(String, String, String)> {
    let root = call(c, "getSong", &[("id", id)]).ok()?;
    Some((some_text(&root, "song/title")?, text(&root, "song/artist"), text(&root, "song/album")))
}

// ---------------- Server status ----------------

#[derive(Clone, Debug, Default)]
pub struct Status {
    pub software: String,
    pub version: String,
    pub songs: i64,
    pub folders: i64,
    pub last_scan: i64,
    pub scanning: bool,
    pub ping_ms: i64,
}

pub fn status(c: &ServerConfig) -> Res<Status> {
    let t0 = std::time::Instant::now();
    let ping = call(c, "ping", &[])?;
    let ping_ms = t0.elapsed().as_millis() as i64;
    let scan = call(c, "getScanStatus", &[]).unwrap_or_default();
    let scan = at(&scan, "scanStatus");
    let mut software = some_text(&ping, "type").unwrap_or("Subsonic server".into());
    if let Some(first) = software.get_mut(..1) {
        first.make_ascii_uppercase();
    }
    Ok(Status {
        software,
        version: text(&ping, "serverVersion"),
        songs: int(scan, "count"),
        folders: int(scan, "folderCount"),
        last_scan: time(scan, "lastScan").map(|d| d.timestamp_millis()).unwrap_or(0),
        scanning: flag(scan, "scanning"),
        ping_ms,
    })
}

/// Asks the server to look for new and changed music (Navidrome: admin users only).
pub fn start_scan(c: &ServerConfig) -> Res<()> {
    call(c, "startScan", &[]).map(|_| ()).map_err(|e| format!("The server didn't start a scan. On Navidrome only admin users can ({e})"))
}

// ---------------- Library ----------------

const PAGE: usize = 500;

/// Asks for one page after the other ([page] gets the offset and says how many came) until one isn't full.
fn pages(mut page: impl FnMut(&str) -> Res<usize>) -> Res<()> {
    let mut offset = 0;
    while page(&offset.to_string())? >= PAGE {
        offset += PAGE;
    }
    Ok(())
}

/// Every song on the server (an empty search returns everything on Navidrome).
pub fn all_songs(c: &ServerConfig) -> Res<Vec<Song>> {
    let size = PAGE.to_string();
    let mut out = Vec::new();
    pages(|offset| {
        let root = call(c, "search3", &[("query", ""), ("songCount", &size), ("songOffset", offset), ("artistCount", "0"), ("albumCount", "0")])?;
        let songs = list(&root, "searchResult3/song");
        out.extend(songs.iter().filter_map(|o| song(o)));
        Ok(songs.len())
    })?;
    if out.is_empty() {
        // Fallback: walk every album.
        pages(|offset| {
            let root = call(c, "getAlbumList2", &[("type", "alphabeticalByName"), ("size", &size), ("offset", offset)])?;
            let albums = list(&root, "albumList2/album");
            for id in albums.iter().filter_map(|a| some_text(a, "id")) {
                out.extend(list(&call(c, "getAlbum", &[("id", &id)])?, "album/song").into_iter().filter_map(song));
            }
            Ok(albums.len())
        })?;
    }
    Ok(out)
}

fn time(o: &Value, path: &str) -> Option<chrono::DateTime<chrono::FixedOffset>> {
    chrono::DateTime::parse_from_rfc3339(&text(o, path)).ok()
}

fn song(o: &Value) -> Option<Song> {
    if flag(o, "isVideo") {
        return None;
    }
    let artist = some_text(o, "artist").unwrap_or("Unknown artist".into());
    let album = some_text(o, "album").unwrap_or("Unknown album".into());
    let album_artist = list(o, "albumArtists").first().and_then(|a| some_text(a, "name")).unwrap_or_else(|| text(o, "displayAlbumArtist"));
    let gain = |key: &str| o["replayGain"][key].as_f64().filter(|g| g.is_finite());
    Some(Song {
        id: some_text(o, "id")?,
        title: some_text(o, "title").unwrap_or("Unknown title".into()),
        album_id: some_text(o, "albumId").unwrap_or_else(|| format!("album:{album}")),
        album_artist: if album_artist == artist { String::new() } else { album_artist },
        artist,
        album,
        duration: int(o, "duration") as f64,
        track: int(o, "track") as i32,
        disc: int(o, "discNumber") as i32,
        year: int(o, "year") as i32,
        genre: text(o, "genre"),
        created: time(o, "created").map(|d| d.timestamp()).unwrap_or(0),
        cover_art: some_text(o, "coverArt"),
        suffix: text(o, "suffix"),
        bit_rate: int(o, "bitRate") as i32,
        sample_rate: int(o, "samplingRate") as i32,
        bit_depth: int(o, "bitDepth") as i32,
        size: int(o, "size"),
        path: None,
        server_path: some_text(o, "path"),
        track_gain: gain("trackGain"),
        album_gain: gain("albumGain"),
    })
}

pub fn stream_url(c: &ServerConfig, song_id: &str, quality: StreamQuality) -> String {
    if quality == StreamQuality::Original {
        url(c, "stream", &[("id", song_id), ("format", "raw")])
    } else {
        let kbps = quality.kbps().to_string();
        url(c, "stream", &[("id", song_id), ("maxBitRate", &kbps), ("format", "mp3"), ("estimateContentLength", "true")])
    }
}

/// The file itself (for downloads): `download` keeps it as it is on the server.
pub fn download_url(c: &ServerConfig, song_id: &str) -> String {
    url(c, "download", &[("id", song_id)])
}

pub fn cover_url(c: &ServerConfig, cover_art: &str, size: u32) -> String {
    url(c, "getCoverArt", &[("id", cover_art), ("size", &size.to_string())])
}

/// The ids of the things under [path].
fn ids<T: FromIterator<String>>(root: &Value, path: &str) -> T {
    list(root, path).into_iter().filter_map(|o| some_text(o, "id")).collect()
}

/// Songs like this one (Navidrome asks Last.fm), as server ids.
pub fn similar_songs(c: &ServerConfig, song_id: &str, count: usize) -> Res<Vec<String>> {
    let root = call(c, "getSimilarSongs", &[("id", song_id), ("count", &count.to_string())])?;
    Ok(ids(&root, "similarSongs/song"))
}

// ---------------- Hidden playlists (sync data, the shared Last.fm history) ----------------

static RENAMED_OLD: AtomicBool = AtomicBool::new(false);

fn playlists(c: &ServerConfig) -> Res<Vec<Value>> {
    Ok(list(&call(c, "getPlaylists", &[])?, "playlists/playlist").into_iter().cloned().collect())
}

fn owner_is_me(c: &ServerConfig, o: &Value) -> bool {
    some_text(o, "owner").is_none_or(|owner| owner == c.user)
}

/// Hidden playlists from before the rename ("Inorder Player …") get the new name, once.
pub fn rename_old_playlists(c: &ServerConfig) {
    if RENAMED_OLD.load(Ordering::Relaxed) {
        return;
    }
    let Ok(list) = playlists(c) else { return };
    let names: HashSet<String> = list.iter().map(|o| text(o, "name")).collect();
    for o in &list {
        let name = text(o, "name");
        let Some(rest) = name.strip_prefix("Inorder Player ") else { continue };
        if !owner_is_me(c, o) {
            continue;
        }
        let renamed = format!("Linked Player {rest}");
        if !names.contains(&renamed) {
            let _ = call(c, "updatePlaylist", &[("playlistId", &text(o, "id")), ("name", &renamed)]);
        }
    }
    RENAMED_OLD.store(true, Ordering::Relaxed);
}

/// This user's playlists whose names start with [prefix]: name → id.
pub fn playlists_named(c: &ServerConfig, prefix: &str) -> Res<HashMap<String, String>> {
    rename_old_playlists(c);
    let mut out = HashMap::new();
    for o in playlists(c)? {
        let name = text(&o, "name");
        if name.starts_with(prefix) && owner_is_me(c, &o) && !out.contains_key(&name) {
            out.insert(name, text(&o, "id"));
        }
    }
    Ok(out)
}

pub fn playlist_comment(c: &ServerConfig, id: &str) -> Res<String> {
    Ok(text(&call(c, "getPlaylist", &[("id", id)])?, "playlist/comment"))
}

/// Saves [comment] as a hidden playlist's description, making it (named [name]) if [id] is None. Returns its id.
pub fn write_playlist_comment(c: &ServerConfig, id: Option<&str>, name: &str, comment: &str) -> Res<String> {
    let pid = match id {
        Some(id) => id.to_string(),
        None => match some_text(&call(c, "createPlaylist", &[("name", name)])?, "playlist/id") {
            Some(made) => made,
            None => playlists_named(c, name)?.remove(name).ok_or("The server didn't make the playlist.")?,
        },
    };
    post(c, "updatePlaylist", &[("playlistId", &pid), ("comment", comment), ("public", "false")])?;
    Ok(pid)
}

pub fn delete_playlist(c: &ServerConfig, id: &str) -> Res<()> {
    call(c, "deletePlaylist", &[("id", id)]).map(|_| ())
}

// ---------------- Copy to Navidrome (core::mirror) ----------------

/// What's starred on the server now: song ids, album ids.
pub fn starred(c: &ServerConfig) -> Res<(HashSet<String>, HashSet<String>)> {
    let root = call(c, "getStarred2", &[])?;
    Ok((ids(&root, "starred2/song"), ids(&root, "starred2/album")))
}

pub fn own_playlists(c: &ServerConfig) -> Res<Vec<mirror::ServerPlaylist>> {
    Ok(playlists(c)?
        .iter()
        .filter(|o| owner_is_me(c, o))
        .map(|o| mirror::ServerPlaylist { id: text(o, "id"), name: text(o, "name"), comment: text(o, "comment"), song_count: int(o, "songCount") as usize })
        .collect())
}

pub fn set_stars(c: &ServerConfig, songs: &[String], albums: &[String], on: bool) -> Res<()> {
    let all: Vec<(&str, String)> = songs.iter().map(|x| ("id", x.clone())).chain(albums.iter().map(|x| ("albumId", x.clone()))).collect();
    for chunk in all.chunks(100) {
        call_with(c, if on { "star" } else { "unstar" }, &[], true, chunk)?;
    }
    Ok(())
}

pub fn write_copied_playlist(c: &ServerConfig, w: &mirror::Write) -> Res<()> {
    let songs: Vec<(&str, String)> = w.songs.iter().map(|x| ("songId", x.clone())).collect();
    if let Some(server_id) = &w.server_id {
        call_with(c, "createPlaylist", &[("playlistId", server_id)], true, &songs)?;
        return Ok(());
    }
    let made = call_with(c, "createPlaylist", &[("name", &w.name)], true, &songs)?;
    let id = some_text(&made, "playlist/id").ok_or_else(|| format!("The server didn't make the playlist “{}”.", w.name))?;
    post(c, "updatePlaylist", &[("playlistId", &id), ("comment", &format!("{}{}", mirror::MARK, w.app_id)), ("public", "false")])?;
    Ok(())
}

pub fn rename_playlist(c: &ServerConfig, id: &str, name: &str) -> Res<()> {
    post(c, "updatePlaylist", &[("playlistId", id), ("name", name)]).map(|_| ())
}

/// The sync playlist's id and description, or None if there isn't one yet.
pub fn read_sync_data(c: &ServerConfig) -> Res<Option<(String, String)>> {
    let Some(id) = playlists_named(c, SYNC_PLAYLIST)?.remove(SYNC_PLAYLIST) else { return Ok(None) };
    playlist_comment(c, &id).map(|text| Some((id, text)))
}

pub fn write_sync_data(c: &ServerConfig, id: Option<&str>, data: &str) -> Res<String> {
    write_playlist_comment(c, id, SYNC_PLAYLIST, data)
}
