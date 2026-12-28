//! The list pages: what each route shows, as rows, with its songs and header.

use super::lazy_list::Cover;
use super::page_row::{note, plain, AlbumTile, Row, SongRow};
use super::{action, icon, look, ss, Route};
use crate::app::{self, AlbumSort, App, GroupAt, SongSort, FAVORITES};
use crate::core::linked;
use crate::core::shuffle::name_key;
use crate::model::{count, dotted, format_time, index_letter, length_text, match_key, Album, Artist, LinkGroup, SongRef};
use crate::{downloads, offline, youtube};
use crate::{Action, Item, RowKind};
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

/// What a page is: its rows, and the songs Play / Shuffle and the selection use.
#[derive(Default)]
pub struct Page {
    pub rows: Vec<Row>,
    pub songs: Vec<SongRef>,
    /// What the header's More menu is about, when that's more than [songs]: offline, a playlist with songs left out.
    pub all_songs: Option<Vec<SongRef>>,
    pub playlist_id: Option<String>,
    /// Rows can be reordered by dragging (playlists, Favorite Songs).
    pub reorder: bool,
    /// Songs can be selected (and linked) on this page.
    pub selectable: bool,
    /// What its search box says, on the pages that have one.
    pub filter_hint: &'static str,
    pub header: Header,
}

/// The page's header: a plain one (title, chips) or a hero (album, playlist, artist).
#[derive(Default)]
pub struct Header {
    pub title: String,
    pub subtitle: String,
    pub actions: Vec<Action>,
    /// Play and Shuffle under the title.
    pub play: bool,
    pub cover: Cover,
    /// Favorite Songs' star instead of a cover.
    pub star_art: bool,
    /// The subtitle opens the artist.
    pub subtitle_link: bool,
    pub detail: String,
    pub description: String,
    pub favorite: Option<bool>,
    /// "3 songs can't be found" under a playlist's details (click for the list).
    pub missing: String,
    /// Offline: "8 of 12 songs can play" under a playlist's details, and what a click
    /// on it does ("Show only these"; empty when none can).
    pub offline: (String, &'static str),
}

/// Filters that stay on while other pages are open.
#[derive(Default)]
pub struct Filters {
    pub songs_favorites: bool,
    /// Songs from: a place in [WHERE].
    pub songs_where: usize,
    pub songs_artist: Option<String>,
    pub albums_favorites: bool,
    pub artists_favorites: bool,
    /// Search looks on YouTube Music, not in the library (while that's on).
    pub search_youtube: bool,
    /// The Linked page's folded sections.
    pub linked_collapsed: HashSet<String>,
    /// The sets of duplicates, once they're worked out.
    pub duplicates: Option<Vec<Vec<SongRef>>>,
}

pub const WHERE: [&str; 3] = ["Everything", "On This PC", "From the Server"];

/// Builds what [route] shows. [search]: the sidebar's search box; [filter]: the page's own.
pub fn build(route: &Route, filters: &Filters, columns: usize, search: &str, filter: &str) -> Page {
    app::with(|a| match route {
        Route::Recent => recent(a, columns),
        Route::Songs => songs(a, filters),
        Route::Albums => albums(a, filters, columns),
        Route::Artists => artists(a, filters),
        Route::Album(id) => album(a, id),
        Route::Artist(name) => artist(a, name, columns),
        Route::Playlist(id) => playlist(a, id, filter),
        Route::Favorites => favorites(a, filter),
        Route::Smart(k) => smart(a, k),
        Route::Linked => linked_page(a, filters, filter),
        Route::Duplicates => duplicates(filters),
        Route::Search => search_page(a, filters, search),
        Route::Stats | Route::StatsPeriod(..) | Route::StatsOf(..) | Route::Server | Route::Settings => Page::default(),
    })
}

// ---------------- Pieces ----------------

/// A page with a plain header.
fn page(title: impl Into<String>, subtitle: impl Into<String>) -> Page {
    let header = Header { title: title.into(), subtitle: subtitle.into(), ..Default::default() };
    Page { rows: vec![plain(RowKind::Header, "")], header, ..Default::default() }
}

fn gone(title: &str, text: &str) -> Page {
    let mut p = page(title, "");
    p.rows.push(note(text));
    p
}

/// The "Favorites" chip of a list page.
fn favorites_chip(id: &str, on: bool) -> Action {
    Action { on, ..action(id, "Favorites", icon::STAR) }
}

/// A chip that opens a menu of choices.
fn choice_chip(id: &str, label: &str) -> Action {
    Action { drop: true, ..action(id, label, icon::NONE) }
}

/// Splits a sorted list into runs by [label]: letter rows between them.
fn with_letters<T>(rows: &mut Vec<Row>, list: &[T], label: impl Fn(&T) -> &str, row: impl Fn(usize, &T) -> Row) {
    let mut last = None;
    for (i, x) in list.iter().enumerate() {
        let letter = index_letter(label(x));
        if last.replace(letter) != Some(letter) {
            rows.push(plain(RowKind::Letter, letter.to_string()));
        }
        rows.push(row(i, x));
    }
}

fn song_row(i: usize, song: &SongRef) -> Row {
    Row::Song(SongRow::new(song, i))
}

fn song_rows(songs: &[SongRef]) -> impl Iterator<Item = Row> + '_ {
    songs.iter().enumerate().map(|(i, s)| song_row(i, s))
}

