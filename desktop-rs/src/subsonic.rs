//! The music server (Navidrome or another Subsonic server). Port of Subsonic.kt: same requests.
//! The password is never stored: Subsonic accepts md5(password + salt) with the salt.

use crate::core::mirror;
use crate::http::{agent, enc, BODY_LIMIT};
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

pub type Res<T> = Result<T, String>;

// Small helpers for reading the server's JSON.
pub fn arr(v: Option<&Value>) -> Vec<&Value> {
    match v {
        Some(Value::Array(a)) => a.iter().collect(),
        Some(o @ Value::Object(_)) => vec![o],
        _ => vec![],
    }
}
pub fn s(v: &Value, k: &str) -> String {
    match v.get(k) {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Number(n)) => n.to_string(),
        Some(Value::Bool(b)) => b.to_string(),
        _ => String::new(),
    }
}
pub fn i(v: &Value, k: &str) -> i64 {
    match v.get(k) {
        Some(Value::Number(n)) => n.as_i64().or_else(|| n.as_f64().map(|f| f as i64)).unwrap_or(0),
        Some(Value::String(s)) => s.parse().unwrap_or(0),
        _ => 0,
    }
}
pub fn b(v: &Value, k: &str) -> bool {
    match v.get(k) {
        Some(Value::Bool(b)) => *b,
        Some(Value::String(s)) => s == "true",
        _ => false,
    }
}
fn or(a: String, b: impl FnOnce() -> String) -> String {
    if a.trim().is_empty() { b() } else { a }
}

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
    if s(&root, "status") != "ok" {
        let err = root.get("error").cloned().unwrap_or(Value::Null);
        let code = i(&err, "code");
        if code == 40 || code == 41 {
            return Err("Wrong username or password.".into());
        }
        return Err(or(s(&err, "message"), || "The server returned an error.".into()));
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
    let song = root.get("song")?;
    let title = s(song, "title");
    (!title.is_empty()).then(|| (title, s(song, "artist"), s(song, "album")))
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
    let scan = call(c, "getScanStatus", &[]).ok().and_then(|r| r.get("scanStatus").cloned()).unwrap_or(Value::Null);
    let last = chrono::DateTime::parse_from_rfc3339(&s(&scan, "lastScan")).map(|d| d.timestamp_millis()).unwrap_or(0);
    let mut software = s(&ping, "type");
    if let Some(f) = software.get(..1) {
        software = f.to_uppercase() + &software[1..];
    }
    Ok(Status {
        software: or(software, || "Subsonic server".into()),
        version: s(&ping, "serverVersion"),
        songs: i(&scan, "count"),
        folders: i(&scan, "folderCount"),
        last_scan: last,
        scanning: b(&scan, "scanning"),
        ping_ms,
    })
}

/// Asks the server to look for new and changed music (Navidrome: admin users only).
pub fn start_scan(c: &ServerConfig) -> Res<()> {
    call(c, "startScan", &[]).map(|_| ()).map_err(|e| format!("The server didn't start a scan. On Navidrome only admin users can ({e})"))
}

// ---------------- Library ----------------

/// Every song on the server (an empty search returns everything on Navidrome).
pub fn all_songs(c: &ServerConfig) -> Res<Vec<Song>> {
    let mut out = Vec::new();
    let mut offset = 0;
    loop {
        let off = offset.to_string();
        let root = call(c, "search3", &[("query", ""), ("songCount", "500"), ("songOffset", &off), ("artistCount", "0"), ("albumCount", "0")])?;
        let list = arr(root.get("searchResult3").and_then(|r| r.get("song")));
        let n = list.len();
        out.extend(list.into_iter().filter_map(song));
        if n < 500 {
            break;
        }
        offset += 500;
    }
    if out.is_empty() {
        // Fallback: walk every album.
        let mut album_offset = 0;
        loop {
            let off = album_offset.to_string();
            let root = call(c, "getAlbumList2", &[("type", "alphabeticalByName"), ("size", "500"), ("offset", &off)])?;
            let albums = arr(root.get("albumList2").and_then(|r| r.get("album")));
            let n = albums.len();
            for a in albums {
                let id = s(a, "id");
                if id.is_empty() {
                    continue;
                }
                let album = call(c, "getAlbum", &[("id", &id)])?;
                out.extend(arr(album.get("album").and_then(|a| a.get("song"))).into_iter().filter_map(song));
            }
            if n < 500 {
                break;
            }
            album_offset += 500;
        }
    }
    Ok(out)
}

