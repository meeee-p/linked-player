//! The Last.fm history shared through the server in parts of 25,000 (port of HistoryShare.kt).
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct HistoryItem {
    #[serde(rename = "t")]
    pub time: i64,
    #[serde(rename = "a")]
    pub artist: String,
    #[serde(rename = "s")]
    pub title: String,
    #[serde(rename = "l", default, skip_serializing_if = "String::is_empty")]
    pub album: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct HistoryPart {
    pub user: String,
    pub part: i32,
    pub items: Vec<HistoryItem>,
}

pub const PART_SIZE: usize = 25_000;
pub const PREFIX: &str = "Linked Player Last.fm history (part ";

pub fn name_for(part: usize) -> String {
    format!("{PREFIX}{part})")
}

pub fn part_of(name: &str) -> Option<usize> {
    if name.starts_with(PREFIX) && name.ends_with(')') {
        name[PREFIX.len()..name.len() - 1].parse().ok()
    } else {
        None
    }
}

pub fn encode(part: &HistoryPart) -> String {
    serde_json::to_string(part).unwrap_or_default()
}

pub fn decode(text: &str) -> Result<HistoryPart, String> {
    serde_json::from_str(text).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn names_and_round_trip() {
        assert_eq!(part_of(&name_for(3)), Some(3));
        assert_eq!(part_of("Something else"), None);
        let part = HistoryPart { user: "me".into(), part: 1, items: vec![HistoryItem { time: 5, artist: "A".into(), title: "B".into(), album: "C".into() }, HistoryItem { time: 6, artist: "D".into(), title: "E".into(), album: String::new() }] };
        assert_eq!(decode(&encode(&part)).unwrap(), part);
        assert_eq!(encode(&part), r#"{"user":"me","part":1,"items":[{"t":5,"a":"A","s":"B","l":"C"},{"t":6,"a":"D","s":"E"}]}"#);
    }
}