fn tile(a: &App, album: &Arc<Album>, subtitle: &str) -> AlbumTile {
    AlbumTile { album: album.clone(), subtitle: subtitle.into(), favorite: a.is_favorite_album(&album.id) }
}

/// Albums as rows of [columns] tiles.
fn tile_rows(rows: &mut Vec<Row>, tiles: Vec<AlbumTile>, columns: usize) {
    rows.extend(tiles.chunks(columns.max(1)).map(|c| Row::Tiles(c.to_vec())));
}

fn any_playable(songs: &[SongRef]) -> bool {
    songs.iter().any(|s| offline::can_play(s))
}

// ---------------- The library ----------------

fn recent(a: &App, columns: usize) -> Page {
    let mut albums = app::sort_albums(a.albums.clone(), AlbumSort::Recent);
    albums.retain(|al| any_playable(&al.songs));
    albums.truncate(60);
    let mut p = page("Recently Added", "");
    if a.songs.is_empty() {
        p.rows.push(note(if a.server.is_none() && a.local_songs.is_empty() {
            "Connect your music server on the Server page, or choose your music folders in Settings → Library."
        } else {
            "Loading your library…"
        }));
    }
    tile_rows(&mut p.rows, albums.iter().map(|al| tile(a, al, &al.artist)).collect(), columns);
    p
}

fn songs(a: &App, f: &Filters) -> Page {
    let mut list = app::sort_songs(offline::playable(if f.songs_favorites { a.favorite_songs() } else { a.songs.clone() }), a.song_sort);
    match f.songs_where {
        1 => list.retain(|s| s.is_local()),
        2 => list.retain(|s| !s.is_local()),
        _ => {}
    }
    if let Some(name) = &f.songs_artist {
        let k = match_key(name);
        list.retain(|s| match_key(s.library_artist()) == k || match_key(&s.artist) == k);
    }
    let mut p = page("Songs", count(list.len(), "song"));
    match a.song_sort {
        SongSort::Recent => p.rows.extend(song_rows(&list)),
        SongSort::Title => with_letters(&mut p.rows, &list, |s| &s.title, song_row),
        SongSort::Artist => with_letters(&mut p.rows, &list, |s| s.library_artist(), song_row),
    }
    let artist = match &f.songs_artist {
        Some(name) => Action { on: true, ..action("artist", name, icon::CLOSE) },
        None => choice_chip("artist", "All Artists"),
    };
    p.header.actions = vec![choice_chip("sort", a.song_sort.label()), favorites_chip("favorites", f.songs_favorites), artist];
    if !a.local_songs.is_empty() && a.server.is_some() {
        p.header.actions.push(choice_chip("where", WHERE[f.songs_where]));
    }
    p.header.play = true;
    Page { songs: list, selectable: true, ..p }
}

fn albums(a: &App, f: &Filters, columns: usize) -> Page {
    let mut list = app::sort_albums(a.albums.clone(), a.album_sort);
    list.retain(|al| (!f.albums_favorites || a.is_favorite_album(&al.id)) && any_playable(&al.songs));
    let mut p = page("Albums", count(list.len(), "album"));
    p.header.actions = vec![choice_chip("albumsort", a.album_sort.label()), favorites_chip("albumfavorites", f.albums_favorites)];
    let label = |al: &Album| match a.album_sort {
        AlbumSort::Artist => index_letter(&al.artist).to_string(),
        AlbumSort::Newest | AlbumSort::Oldest if al.year > 0 => al.year.to_string(),
        AlbumSort::Newest | AlbumSort::Oldest => "Unknown Year".into(),
        AlbumSort::Recent => String::new(),
    };
    for section in list.chunk_by(|x, y| label(x) == label(y)) {
        let name = label(&section[0]);
        if !name.is_empty() {
            p.rows.push(plain(RowKind::Letter, name));
        }
        tile_rows(&mut p.rows, section.iter().map(|al| tile(a, al, &al.artist)).collect(), columns);
    }
    p
}

