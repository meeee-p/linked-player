//! Where the app keeps its data (%APPDATA%\Linked Player, shared with the Kotlin app) and the
//! small settings file. Port of Store.kt: the same file names and JSON shapes, so either app can
//! read what the other wrote.

use serde::de::DeserializeOwned;
use serde::Serialize;
use serde_json::{Map, Value};
use std::path::PathBuf;
use std::sync::{LazyLock, Mutex};

pub fn dir() -> &'static PathBuf {
    static DIR: LazyLock<PathBuf> = LazyLock::new(|| {
        let base = match std::env::var_os("APPDATA") {
            // Tests never touch the app's own data.
            _ if cfg!(test) => std::env::temp_dir().join(format!("linked-player-tests-{}", std::process::id())),
            Some(a) => PathBuf::from(a).join("Linked Player"),
            None => home().join(".linkedplayer"),
        };
        let _ = std::fs::create_dir_all(&base);
        base
    });
    &DIR
}

/// %LOCALAPPDATA%\Linked Player (covers).
pub fn cache_dir() -> &'static PathBuf {
    static DIR: LazyLock<PathBuf> = LazyLock::new(|| {
        let base = match std::env::var_os("LOCALAPPDATA") {
            Some(a) => PathBuf::from(a).join("Linked Player"),
            None => dir().join("cache"),
        };
        let _ = std::fs::create_dir_all(&base);
        base
    });
    &DIR
}

pub fn home() -> PathBuf {
    std::env::var_os("USERPROFILE").or_else(|| std::env::var_os("HOME")).map(PathBuf::from).unwrap_or_else(|| PathBuf::from("."))
}

pub fn file(name: &str) -> PathBuf {
    dir().join(name)
}

/// Saves of the same file from different threads, one at a time, and the newest snapshot of each
/// file written so far (see [save_in_order]).
static WRITING: LazyLock<Mutex<std::collections::HashMap<PathBuf, u64>>> = LazyLock::new(Default::default);
static NEXT: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);

/// A number taken when a snapshot is made, so a save that reaches the disk late doesn't replace
/// a newer one ([save_in_order]).
pub fn ticket() -> u64 {
    NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed)
}

/// Writes through a temporary file, so a crash mid-write never leaves half a file.
pub fn write_atomic(path: &std::path::Path, bytes: &[u8]) -> std::io::Result<()> {
    write_in_order(path, bytes, ticket()).map(|_| ())
}

/// [write_atomic], unless a snapshot newer than [ticket] was already written (then it returns
/// false). Each write has its own temporary file, and a failed rename never removes the file
/// that's there: two saves at once used to share one temporary name, and the loser deleted the
/// good file (Dec 2026, "Couldn't save queue.json").
pub fn write_in_order(path: &std::path::Path, bytes: &[u8], ticket: u64) -> std::io::Result<bool> {
    let mut written = WRITING.lock().unwrap_or_else(|e| e.into_inner());
    if written.get(path).is_some_and(|&t| t > ticket) {
        return Ok(false);
    }
    let name = path.file_name().and_then(|n| n.to_str()).unwrap_or("file");
    let tmp = path.with_file_name(format!("{name}.{}-{ticket}.tmp", std::process::id()));
    std::fs::write(&tmp, bytes)?;
    // Replacing can fail for a moment on Windows while something else has the file open (a virus
    // scanner, the other app reading it): try again shortly.
    let mut tries = 0;
    loop {
        match std::fs::rename(&tmp, path) {
            Ok(()) => break,
            Err(_) if tries < 5 => {
                tries += 1;
                std::thread::sleep(std::time::Duration::from_millis(40 * tries));
            }
            Err(e) => {
                let _ = std::fs::remove_file(&tmp);
                return Err(e);
            }
        }
    }
    written.insert(path.to_path_buf(), ticket);
    Ok(true)
}

pub fn save<T: Serialize + ?Sized>(value: &T, name: &str) {
    save_in_order(value, name, ticket());
}

/// [save] of a snapshot taken at [ticket]: skipped if a newer snapshot of the file got there first.
pub fn save_in_order<T: Serialize + ?Sized>(value: &T, name: &str, ticket: u64) {
    if let Ok(text) = serde_json::to_vec(value) {
        if let Err(e) = write_in_order(&file(name), &text, ticket) {
            crate::debug_log::warn("app", &format!("Couldn't save {name}: {e}"));
        }
    }
}

