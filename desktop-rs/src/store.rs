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

/// Writes through a temporary file, so a crash mid-write never leaves half a file.
pub fn write_atomic(path: &std::path::Path, bytes: &[u8]) -> std::io::Result<()> {
    let tmp = path.with_file_name(format!("{}.tmp", path.file_name().and_then(|n| n.to_str()).unwrap_or("file")));
    std::fs::write(&tmp, bytes)?;
    if std::fs::rename(&tmp, path).is_err() {
        let _ = std::fs::remove_file(path);
        std::fs::rename(&tmp, path)?;
    }
    Ok(())
}

pub fn save<T: Serialize + ?Sized>(value: &T, name: &str) {
    if let Ok(text) = serde_json::to_vec(value) {
        if let Err(e) = write_atomic(&file(name), &text) {
            crate::debug_log::warn("app", &format!("Couldn't save {name}: {e}"));
        }
    }
}

pub fn load<T: DeserializeOwned>(name: &str) -> Option<T> {
    let bytes = std::fs::read(file(name)).ok()?;
    match serde_json::from_slice(&bytes) {
        Ok(v) => Some(v),
        Err(e) => {
            crate::debug_log::warn("app", &format!("Couldn't read {name}: {e}"));
            None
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