fn artists(a: &App, f: &Filters) -> Page {
    let list: Vec<Arc<Artist>> =
        a.artists.iter().filter(|ar| (!f.artists_favorites || a.is_favorite_artist(&ar.name)) && any_playable(&ar.songs)).cloned().collect();
    let mut p = page("Artists", count(list.len(), "artist"));
    p.header.actions = vec![favorites_chip("artistfavorites", f.artists_favorites)];
    with_letters(&mut p.rows, &list, |ar| &ar.name, |_, ar| Row::Artist(ar.clone()));
    p
}

fn album(a: &App, id: &str) -> Page {
    let Some(al) = a.albums_by_id.get(id) else { return gone("Album", "This album isn't in your library any more.") };
    let album_key = match_key(&al.artist);
    let mut rows = vec![plain(RowKind::AlbumHero, "")];
    rows.extend(al.songs.iter().enumerate().map(|(i, s)| {
        // The artist only shows when it isn't the album's own (a guest, a compilation).
        let sub = if match_key(&s.artist) == album_key { String::new() } else { s.artist.clone() };
        Row::Song(SongRow { track: true, sub, detail: String::new(), ..SongRow::new(s, i) })
    }));
    rows.push(plain(RowKind::Footer, length_text(&al.songs)));
    let mut actions = vec![action("more", "More", icon::MORE)];
    if al.songs.iter().any(|s| !s.is_local()) {
        actions.insert(0, action("download", "Download", icon::DOWNLOAD));
    }
    let genre = al.songs.first().map_or("", |s| &s.genre);
    let year = if al.year > 0 { al.year.to_string() } else { String::new() };
    Page {
        rows,
        songs: al.songs.clone(),
        selectable: true,
        header: Header {
            title: al.title.clone(),
            subtitle: al.artist.clone(),
            subtitle_link: true,
            detail: dotted([genre, &year]),
            cover: Cover::of(&al.songs, 600),
            favorite: Some(a.is_favorite_album(&al.id)),
            actions,
            ..Default::default()
        },
        ..Default::default()
    }
}

fn artist(a: &App, name: &str, columns: usize) -> Page {
    let k = match_key(name);
    let Some(ar) = a.artists.iter().find(|x| match_key(&x.name) == k) else {
        return gone(name, "This artist isn't in your library any more.");
    };
    let mut albums = ar.albums.clone();
    albums.sort_by_key(|al| std::cmp::Reverse((al.year, al.created)));
    let mut rows = vec![plain(RowKind::ArtistHero, "")];
    let year = |al: &Album| if al.year > 0 { al.year.to_string() } else { " ".into() };
    tile_rows(&mut rows, albums.iter().map(|al| tile(a, al, &year(al))).collect(), columns);
    Page {
        rows,
        songs: albums.iter().rev().flat_map(|al| al.songs.iter().cloned()).collect(),
        header: Header {
            title: ar.name.clone(),
            subtitle: format!("{} · {}", count(albums.len(), "album"), count(ar.songs.len(), "song")),
            cover: Cover::of(&ar.songs, 500),
            favorite: Some(a.is_favorite_artist(&ar.name)),
            ..Default::default()
        },
        ..Default::default()
    }
}

// ---------------- Playlists ----------------

/// The songs matching the playlist search box: every word in the title, artist or album.
fn filtered(mut songs: Vec<SongRef>, filter: &str) -> Vec<SongRef> {
    let words: Vec<String> = filter.split_whitespace().map(str::to_lowercase).collect();
    if !words.is_empty() {
        songs.retain(|s| {
            let text = format!("{} {} {} {}", s.title, s.artist, s.album, s.album_artist).to_lowercase();
            words.iter().all(|w| text.contains(w))
        });
    }
    songs
}