pub fn load<T: DeserializeOwned>(name: &str) -> Option<T> {
    load_checked(name).ok().flatten()
}

/// Like [load], but tells a missing file (Ok(None)) from one that couldn't be read (Err). A file
/// that couldn't be read is kept beside it as `<name>.unreadable-<time>` before anything can be
/// saved over it, so nothing in it is lost for good.
pub fn load_checked<T: DeserializeOwned>(name: &str) -> Result<Option<T>, ()> {
    let path = file(name);
    let Ok(bytes) = std::fs::read(&path) else { return Ok(None) };
    match serde_json::from_slice(&bytes) {
        Ok(v) => Ok(Some(v)),
        Err(e) => {
            let kept = path.with_file_name(format!("{name}.unreadable-{}", crate::model::now_ms()));
            let _ = std::fs::copy(&path, &kept);
            crate::debug_log::error("app", &format!("Couldn't read {name} ({e}); a copy was kept as {}", kept.display()));
            Err(())
        }
    }
}

pub fn delete(name: &str) {
    let _ = std::fs::remove_file(file(name));
}

/// Small settings (like the phones' SharedPreferences), saved as one JSON object in settings.json.
pub mod prefs {
    use super::*;

    static VALUES: LazyLock<Mutex<Map<String, Value>>> = LazyLock::new(|| Mutex::new(load::<Map<String, Value>>("settings.json").unwrap_or_default()));

    fn get(key: &str) -> Option<Value> {
        VALUES.lock().unwrap().get(key).cloned()
    }

    fn put(key: &str, v: Option<Value>) {
        let mut m = VALUES.lock().unwrap();
        match v {
            Some(v) => {
                if m.get(key) == Some(&v) {
                    return;
                }
                m.insert(key.to_string(), v);
            }
            None => {
                if m.remove(key).is_none() {
                    return;
                }
            }
        }
        save(&*m, "settings.json");
    }

    pub fn string(key: &str) -> Option<String> {
        match get(key)? {
            Value::String(s) => Some(s),
            Value::Null => None,
            other => Some(other.to_string()),
        }
    }

    pub fn bool(key: &str, default: bool) -> bool {
        match get(key) {
            Some(Value::Bool(b)) => b,
            Some(Value::String(s)) => s.parse().unwrap_or(default),
            _ => default,
        }
    }

    pub fn long(key: &str, default: i64) -> i64 {
        match get(key) {
            Some(Value::Number(n)) => n.as_i64().or_else(|| n.as_f64().map(|f| f as i64)).unwrap_or(default),
            Some(Value::String(s)) => s.parse().unwrap_or(default),
            _ => default,
        }
    }

    pub fn double(key: &str, default: f64) -> f64 {
        match get(key) {
            Some(Value::Number(n)) => n.as_f64().unwrap_or(default),
            Some(Value::String(s)) => s.parse().unwrap_or(default),
            _ => default,
        }
    }

    pub fn set_string(key: &str, v: Option<&str>) {
        put(key, v.map(|s| Value::String(s.to_string())));
    }
    pub fn set_bool(key: &str, v: bool) {
        put(key, Some(Value::Bool(v)));
    }
    pub fn set_long(key: &str, v: i64) {
        put(key, Some(Value::from(v)));
    }
    pub fn set_double(key: &str, v: f64) {
        put(key, Some(serde_json::Number::from_f64(v).map(Value::Number).unwrap_or(Value::Null)));
    }
    pub fn remove(key: &str) {
        put(key, None);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn saves_at_once_keep_the_newest() {
        let dir = std::env::temp_dir().join(format!("lp-store-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("queue.json");
        let tickets: Vec<u64> = (0..16).map(|_| ticket()).collect();
        let newest = *tickets.last().unwrap();
        let handles: Vec<_> = tickets
            .into_iter()
            .rev() // newest first, so older ones arrive late
            .map(|t| {
                let path = path.clone();
                std::thread::spawn(move || write_in_order(&path, t.to_string().as_bytes(), t).unwrap())
            })
            .collect();
        for h in handles {
            h.join().unwrap();
        }
        assert_eq!(std::fs::read_to_string(&path).unwrap(), newest.to_string());
        let leftovers = std::fs::read_dir(&dir).unwrap().filter(|e| e.as_ref().unwrap().path().extension().is_some_and(|x| x == "tmp")).count();
        assert_eq!(leftovers, 0);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
