//! Reading the JSON the music server and Last.fm send: numbers may come as text, one thing may come
//! without its list, and anything can be missing.

use serde_json::Value;

/// The things under [path] ("a/b"): a list, one thing on its own, or none.
pub fn list<'a>(v: &'a Value, path: &str) -> Vec<&'a Value> {
    match at(v, path) {
        Value::Array(a) => a.iter().collect(),
        one @ Value::Object(_) => vec![one],
        _ => vec![],
    }
}

/// What's under [path] ("a/b"), or null.
pub fn at<'a>(v: &'a Value, path: &str) -> &'a Value {
    path.split('/').fold(v, |v, k| &v[k])
}

pub fn text(v: &Value, path: &str) -> String {
    match at(v, path) {
        Value::String(s) => s.clone(),
        Value::Number(n) => n.to_string(),
        Value::Bool(b) => b.to_string(),
        _ => String::new(),
    }
}

/// Text that isn't blank.
pub fn some_text(v: &Value, path: &str) -> Option<String> {
    Some(text(v, path)).filter(|t| !t.trim().is_empty())
}

pub fn int(v: &Value, path: &str) -> i64 {
    match at(v, path) {
        Value::Number(n) => n.as_i64().or_else(|| n.as_f64().map(|f| f as i64)).unwrap_or(0),
        Value::String(s) => s.parse().unwrap_or(0),
        _ => 0,
    }
}

pub fn flag(v: &Value, path: &str) -> bool {
    match at(v, path) {
        Value::Bool(b) => *b,
        Value::String(s) => s == "true",
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn reads_what_servers_send() {
        let v = json!({ "a": { "song": { "id": 7, "year": "1999", "video": "true", "name": " " } }, "b": [1, 2] });
        assert_eq!(list(&v, "a/song").len(), 1);
        assert_eq!(list(&v, "b").len(), 2);
        assert!(list(&v, "a/none").is_empty() && list(&v, "b/song/x").is_empty());
        assert_eq!((text(&v, "a/song/id"), int(&v, "a/song/year")), ("7".to_string(), 1999));
        assert!(flag(&v, "a/song/video") && !flag(&v, "a/song"));
        assert_eq!(some_text(&v, "a/song/name"), None);
    }
}