/// A playlist or Favorite Songs: songs with one drag handle per linked block, then Add Music.
/// While the search box has text, only the matching songs show, without drag handles.
fn song_list(a: &App, playlist_id: &str, all: Vec<SongRef>, filter: &str, empty: &str, header: Header) -> Page {
    let detail = length_text(&all);
    let playable = all.iter().filter(|s| offline::can_play(s)).count();
    // Offline and only what can play, if chosen (when nothing can, everything shows, dimmed).
    let only_playable = playable > 0 && playable < all.len() && offline::only_playable();
    let offline = offline_note(playable, all.len(), only_playable);
    let mut songs = filtered(all, filter);
    let mut all_songs = None;
    if only_playable {
        all_songs = Some(songs.clone());
        songs.retain(|s| offline::can_play(s));
    }
    let searching = !filter.trim().is_empty();
    let mut rows = vec![plain(RowKind::PlaylistHero, "")];
    if songs.is_empty() {
        rows.push(note(if searching { "No songs here match your search." } else { empty }));
    } else {
        rows.push(plain(RowKind::ColumnHeads, ""));
    }
    if searching || only_playable {
        rows.extend(song_rows(&songs));
    } else {
        let ids: Vec<String> = songs.iter().map(|s| s.id.clone()).collect();
        let group_of = |id: &str| a.group(id, Some(playlist_id)).map(|g| g.id.clone());
        for block in linked::blocks(&ids, &group_of) {
            let first = *block.start();
            rows.extend(block.map(|i| Row::Song(SongRow { handle: i == first, handle_room: true, ..SongRow::new(&songs[i], i) })));
        }
    }
    if !searching {
        rows.push(plain(RowKind::AddMusic, "Add Music"));
    }
    Page {
        rows,
        songs,
        all_songs,
        playlist_id: Some(playlist_id.into()),
        reorder: !searching && !only_playable,
        selectable: true,
        filter_hint: "Search this playlist",
        header: Header { detail, offline, ..header },
    }
}

/// What a playlist says when only [playable] of its [total] songs can play now, and its button.
fn offline_note(playable: usize, total: usize, only_playable: bool) -> (String, &'static str) {
    match playable {
        _ if playable == total => Default::default(),
        0 => ("None of these songs can play".into(), ""),
        _ => (format!("{playable} of {} can play", count(total, "song")), if only_playable { "Show all" } else { "Show only these" }),
    }
}

fn playlist(a: &App, id: &str, filter: &str) -> Page {
    let Some(p) = a.playlist(id) else { return gone("Playlist", "This playlist was deleted.") };
    let missing = missing_ids(a, &p.song_ids).len();
    let header = Header {
        title: p.name.clone(),
        description: p.description.clone(),
        missing: if missing > 0 { format!("{} can't be found", count(missing, "song")) } else { String::new() },
        cover: Cover::Playlist(p.id.clone(), 600),
        favorite: Some(p.favorite),
        actions: vec![action("edit", "Edit", icon::EDIT), action("more", "More", icon::MORE)],
        ..Default::default()
    };
    song_list(a, id, a.songs_for(&p.song_ids), filter, "This playlist is empty. Use Add Music to fill it.", header)
}

/// A playlist's song ids that no song in the library answers to (each once).
pub fn missing_ids(a: &App, ids: &[String]) -> Vec<String> {
    let mut seen = HashSet::new();
    ids.iter().filter(|id| a.song(id).is_none() && seen.insert(id.as_str())).cloned().collect()
}

fn favorites(a: &App, filter: &str) -> Page {
    let header = Header { title: "Favorite Songs".into(), star_art: true, actions: vec![action("more", "More", icon::MORE)], ..Default::default() };
    song_list(a, FAVORITES, a.favorite_songs(), filter, "Star songs anywhere (or use Add Music) to keep them here.", header)
}

fn smart(a: &App, k: &str) -> Page {
    let (title, mut songs) = match k {
        "most" => ("Most Played", a.most_played()),
        "recent" => ("Recently Played", a.recently_played()),
        _ => ("Never Played", a.never_played()),
    };
    if k != "never" {
        songs.truncate(100);
    }
    let mut p = page(title, count(songs.len(), "song"));
    p.header.play = true;
    p.rows.extend(songs.iter().enumerate().map(|(i, s)| {
        let mut row = SongRow::new(s, i);
        if k == "most" {
            row.sub = format!("{} · {}", s.artist, count(a.play_count(s), "play"));
        }
        Row::Song(row)
    }));
    if songs.is_empty() {
        p.rows.push(note("Nothing here yet."));
    }
    Page { songs, selectable: true, ..p }
}

// ---------------- Duplicates ----------------

