//! The library as the screens show it: the server's songs and the PC's joined, copies hidden,
//! albums and artists built, and the lists made from plays.

use super::*;
use crate::core::shuffle::name_key;

impl App {
    /// Joins the server's songs and the PC's, hides duplicates, builds albums and artists.
    pub fn rebuild_library(&mut self) {
        self.match_copies();
        let shown = self.server_songs.iter().filter(|s| !self.local_copy_of_server.contains_key(&s.id));
        self.songs = self.local_songs.iter().chain(shown).cloned().collect();
        let by_id = |list: &[SongRef]| list.iter().map(|s| (s.id.clone(), s.clone())).collect();
        self.songs_by_id = by_id(&self.songs);
        self.server_by_id = by_id(&self.server_songs);
        self.albums = albums_of(&self.songs);
        self.albums_by_id = self.albums.iter().map(|a| (a.id.clone(), a.clone())).collect();
        self.artists = artists_of(&self.albums);
        self.library_rev += 1;
        self.recount_plays();
        self.adopt_local_copies();
        notify(changed::LIBRARY);
    }

    /// Finds the server songs that are also on this PC (same title and album, one of the artists,
    /// within 4 seconds), unless copies are shown.
    fn match_copies(&mut self) {
        self.server_copy_of_local.clear();
        self.local_copy_of_server.clear();
        if !self.hide_copies || self.local_songs.is_empty() {
            return;
        }
        let title_album = |s: &Song| format!("{}|{}", match_key(&s.title), match_key(&s.album));
        let artists = |s: &Song| [match_key(&s.artist), match_key(s.library_artist())];
        let mut on_pc: HashMap<String, Vec<&SongRef>> = HashMap::new();
        for d in &self.local_songs {
            on_pc.entry(title_album(d)).or_default().push(d);
        }
        for s in &self.server_songs {
            let Some(same_name) = on_pc.get(&title_album(s)) else { continue };
            let by = artists(s);
            let copy = same_name
                .iter()
                .find(|d| artists(d).iter().any(|a| by.contains(a)) && (d.duration <= 0.0 || s.duration <= 0.0 || (d.duration - s.duration).abs() <= 4.0));
            if let Some(d) = copy {
                self.server_copy_of_local.insert(d.id.clone(), s.id.clone());
                self.local_copy_of_server.insert(s.id.clone(), d.id.clone());
            }
        }
    }

    /// Favorites, links and playlists saved under a server id point at the PC's copy once there is one.
    fn adopt_local_copies(&mut self) {
        let map = &self.local_copy_of_server;
        if map.is_empty() {
            return;
        }
        let fix = |ids: &mut Vec<String>| {
            if ids.iter().any(|i| map.contains_key(i)) {
                *ids = crate::core::sync::distinct(ids.iter().map(|i| map.get(i).unwrap_or(i).clone()));
            }
        };
        let mut s = self.state.clone();
        fix(&mut s.favorites);
        s.groups.iter_mut().for_each(|g| fix(&mut g.song_ids));
        for p in &mut s.playlists {
            fix(&mut p.song_ids);
            p.groups.iter_mut().for_each(|g| fix(&mut g.song_ids));
        }
        if s != self.state {
            self.change(Change::Library, move |st| *st = s);
        }
    }

    pub(super) fn recount_plays(&mut self) {
        self.play_counts.clear();
        self.last_played.clear();
        for p in &self.state.plays {
            let id = self.local_copy_of_server.get(&p.song).unwrap_or(&p.song);
            *self.play_counts.entry(id.clone()).or_default() += 1;
            let last = self.last_played.entry(id.clone()).or_default();
            *last = (*last).max(p.start);
        }
    }

    pub fn play_count(&self, s: &Song) -> usize {
        self.play_counts.get(&s.id).copied().unwrap_or(0)
    }

    // ---------------- Lists ----------------

    pub fn recently_added(&self) -> Vec<SongRef> {
        let mut v = sort_songs(self.songs.clone(), SongSort::Recent);
        v.truncate(100);
        v
    }
    pub fn most_played(&self) -> Vec<SongRef> {
        let mut v = self.played(true);
        v.sort_by_key(|s| std::cmp::Reverse(self.play_count(s)));
        v
    }
    pub fn recently_played(&self) -> Vec<SongRef> {
        let mut v = self.played(true);
        v.sort_by_key(|s| std::cmp::Reverse(self.last_played[&s.id]));
        v
    }
    pub fn never_played(&self) -> Vec<SongRef> {
        sort_songs(self.played(false), SongSort::Artist)
    }
    fn played(&self, yes: bool) -> Vec<SongRef> {
        self.songs.iter().filter(|s| self.play_counts.contains_key(&s.id) == yes).cloned().collect()
    }
}

/// The albums of [songs], by artist, then year; each album's songs in track order.
fn albums_of(songs: &[SongRef]) -> Vec<Arc<Album>> {
    let mut by_album: HashMap<&str, Vec<SongRef>> = HashMap::new();
    for s in songs {
        by_album.entry(&s.album_id).or_default().push(s.clone());
    }
    let mut albums: Vec<Arc<Album>> = by_album
        .into_iter()
        .map(|(id, mut list)| {
            list.sort_by_cached_key(|s| (s.disc, s.track, name_key(&s.title)));
            let first = &list[0];
            Arc::new(Album {
                id: id.to_string(),
                title: first.album.clone(),
                artist: first.library_artist().to_string(),
                year: list.iter().map(|s| s.year).max().unwrap_or(0),
                created: list.iter().map(|s| s.created).max().unwrap_or(0),
                songs: list,
            })
        })
        .collect();
    albums.sort_by_cached_key(|a| (name_key(&a.artist), a.year, name_key(&a.title)));
    albums
}

