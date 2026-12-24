//! The pages, and the sidebar's names for them.

use crate::core::stats::Kind;

#[derive(Clone, PartialEq, Debug)]
pub enum Route {
    Recent,
    Songs,
    Albums,
    Artists,
    Linked,
    Duplicates,
    Favorites,
    /// "most", "recent" or "never" played.
    Smart(String),
    Album(String),
    Artist(String),
    Playlist(String),
    Search,
    Stats,
    /// Stats: the plays of one bar of the chart (seconds from, to), and its name.
    StatsPeriod(i64, i64, String),
    /// Stats: one song, artist or album, by its key.
    StatsOf(Kind, String),
    Server,
    Settings,
}

/// The sidebar's entries that are a page of their own.
const SIDEBAR: [(&str, Route); 10] = [
    ("recent", Route::Recent),
    ("artists", Route::Artists),
    ("albums", Route::Albums),
    ("songs", Route::Songs),
    ("linked", Route::Linked),
    ("duplicates", Route::Duplicates),
    ("favorites", Route::Favorites),
    ("stats", Route::Stats),
    ("server", Route::Server),
    ("settings", Route::Settings),
];

impl Route {
    pub fn from_key(key: &str) -> Route {
        match key.split_once(':') {
            Some(("smart", k)) => Route::Smart(k.into()),
            Some(("playlist", id)) => Route::Playlist(id.into()),
            _ => SIDEBAR.iter().find(|(k, _)| *k == key).map_or(Route::Recent, |(_, r)| r.clone()),
        }
    }

    /// The sidebar entry this page lights up ("" for none).
    pub fn side_key(&self) -> String {
        match self {
            Route::Smart(k) => format!("smart:{k}"),
            Route::Playlist(id) => format!("playlist:{id}"),
            _ if self.is_stats() => "stats".into(),
            _ => SIDEBAR.iter().find(|(_, r)| r == self).map_or("", |(k, _)| k).into(),
        }
    }

    pub fn is_stats(&self) -> bool {
        matches!(self, Route::Stats | Route::StatsPeriod(..) | Route::StatsOf(..))
    }

    /// Its songs are rows with columns (Song, Artist, Album, Time).
    pub fn has_columns(&self) -> bool {
        matches!(self, Route::Playlist(_) | Route::Favorites)
    }

    /// `Ui.page-kind`: Settings and Server are drawn by screens of their own, the rest are lists.
    pub fn page_kind(&self) -> i32 {
        match self {
            Route::Settings => 1,
            Route::Server => 2,
            _ => 0,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sidebar_names_lead_back_to_their_page() {
        for (key, route) in &SIDEBAR {
            assert_eq!((Route::from_key(key), route.side_key().as_str()), (route.clone(), *key));
        }
        for key in ["smart:most", "playlist:a:b"] {
            assert_eq!(Route::from_key(key).side_key(), key);
        }
        assert_eq!(Route::StatsOf(Kind::Song, "x".into()).side_key(), "stats");
        assert_eq!(Route::Album("x".into()).side_key(), "");
        assert_eq!(Route::from_key("?"), Route::Recent);
    }
}