fn duplicates(f: &Filters) -> Page {
    let mut p = page("Duplicates", "Looking…");
    p.selectable = true;
    p.rows.push(plain(
        RowKind::Hint,
        "Songs that are here more than once: the same title and artist, within 3 seconds. Remasters count; live versions and remixes don't.",
    ));
    let Some(sets) = &f.duplicates else { return p };
    for set in sets {
        if !p.songs.is_empty() {
            p.rows.push(plain(RowKind::Space, ""));
        }
        for s in set {
            let place = if s.is_local() { "On this PC" } else if downloads::is_downloaded(&s.id) { "Downloaded" } else { "Server" };
            let sub = dotted([&s.album, &format_time(s.duration), place]);
            p.rows.push(Row::Song(SongRow { sub, detail: String::new(), ..SongRow::new(s, p.songs.len()) }));
            p.songs.push(s.clone());
        }
    }
    if sets.is_empty() {
        p.rows.push(note("No duplicates found. Every song is in your library once."));
    }
    p.header.subtitle = format!("{} · {}", count(sets.len(), "set"), count(p.songs.len(), "song"));
    p
}

/// The duplicates of [songs], worked out off the window's thread.
pub fn find_duplicates(songs: &[SongRef]) -> Vec<Vec<SongRef>> {
    let by_id: HashMap<&str, &SongRef> = songs.iter().map(|s| (s.id.as_str(), s)).collect();
    let items: Vec<crate::core::duplicates::Item> = songs
        .iter()
        .map(|s| crate::core::duplicates::Item { id: s.id.clone(), title: s.title.clone(), artist: s.artist.clone(), album: s.album.clone(), seconds: s.duration as i32 })
        .collect();
    let sets = crate::core::duplicates::find(&items, 3).into_iter();
    sets.map(|g| g.ids.iter().filter_map(|id| by_id.get(id.as_str()).map(|s| (*s).clone())).collect()).collect()
}

// ---------------- Linked ----------------

fn linked_page(a: &App, f: &Filters, query: &str) -> Page {
    let mut p = page("Linked", "Shuffle keeps these together and in order. Click a heading to show or hide its groups; Rename gives a group its own name.");
    p.filter_hint = "Search groups and songs";
    let searching = !query.trim().is_empty();
    // The search box: groups whose name, song titles or artists have every typed word.
    let matches = |g: &&LinkGroup| {
        let songs = a.songs_for(&g.song_ids);
        let titles: Vec<&str> = songs.iter().map(|s| s.title.as_str()).collect();
        let artists: Vec<&str> = songs.iter().map(|s| s.artist.as_str()).collect();
        linked::group_matches(query, g.name.as_deref(), &titles, &artists)
    };
    let mut section = |key: &str, title: &str, groups: &[LinkGroup], playlist: Option<&str>, place: &str| {
        let list: Vec<&LinkGroup> = groups.iter().filter(matches).collect();
        if list.is_empty() {
            return;
        }
        // While searching, every section with a match is open.
        let expanded = searching || !f.linked_collapsed.contains(key);
        let heading = Item { kind: RowKind::Heading, title: ss(title), subtitle: ss(count(list.len(), "group")), expanded, ..Default::default() };
        p.rows.push(Row::Heading { key: key.into(), item: heading });
        for g in list.into_iter().filter(|_| expanded) {
            let at = GroupAt { id: g.id.clone(), playlist: playlist.map(str::to_string) };
            let songs: std::rc::Rc<[SongRef]> = a.songs_for(&g.song_ids).into();
            let custom = if g.color.is_some() { "custom color" } else { "" };
            let item = Item {
                kind: RowKind::GroupTop,
                title: ss(a.group_name(g)),
                subtitle: ss(dotted([&count(songs.len(), "song"), place, custom])),
                bar: look::group_color(a, g),
                ..Default::default()
            };
            p.rows.push(Row::GroupTop { at: at.clone(), item });
            p.rows.extend((0..songs.len()).map(|i| Row::GroupSong { at: at.clone(), i, songs: songs.clone() }));
            p.rows.push(plain(RowKind::Space, ""));
        }
    };
    section("everywhere", "Everywhere", &a.state.groups, None, "Library");
    for l in &a.state.playlists {
        section(&l.id, &format!("In “{}”", l.name), &l.groups, Some(&l.id), &l.name);
    }
    if p.rows.len() == 1 {
        p.rows.push(note(if searching {
            "No linked groups match. The search looks at group names, song titles and artists."
        } else {
            "Link songs that belong together (an intro and the next track, a suite): click them in order on Songs or in a playlist, then Link in the bar at the bottom."
        }));
    }
    p
}