/// The artists of [albums] (already in artist order), by name.
fn artists_of(albums: &[Arc<Album>]) -> Vec<Arc<Artist>> {
    let mut by_artist: std::collections::BTreeMap<String, Vec<Arc<Album>>> = Default::default();
    for a in albums {
        by_artist.entry(name_key(&a.artist)).or_default().push(a.clone());
    }
    by_artist
        .into_values()
        .map(|mut list| {
            list.sort_by_key(|a| a.year);
            let songs = list.iter().flat_map(|a| a.songs.iter().cloned()).collect();
            Arc::new(Artist { name: list[0].artist.clone(), albums: list, songs })
        })
        .collect()
}

pub fn sort_songs(mut list: Vec<SongRef>, sort: SongSort) -> Vec<SongRef> {
    match sort {
        SongSort::Title => list.sort_by_cached_key(|s| name_key(&s.title)),
        SongSort::Recent => list.sort_by_key(|s| std::cmp::Reverse(s.created)),
        SongSort::Artist => {
            // The album's year, not the song's: one without a year would leave its album.
            let mut years: HashMap<String, i32> = HashMap::new();
            for s in &list {
                let year = years.entry(s.album_id.clone()).or_default();
                *year = (*year).max(s.year);
            }
            list.sort_by_cached_key(|s| (name_key(s.library_artist()), years[&s.album_id], name_key(&s.album), s.disc, s.track));
        }
    }
    list
}

pub fn sort_albums(mut list: Vec<Arc<Album>>, sort: AlbumSort) -> Vec<Arc<Album>> {
    match sort {
        AlbumSort::Artist => {} // the library's own order
        AlbumSort::Newest => list.sort_by_key(|a| std::cmp::Reverse(a.year)),
        AlbumSort::Oldest => list.sort_by_key(|a| a.year),
        AlbumSort::Recent => list.sort_by_key(|a| std::cmp::Reverse(a.created)),
    }
    list
}

#[cfg(test)]
mod tests {
    use super::*;

    fn song(id: &str, title: &str, artist: &str, year: i32, track: i32) -> SongRef {
        let album = format!("{artist} {year}");
        Arc::new(Song {
            id: id.into(),
            title: title.into(),
            artist: artist.into(),
            album_id: format!("{}{album}", if id.starts_with("file:") { "pc-" } else { "" }),
            album,
            year,
            track,
            duration: 200.0,
            ..Default::default()
        })
    }

    #[test]
    fn a_song_on_this_pc_hides_its_server_copy() {
        let mut a = App { hide_copies: true, ..Default::default() };
        a.local_songs = vec![song("file:/a.flac", "Halo", "Beyoncé", 2008, 1)];
        a.server_songs = vec![song("s1", "Halo", "Beyonce", 2008, 1), song("s2", "Diva", "Beyoncé", 2008, 2)];
        a.state.favorites = vec!["s2".into(), "s1".into()];
        a.state.plays = vec![PlayRecord { song: "s1".into(), start: 5, length: 200 }];
        a.rebuild_library();
        let ids: Vec<&str> = a.songs.iter().map(|s| s.id.as_str()).collect();
        assert_eq!(ids, ["file:/a.flac", "s2"]);
        // What was saved under the server's id follows the PC's copy, in its place.
        assert_eq!(a.state.favorites, ["s2", "file:/a.flac"]);
        assert_eq!(a.play_count(&a.songs[0]), 1);
        assert_eq!(a.song("s1").unwrap().id, "file:/a.flac");
        // Shown again: both are there, and nothing is a copy any more.
        a.hide_copies = false;
        a.rebuild_library();
        assert_eq!(a.songs.len(), 3);
        assert_eq!(a.canonical("s1"), "s1");
    }

    #[test]
    fn albums_and_artists_in_order() {
        let mut a = App::default();
        a.server_songs = vec![
            song("1", "B", "The Zebras", 2001, 2),
            song("2", "A", "The Zebras", 2001, 1),
            song("3", "C", "The Zebras", 1999, 1),
            song("4", "D", "Yaks", 2010, 1),
        ];
        a.rebuild_library();
        let albums: Vec<&str> = a.albums.iter().map(|x| x.title.as_str()).collect();
        assert_eq!(albums, ["Yaks 2010", "The Zebras 1999", "The Zebras 2001"]);
        let first: Vec<&str> = a.artists[1].songs.iter().map(|s| s.title.as_str()).collect();
        assert_eq!((a.artists[1].name.as_str(), first), ("The Zebras", vec!["C", "A", "B"]));
        // A song without a year stays in its album.
        let mut no_year = (*song("5", "E", "The Zebras", 2001, 3)).clone();
        no_year.year = 0;
        a.server_songs.push(Arc::new(no_year));
        let by_artist = sort_songs(a.server_songs.clone(), SongSort::Artist);
        assert_eq!(by_artist.iter().map(|s| s.title.as_str()).collect::<String>(), "DCABE");
        let newest = sort_albums(a.albums.clone(), AlbumSort::Newest);
        assert_eq!(newest[0].year, 2010);
    }
}