fn song(o: &Value) -> Option<Song> {
    if b(o, "isVideo") {
        return None;
    }
    let id = s(o, "id");
    if id.is_empty() {
        return None;
    }
    let artist = or(s(o, "artist"), || "Unknown artist".into());
    let first_album_artist = arr(o.get("albumArtists")).first().map(|a| s(a, "name")).unwrap_or_default();
    let mut album_artist = or(first_album_artist, || s(o, "displayAlbumArtist"));
    if album_artist == artist {
        album_artist.clear();
    }
    let album = or(s(o, "album"), || "Unknown album".into());
    let cover = s(o, "coverArt");
    let path = s(o, "path");
    let gain = |key: &str| o.get("replayGain").and_then(|g| g.get(key)).and_then(|v| v.as_f64()).filter(|g| g.is_finite());
    Some(Song {
        title: or(s(o, "title"), || "Unknown title".into()),
        album_id: or(s(o, "albumId"), || format!("album:{album}")),
        artist,
        album,
        album_artist,
        duration: i(o, "duration") as f64,
        track: i(o, "track") as i32,
        disc: i(o, "discNumber") as i32,
        year: i(o, "year") as i32,
        genre: s(o, "genre"),
        created: chrono::DateTime::parse_from_rfc3339(&s(o, "created")).map(|d| d.timestamp()).unwrap_or(0),
        cover_art: if cover.is_empty() { None } else { Some(cover) },
        suffix: s(o, "suffix"),
        bit_rate: i(o, "bitRate") as i32,
        sample_rate: i(o, "samplingRate") as i32,
        bit_depth: i(o, "bitDepth") as i32,
        size: i(o, "size"),
        path: None,
        server_path: if path.is_empty() { None } else { Some(path) },
        track_gain: gain("trackGain"),
        album_gain: gain("albumGain"),
        id,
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

/// Songs like this one (Navidrome asks Last.fm), as server ids.
pub fn similar_songs(c: &ServerConfig, song_id: &str, count: usize) -> Res<Vec<String>> {
    let root = call(c, "getSimilarSongs", &[("id", song_id), ("count", &count.to_string())])?;
    Ok(arr(root.get("similarSongs").and_then(|r| r.get("song"))).into_iter().map(|o| s(o, "id")).filter(|s| !s.is_empty()).collect())
}

// ---------------- Hidden playlists (sync data, the shared Last.fm history) ----------------

static RENAMED_OLD: AtomicBool = AtomicBool::new(false);

fn playlists(c: &ServerConfig) -> Res<Vec<Value>> {
    let root = call(c, "getPlaylists", &[])?;
    Ok(arr(root.get("playlists").and_then(|p| p.get("playlist"))).into_iter().cloned().collect())
}

fn owner_is_me(c: &ServerConfig, o: &Value) -> bool {
    let owner = s(o, "owner");
    owner.is_empty() || owner == c.user
}

/// Hidden playlists from before the rename ("Inorder Player …") get the new name, once.
pub fn rename_old_playlists(c: &ServerConfig) {
    if RENAMED_OLD.load(Ordering::Relaxed) {
        return;
    }
    let Ok(list) = playlists(c) else { return };
    let names: HashSet<String> = list.iter().map(|o| s(o, "name")).collect();
    for o in &list {
        let name = s(o, "name");
        let Some(rest) = name.strip_prefix("Inorder Player ") else { continue };
        if !owner_is_me(c, o) {
            continue;
        }
        let renamed = format!("Linked Player {rest}");
        if !names.contains(&renamed) {
            let _ = call(c, "updatePlaylist", &[("playlistId", &s(o, "id")), ("name", &renamed)]);
        }
    }
    RENAMED_OLD.store(true, Ordering::Relaxed);
}

/// This user's playlists whose names start with [prefix]: name → id.
pub fn playlists_named(c: &ServerConfig, prefix: &str) -> Res<HashMap<String, String>> {
    rename_old_playlists(c);
    let mut out = HashMap::new();
    for o in playlists(c)? {
        let name = s(&o, "name");
        if name.starts_with(prefix) && owner_is_me(c, &o) && !out.contains_key(&name) {
            out.insert(name, s(&o, "id"));
        }
    }
    Ok(out)
}

pub fn playlist_comment(c: &ServerConfig, id: &str) -> Res<String> {
    let root = call(c, "getPlaylist", &[("id", id)])?;
    Ok(root.get("playlist").map(|p| s(p, "comment")).unwrap_or_default())
}

/// Saves [text] as a hidden playlist's description, making it (named [name]) if [id] is None. Returns its id.
pub fn write_playlist_comment(c: &ServerConfig, id: Option<&str>, name: &str, text: &str) -> Res<String> {
    let pid = match id {
        Some(id) => id.to_string(),
        None => {
            let made = call(c, "createPlaylist", &[("name", name)])?.get("playlist").map(|p| s(p, "id")).unwrap_or_default();
            if !made.is_empty() {
                made
            } else {
                playlists_named(c, name)?.remove(name).ok_or("The server didn't make the playlist.")?
            }
        }
    };
    post(c, "updatePlaylist", &[("playlistId", &pid), ("comment", text), ("public", "false")])?;
    Ok(pid)
}

pub fn delete_playlist(c: &ServerConfig, id: &str) -> Res<()> {
    call(c, "deletePlaylist", &[("id", id)]).map(|_| ())
}

// ---------------- Copy to Navidrome (core::mirror) ----------------

/// What's starred on the server now: song ids, album ids.
pub fn starred(c: &ServerConfig) -> Res<(HashSet<String>, HashSet<String>)> {
    let root = call(c, "getStarred2", &[])?;
    let st = root.get("starred2");
    let ids = |k: &str| arr(st.and_then(|x| x.get(k))).into_iter().map(|o| s(o, "id")).filter(|s| !s.is_empty()).collect();
    Ok((ids("song"), ids("album")))
}

pub fn own_playlists(c: &ServerConfig) -> Res<Vec<mirror::ServerPlaylist>> {
    Ok(playlists(c)?
        .iter()
        .filter(|o| owner_is_me(c, o))
        .map(|o| mirror::ServerPlaylist { id: s(o, "id"), name: s(o, "name"), comment: s(o, "comment"), song_count: i(o, "songCount") as usize })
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
    let id = call_with(c, "createPlaylist", &[("name", &w.name)], true, &songs)?.get("playlist").map(|p| s(p, "id")).unwrap_or_default();
    if id.is_empty() {
        return Err(format!("The server didn't make the playlist “{}”.", w.name));
    }
    post(c, "updatePlaylist", &[("playlistId", &id), ("comment", &format!("{}{}", mirror::MARK, w.app_id)), ("public", "false")])?;
    Ok(())
}

pub fn rename_playlist(c: &ServerConfig, id: &str, name: &str) -> Res<()> {
    post(c, "updatePlaylist", &[("playlistId", id), ("name", name)]).map(|_| ())
}

/// The sync playlist's id and description, or None if there isn't one yet.
pub fn read_sync_data(c: &ServerConfig) -> Res<Option<(String, String)>> {
    let Some(id) = playlists_named(c, SYNC_PLAYLIST)?.remove(SYNC_PLAYLIST) else { return Ok(None) };
    let text = playlist_comment(c, &id)?;
    Ok(Some((id, text)))
}

pub fn write_sync_data(c: &ServerConfig, id: Option<&str>, text: &str) -> Res<String> {
    write_playlist_comment(c, id, SYNC_PLAYLIST, text)
}