// ---------------- Search ----------------

fn search_page(a: &App, filters: &Filters, query: &str) -> Page {
    let on = youtube::on();
    let mut p = if on && filters.search_youtube { youtube_page(query) } else { library_search(a, query) };
    if on {
        let place = |id, label, on| Action { on, ..action(id, label, icon::NONE) };
        p.header.actions = vec![place("inlibrary", "Your Library", !filters.search_youtube), place("youtube", "YouTube Music", filters.search_youtube)];
    }
    p
}

/// What YouTube Music has: songs to play, and nothing else yet.
fn youtube_page(query: &str) -> Page {
    use youtube::Found;
    if query.trim().is_empty() {
        return gone("Search", "Type in the search box (top left) to search YouTube Music.");
    }
    let mut p = page(format!("Results for “{}”", query.trim()), "");
    match youtube::found() {
        Found::Searching => p.rows.push(note("Searching YouTube Music…")),
        Found::Problem(text) => p.rows.push(note(&format!("{text} To try again, click YouTube Music above."))),
        Found::Songs(songs) if songs.is_empty() => p.rows.push(note("Nothing matches.")),
        Found::Songs(songs) => {
            p.rows.push(note("Trial: these songs stream from YouTube through your server. They can't be linked, favorited or put in playlists yet."));
            p.rows.push(plain(RowKind::Section, "Songs"));
            p.rows.extend(song_rows(&songs));
            p.songs = songs;
        }
    }
    p
}

fn library_search(a: &App, query: &str) -> Page {
    let q = query.trim().to_lowercase();
    if q.is_empty() {
        return gone("Search", "Type in the search box (top left) to search songs, artists, albums and playlists.");
    }
    let found = |text: &str| text.to_lowercase().contains(&q);
    let mut p = page(format!("Results for “{}”", query.trim()), "");
    let mut section = |title: &str, rows: Vec<Row>| {
        if !rows.is_empty() {
            p.rows.push(plain(RowKind::Section, title));
            p.rows.extend(rows);
        }
    };
    let link = |title: &str, subtitle: &str, cover: Cover, open: Route, songs: Vec<SongRef>, favorite: bool| Row::Picture {
        item: Item { kind: RowKind::Picture, title: ss(title), subtitle: ss(subtitle), favorite, ..Default::default() },
        cover,
        open: Some(open),
        songs,
    };
    section("Artists", a.artists.iter().filter(|x| found(&x.name)).take(8).cloned().map(Row::Artist).collect());
    let albums = a.albums.iter().filter(|x| found(&x.title) || found(&x.artist)).take(12);
    section(
        "Albums",
        albums.map(|al| link(&al.title, &al.artist, Cover::of(&al.songs, 120), Route::Album(al.id.clone()), al.songs.clone(), a.is_favorite_album(&al.id))).collect(),
    );
    let lists = a.state.playlists.iter().filter(|l| found(&l.name));
    section(
        "Playlists",
        lists
            .map(|l| {
                let cover = Cover::Playlist(l.id.clone(), 120);
                link(&l.name, &count(l.song_ids.len(), "song"), cover, Route::Playlist(l.id.clone()), a.songs_for(&l.song_ids), l.favorite)
            })
            .collect(),
    );
    // By title, then artist ("The" ignored), so the list that plays from a double-click is in order.
    let mut songs: Vec<SongRef> = a.songs.iter().filter(|s| found(&s.title) || found(&s.artist)).cloned().collect();
    songs.sort_by_cached_key(|s| (name_key(&s.title), name_key(&s.artist)));
    songs.truncate(80);
    section("Songs", song_rows(&songs).collect());
    if p.rows.len() == 1 {
        p.rows.push(note("Nothing matches."));
    }
    Page { songs, selectable: true, ..p }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn offline_notes() {
        let note = |playable, total, only| offline_note(playable, total, only);
        assert_eq!(note(12, 12, false), (String::new(), ""));
        assert_eq!(note(0, 0, false), (String::new(), ""));
        assert_eq!(note(8, 12, false), ("8 of 12 songs can play".into(), "Show only these"));
        assert_eq!(note(8, 12, true).1, "Show all");
        assert_eq!(note(0, 12, false), ("None of these songs can play".into(), ""));
    }
}
